package dev.catopanel.daemon.servers

import dev.catopanel.core.access.Scope
import dev.catopanel.core.files.FilePolicy
import dev.catopanel.daemon.SftpConfig
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.SftpCredentials
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.RateLimiter
import dev.catopanel.daemon.security.sameText
import dev.catopanel.daemon.security.sha256Hex
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.AuditOutcome
import dev.catopanel.daemon.service.AuthService
import dev.catopanel.daemon.service.Client
import dev.catopanel.daemon.service.audit
import dev.catopanel.daemon.service.conflict
import dev.catopanel.daemon.service.liveServer
import dev.catopanel.daemon.service.loadAccess
import dev.catopanel.daemon.service.normalizeUsername
import dev.catopanel.host.fs.Listed
import dev.catopanel.host.sftp.SftpAccount
import dev.catopanel.host.sftp.SftpEntry
import dev.catopanel.host.sftp.SftpGate
import dev.catopanel.host.sftp.SftpLimits
import dev.catopanel.host.sftp.SftpProblem
import dev.catopanel.host.sftp.SftpServer
import dev.catopanel.host.sftp.SftpUpload
import dev.catopanel.host.sftp.Writing
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** @property available false when SFTP is off or its port could not be used; then there is nothing to connect to */
@Serializable
data class SftpDetails(
    val available: Boolean, val host: String, val port: Int, val username: String, val fingerprint: String? = null,
    val passwordCreatedAt: Long? = null, val lastUsedAt: Long? = null,
)

/** Shown once. Only its hash is kept. */
@Serializable
class SftpPassword(val password: String)

/**
 * SFTP access to one server at a time. Its password is made here and is good for nothing else, so the account's
 * password never ends up in an SFTP app, and cannot be used to get around two-factor sign-in.
 */
class SftpService(
    private val db: PanelDatabase,
    private val clock: Clock,
    private val files: FileService,
    private val config: SftpConfig,
    private val limits: SftpLimits = SftpLimits(),
) : AutoCloseable {
    private val log = LoggerFactory.getLogger(javaClass)
    private val failures = RateLimiter(10, 10 * 60_000L, clock)

    /** Someone who guesses names from many addresses should not fill the activity log. */
    private val unknown = RateLimiter(100, 10 * 60_000L, clock)
    @Volatile private var server: SftpServer? = null
    private var closed = false

    /** The port in use, for tests that ask for any free one. */
    val port: Int? get() = server?.port

    @Synchronized
    fun start() {
        if (!config.enabled || closed) return
        try {
            server = SftpServer(config.bind, config.port, SftpServer.hostKey(Path.of(config.hostKeyFile)), SftpGate(::signIn), limits).also { it.start() }
            log.info("SFTP is on, port {}", port)
        } catch (e: Exception) {
            // The panel itself is worth having without it.
            log.error("SFTP could not be started on port {}", config.port, e)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        server?.close()
        server = null
    }

    // ---- in the panel ----

    suspend fun details(actor: Actor, serverId: String): SftpDetails {
        val running = server
        val row = db.query { credential(actor.userId, serverId)?.let { it[SftpCredentials.createdAt] to it[SftpCredentials.lastUsedAt] } }
        return SftpDetails(running != null, config.publicHost.orEmpty(), running?.port ?: config.port, "${actor.username}.$serverId", running?.fingerprint, row?.first, row?.second)
    }

    /** Also replaces: the old one stops working, and its connections end. */
    suspend fun createPassword(actor: Actor, serverId: String): SftpPassword {
        if (server == null) throw conflict("SFTP_OFF", "SFTP is turned off on this panel.")
        val password = newPassword()
        db.query {
            SftpCredentials.deleteWhere { (userId eq actor.userId) and (SftpCredentials.serverId eq serverId) }
            SftpCredentials.insert {
                it[userId] = actor.userId
                it[SftpCredentials.serverId] = serverId
                it[secretHash] = sha256Hex(password)
                it[createdAt] = clock.now()
            }
            audit(clock.now(), actor, "sftp.password.create", serverId)
        }
        return SftpPassword(password)
    }

    suspend fun removePassword(actor: Actor, serverId: String) = db.query {
        val removed = SftpCredentials.deleteWhere { (userId eq actor.userId) and (SftpCredentials.serverId eq serverId) }
        if (removed > 0) audit(clock.now(), actor, "sftp.password.remove", serverId)
    }

    // ---- over SFTP ----

    private fun signIn(ip: String, connection: String, username: String, password: String): SftpAccount? = runBlocking {
        val address = AuthService.limitKey(ip)
        // Counted before the check, so that many tries at once are not all let through.
        if (failures.hit(address) != null) return@runBlocking null
        val client = Client(ip, "SFTP", connection)
        // The ID is always the last part, because names may have dots too.
        val serverId = username.takeLast(ID)
        val name = username.dropLast(ID).removeSuffix(".")
        val hash = sha256Hex(password)
        val account = db.query {
            val now = clock.now()
            val user = Users.selectAll().where { Users.usernameNorm eq normalizeUsername(name) }.singleOrNull()
            val server = liveServer(serverId)?.let { serverId }
            val userId = user?.get(Users.id)
            if (userId != null && server != null && valid(userId, server, hash)) {
                val actor = Actor(userId, user[Users.username], "", "", 0, client, via = "SFTP")
                SftpCredentials.update({ (SftpCredentials.userId eq userId) and (SftpCredentials.serverId eq server) }) { it[lastUsedAt] = now }
                audit(now, actor, "sftp.login", server)
                Account(actor, server, hash)
            } else {
                // A name nobody has is not recorded: it is sometimes a password typed into the wrong field.
                if (userId != null || unknown.hit("") == null) audit(now, client, userId, user?.get(Users.username) ?: "unknown", "sftp.login", server, outcome = AuditOutcome.FAILED)
                null
            }
        }
        if (account != null) failures.forgive(address)
        account
    }

    /** Call inside a transaction. Everything that must be true, now and for as long as someone is connected. */
    private fun valid(userId: String, serverId: String, hash: String): Boolean =
        Users.selectAll().where { (Users.id eq userId) and Users.disabledAt.isNull() }.any() &&
            liveServer(serverId) != null && loadAccess(userId).can(Scope.SERVER_SFTP, serverId) &&
            credential(userId, serverId)?.let { sameText(it[SftpCredentials.secretHash], hash) } == true

    private fun credential(userId: String, serverId: String) =
        SftpCredentials.selectAll().where { (SftpCredentials.userId eq userId) and (SftpCredentials.serverId eq serverId) }.singleOrNull()

    private inner class Account(private val actor: Actor, private val serverId: String, private val hash: String) : SftpAccount {
        override val owner get() = actor.userId
        override fun allowed() = runBlocking { db.query { valid(actor.userId, serverId, hash) } }

        /** Turns the answers meant for the browser into ones for SFTP. */
        private fun <T> ask(checked: Boolean = true, block: suspend () -> T): T = try {
            // Every time, because the regular check may be a few seconds away.
            if (checked && !allowed()) throw SftpProblem(SftpProblem.Kind.DENIED, "Your access has ended.")
            runBlocking { block() }
        } catch (e: ProblemException) {
            throw SftpProblem(
                when (e.status) { HttpStatusCode.NotFound -> SftpProblem.Kind.MISSING; HttpStatusCode.Forbidden -> SftpProblem.Kind.DENIED; else -> SftpProblem.Kind.FAILED },
                e.title,
            )
        } catch (e: SftpProblem) {
            throw e
        } catch (e: Exception) {
            log.error("An SFTP request failed", e)
            throw SftpProblem(SftpProblem.Kind.FAILED, "This did not work. The panel's log has the details.")
        }

        private fun entry(it: Listed) = SftpEntry(it.name, it.info?.folder, it.info?.size ?: 0, it.info?.modifiedAt ?: 0)

        private fun key(path: String) = Place(actor.userId, serverId, path)

        /** What has arrived of a file whose connection is gone, so that an app can see where to go on. */
        private fun part(path: String): Upload? = uploads[key(path)]?.takeIf { it.waiting() }
        private fun Upload.entry() = SftpEntry(place.path.substringAfterLast('/'), false, size(), usedAt)

        override fun info(path: String): SftpEntry? = ask {
            if (path.isEmpty()) return@ask SftpEntry("", true, 0, 0)
            val there = files.entry(actor, serverId, path)?.let(::entry)
            part(path)?.entry() ?: there
        }
        override fun list(path: String): List<SftpEntry> = ask {
            val there = files.entries(actor, serverId, path).map(::entry)
            val parts = uploads.values.filter { it.place.owner == actor.userId && it.place.serverId == serverId && it.place.path.substringBeforeLast('/') == path && it.waiting() }.map { it.entry() }
            there.filter { one -> parts.none { it.name == one.name } } + parts
        }
        override fun read(path: String): SeekableByteChannel = ask { files.open(actor, serverId, path) }
        override fun makeFolder(path: String) = ask { files.makeFolder(actor, serverId, path) }
        override fun deleteFolder(path: String) = ask { files.delete(actor, serverId, path, FileKind.FOLDER) }
        override fun deleteFile(path: String) = ask {
            val dropped = part(path)?.also { it.drop() } != null
            if (!dropped || files.entry(actor, serverId, path) != null) files.delete(actor, serverId, path, FileKind.FILE)
        }
        override fun move(from: String, to: String) = ask { files.move(actor, serverId, from, to) }

        override fun write(path: String, how: Writing): SftpUpload = ask {
            dropExpired()
            val part = part(path)
            val goOn = part != null && how.keep && !how.onlyNew
            // Asks for every permission again, also when going on.
            val prepared = files.receive(actor, serverId, path, if (goOn) Writing(keep = false, create = true, onlyNew = false) else how)
            val channel = try {
                if (goOn) checkNotNull(part).handOver(prepared) else part?.drop()
                FileChannel.open(prepared, READ, WRITE)
            } catch (e: IOException) {
                Files.deleteIfExists(prepared)
                throw e
            }
            Upload(this@Account, key(path), prepared, channel, how).also { uploads[key(path)] = it }
        }

        fun requireRoom(to: Long, checkDisk: Boolean) = ask(checked = false) { files.requireRoomFor(to, checkDisk) }
        fun place(path: String, prepared: Path, onlyNew: Boolean) = ask { files.place(actor, serverId, path, prepared, onlyNew) }
    }

    private data class Place(val owner: String, val serverId: String, val path: String)

    /** The newest upload to each place, while it runs and for [KEEP_MS] after its connection broke. */
    private val uploads = ConcurrentHashMap<Place, Upload>()

    /**
     * A large file over a poor connection may need several. FileZilla then asks how much of it is there and goes on.
     * So a part is kept, out of the game's reach, and only the person who sent it can see it.
     */
    private inner class Upload(private val account: Account, val place: Place, private val prepared: Path, private val channel: FileChannel, private val how: Writing) : SftpUpload {
        private var checkedAt = 0L
        private var left = false
        private var over = false
        @Volatile var usedAt = clock.now()
            private set
        override val content get() = channel

        /**
         * True if somebody may go on with it. A connection that breaks without a word looks open for many minutes, but
         * the app at the other end has given up on it long before.
         */
        @Synchronized fun waiting() = !over && (left || clock.now() - usedAt >= SILENT_MS) && size() >= KEEP_FROM
        @Synchronized fun expired() = !over && left && clock.now() - usedAt >= KEEP_MS
        @Synchronized fun size(): Long = if (over) 0 else if (left) Files.size(prepared) else channel.size()

        @Synchronized override fun growing(to: Long) {
            // Someone went on with it over a newer connection.
            if (over) throw SftpProblem(SftpProblem.Kind.FAILED, "This upload goes on over another connection.")
            usedAt = clock.now()
            val far = to - checkedAt > CHECK_DISK_EVERY
            account.requireRoom(to, far)
            if (far) checkedAt = to
        }

        @Synchronized override fun finish() {
            if (over) throw SftpProblem(SftpProblem.Kind.FAILED, "This upload goes on over another connection.")
            end()
            try {
                account.place(place.path, prepared, how.onlyNew)
            } finally {
                Files.deleteIfExists(prepared)
            }
        }

        @Synchronized override fun abandon() {
            if (over) return
            if (channel.size() == 0L || !account.allowed()) return drop()
            // An app that uses such a name wants to go on from here next time. All checks still apply.
            if (FilePolicy.isPartial(place.path)) try {
                finish()
            } catch (_: SftpProblem) {
                // Refused, and there is nobody left to tell.
            } else if (channel.size() < KEEP_FROM || uploads[place] !== this) drop()
            else {
                channel.close()
                left = true
                usedAt = clock.now()
            }
        }

        @Synchronized fun handOver(to: Path) {
            if (over) throw SftpProblem(SftpProblem.Kind.FAILED, "This upload has ended.")
            end()
            Files.move(prepared, to, REPLACE_EXISTING)
        }

        @Synchronized fun drop() {
            if (over) return
            end()
            Files.deleteIfExists(prepared)
        }

        private fun end() {
            over = true
            channel.close()
            uploads.remove(place, this)
        }
    }

    /** Runs now and then, so that parts nobody comes back for do not stay on the disk. */
    fun dropExpired() = uploads.values.filter { it.expired() }.forEach { it.drop() }

    private companion object {
        const val ID = 12
        const val CHECK_DISK_EVERY = 64L * 1024 * 1024

        /** Below this, starting again costs nothing. */
        const val KEEP_FROM = 1024L * 1024
        const val KEEP_MS = 60 * 60_000L

        /** Less than the 20 s after which FileZilla tries again. */
        const val SILENT_MS = 10_000L
        const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        val random = SecureRandom()

        /** About 185 random bits, so a plain hash of it is safe. No characters that look alike. */
        fun newPassword() = String(CharArray(32) { LETTERS[random.nextInt(LETTERS.length)] })
    }
}

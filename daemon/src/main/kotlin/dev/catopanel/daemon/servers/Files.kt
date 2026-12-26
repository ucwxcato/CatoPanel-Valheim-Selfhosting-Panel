package dev.catopanel.daemon.servers

import dev.catopanel.core.access.Access
import dev.catopanel.core.access.Scope
import dev.catopanel.core.cfg.CfgFile
import dev.catopanel.core.cfg.problemWith
import dev.catopanel.core.files.FileArea
import dev.catopanel.core.files.FilePolicy
import dev.catopanel.core.files.FileRefusal
import dev.catopanel.core.files.decodeText
import dev.catopanel.core.lists.ListKind
import dev.catopanel.core.lists.PlayerList
import dev.catopanel.daemon.db.FileVersions
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.AuditOutcome
import dev.catopanel.daemon.service.audit
import dev.catopanel.daemon.service.conflict
import dev.catopanel.daemon.service.forbidden
import dev.catopanel.daemon.service.loadAccess
import dev.catopanel.daemon.service.notFound
import dev.catopanel.host.fs.ChangedOnDisk
import dev.catopanel.host.fs.Expect
import dev.catopanel.host.fs.FileInfo
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.fs.Listed
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.sftp.Writing
import dev.catopanel.host.fs.deleteTree
import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.ZipArchive
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable class FolderView(val path: String, val entries: List<EntryView>, val addBlocked: String? = null, val freeBytes: Long)
enum class EntryKind { FILE, FOLDER, SPECIAL }
@Serializable class EntryView(val name: String, val kind: EntryKind, val size: Long, val modifiedAt: Long, val changeBlocked: String? = null)
enum class NoText { TOO_LARGE, NOT_TEXT }

@Serializable
class ContentView(
    val path: String, val hash: String, val size: Long, val modifiedAt: Long,
    val text: String? = null, val noText: NoText? = null, val changeBlocked: String? = null,
)
@Serializable class CountView(val files: Int, val folders: Int, val bytes: Long)
@Serializable class VersionView(val id: String, val replacedAt: Long, val replacedBy: String? = null, val size: Int)
@Serializable class VersionsView(val versions: List<VersionView>)
@Serializable class VersionText(val text: String)
@Serializable class ConfigChange(val section: String, val key: String, val value: String)

@Serializable
class ConfigEntryView(
    val section: String, val key: String, val value: String, val description: String, val type: String? = null, val default: String? = null,
    val options: List<String>, val several: Boolean, val min: String? = null, val max: String? = null,
)
@Serializable class ConfigView(val path: String, val hash: String, val changeBlocked: String? = null, val entries: List<ConfigEntryView>)

class Download(val name: String, val size: Long?, val write: (OutputStream) -> Unit)

enum class FileKind { FILE, FOLDER }

/** Stands for the hash of a file that does not exist. */
const val NO_FILE = "none"

private fun FileRefusal.problem(): ProblemException = when (this) {
    FileRefusal.HIDDEN -> notFound()
    FileRefusal.NOT_ALLOWED -> forbidden()
    FileRefusal.NEEDS_MODS -> forbidden("NEEDS_MODS", message)
    FileRefusal.FIXED -> conflict("FIXED_FOLDER", message)
    FileRefusal.STOP_FIRST -> conflict("SERVER_RUNNING", message)
}
private fun FileRefusal?.enforce() { if (this != null) throw problem() }

/** Everything the panel's users do with the files of a server. [SftpService] goes through here too, so that both follow the same rules. */
class FileService(private val db: PanelDatabase, private val clock: Clock, private val host: HostSystem, private val monitor: Monitor) {
    private val operations = OperationStore(db, clock)

    /** One change at a time per server, so two people cannot pass the same check. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    // ---- looking ----

    suspend fun folder(actor: Actor, serverId: String, path: String): FolderView = looking(actor, serverId) { files, policy ->
        val free = host.resources.host()?.diskFree ?: 0
        if (path.isEmpty()) {
            val entries = FilePolicy.TOP.mapNotNull { name -> files.info(name)?.let { EntryView(name, EntryKind.FOLDER, 0, it.modifiedAt, FileRefusal.FIXED.message) } }
            return@looking FolderView("", entries, FileRefusal.FIXED.message, free)
        }
        policy.read(path).enforce()
        val entries = (files.list(path) ?: throw notFound()).map { (name, info) ->
            val at = "$path/$name"
            when {
                info == null -> EntryView(name, EntryKind.SPECIAL, 0, 0, "This is a link or a special file, which the panel does not open.")
                else -> EntryView(name, if (info.folder) EntryKind.FOLDER else EntryKind.FILE, info.size, info.modifiedAt, policy.change(at, info.folder)?.message)
            }
        }
        // Asked for the kind of file that needs the least.
        FolderView(path, entries, policy.change("$path/new.txt")?.message, free)
    }

    suspend fun content(actor: Actor, serverId: String, path: String): ContentView = looking(actor, serverId) { files, policy ->
        policy.read(path).enforce()
        contentView(files, policy, path)
    }

    private fun contentView(files: ServerFiles, policy: FilePolicy, path: String): ContentView {
        val info = file(files, path)
        val blocked = policy.change(path)?.message
        if (info.size > MAX_TEXT) return ContentView(path, NO_FILE, info.size, info.modifiedAt, noText = NoText.TOO_LARGE, changeBlocked = blocked)
        val bytes = files.read(path, MAX_TEXT) ?: throw notFound()
        val text = decodeText(bytes)
        return ContentView(path, ServerFiles.sha256(bytes), bytes.size.toLong(), info.modifiedAt, text, NoText.NOT_TEXT.takeIf { text == null }, blocked)
    }

    /** Everything in a folder, the server's own being "". */
    suspend fun entries(actor: Actor, serverId: String, path: String): List<Listed> = looking(actor, serverId) { files, policy ->
        if (path.isEmpty()) return@looking FilePolicy.TOP.mapNotNull { name -> files.info(name)?.let { Listed(name, it) } }
        policy.read(path).enforce()
        files.list(path) ?: throw notFound()
    }

    /** Null if there is nothing. A link has no [Listed.info]. */
    suspend fun entry(actor: Actor, serverId: String, path: String): Listed? = looking(actor, serverId) { files, policy ->
        policy.read(path).enforce()
        val name = ServerFiles.parts(path).last()
        try {
            files.info(path)?.let { Listed(name, it) }
        } catch (e: FileRefused) {
            files.list(path.substringBeforeLast('/'))?.firstOrNull { it.name == name } ?: throw e
        }
    }

    suspend fun open(actor: Actor, serverId: String, path: String): SeekableByteChannel = looking(actor, serverId) { files, policy ->
        policy.read(path).enforce()
        files.open(path) ?: throw notFound()
    }.also { db.query { audit(clock.now(), actor, "files.download", serverId, path) } }

    suspend fun count(actor: Actor, serverId: String, path: String): CountView = looking(actor, serverId) { files, policy ->
        policy.read(path).enforce()
        val all = inside(files, path)
        CountView(all.count { it.second?.folder != true }, all.count { it.second?.folder == true }, all.sumOf { it.second?.size ?: 0 })
    }

    suspend fun download(actor: Actor, serverId: String, path: String): Download {
        val (files, found) = looking(actor, serverId) { files, policy ->
            policy.read(path).enforce()
            val info = files.info(path) ?: throw notFound()
            // Decided now, for every file, and not again while it is sent.
            val content = if (info.folder) inside(files, path).filter { (at, inner) -> inner != null && policy.read(at) == null } else null
            files to (info to content)
        }
        val (info, inside) = found
        db.query { audit(clock.now(), actor, "files.download", serverId, path) }
        val name = path.substringAfterLast('/')
        // The length is not promised, since the game may write to the file meanwhile.
        if (inside == null) return Download(name, null) { out -> if (!files.copyTo(path, out)) throw IOException("$name is gone") }
        return Download("$name.zip", null) { out ->
            check(info.folder)
            ZipOutputStream(out).use { zip ->
                for ((at, inner) in inside) {
                    val entry = ZipEntry(at.removePrefix("$path/") + if (inner!!.folder) "/" else "").apply { time = inner.modifiedAt }
                    zip.putNextEntry(entry)
                    // A file that is gone by now stays empty in the zip.
                    if (!inner.folder) try { files.copyTo(at, zip) } catch (_: FileRefused) { }
                    zip.closeEntry()
                }
            }
        }
    }

    // ---- changing ----

    suspend fun save(actor: Actor, serverId: String, path: String, hash: String, text: String): ContentView {
        changing(actor, serverId, "files.save", path) { files, policy ->
            write(files, policy, path, hash, text.encodeToByteArray())
        }
        return content(actor, serverId, path)
    }

    /** Prepares the new content, and returns what puts it in place. [hash] is that of the content it replaces. */
    private fun write(files: ServerFiles, policy: FilePolicy, path: String, hash: String, content: ByteArray, lockoutConfirmed: Boolean = false): Change {
        if (content.size > MAX_TEXT) throw tooLarge()
        policy.change(path, start = content.copyOf(minOf(4, content.size))).enforce()
        val parent = path.substringBeforeLast('/')
        if (hash == NO_FILE && files.info(parent)?.folder != true) throw notFound()
        val old = if (hash == NO_FILE) null else files.read(path, MAX_TEXT) ?: throw changed()
        if (old != null && ServerFiles.sha256(old) != hash) throw changed()
        if (!lockoutConfirmed) guardPermitted(files, path) { content }
        val prepared = host.paths.staging.resolve("save-${UUID.randomUUID()}")
        Files.write(prepared, content)
        return Change(listOf(prepared), listOf(path), old?.let { path to it }) { files.moveIn(prepared, path, if (old == null) Expect.Nothing else Expect.Content(hash)) }
    }

    suspend fun upload(actor: Actor, serverId: String, path: String, replace: Boolean, length: Long?, body: suspend () -> InputStream) {
        // Before the first byte is taken.
        val prepared = prepare(actor, serverId, path, length ?: 0) { files -> if (!replace && files.info(path) != null) throw exists() }
        try {
            withContext(Dispatchers.IO) { body().use { from -> Files.newOutputStream(prepared).use { receive(from, it) } } }
            place(actor, serverId, path, prepared, onlyNew = !replace)
        } finally {
            withContext(Dispatchers.IO) { Files.deleteIfExists(prepared) }
        }
    }

    /** A private file for something that will become [path], if it may. */
    private suspend fun prepare(actor: Actor, serverId: String, path: String, length: Long, look: (ServerFiles) -> Unit): Path =
        trying(actor, serverId, "files.upload", path) { files, policy ->
            policy.change(path).enforce()
            requireRoom(length)
            look(files)
            host.paths.staging.resolve("upload-${UUID.randomUUID()}")
        }

    /** Checks what has arrived and puts it in place. */
    suspend fun place(actor: Actor, serverId: String, path: String, prepared: Path, onlyNew: Boolean) = changing(actor, serverId, "files.upload", path) { files, policy ->
        policy.change(path, start = start(prepared)).enforce()
        guardPermitted(files, path) { Files.newInputStream(prepared).use { it.readNBytes(MAX_TEXT) } }
        val old = if (onlyNew) null else small(files, path)
        Change(listOf(prepared), listOf(path), old?.let { path to it }) { files.moveIn(prepared, path, if (onlyNew) Expect.Nothing else Expect.Anything) }
    }

    /** For SFTP, where the content comes in pieces. The caller fills the file, then calls [place] or deletes it. */
    suspend fun receive(actor: Actor, serverId: String, path: String, how: Writing): Path {
        var keep = false
        val prepared = prepare(actor, serverId, path, 0) { files ->
            val old = files.info(path)
            when {
                old?.folder == true -> throw conflict("FILE_REFUSED", "This is a folder.")
                old != null && how.onlyNew -> throw exists()
                old == null && (!how.create || files.info(path.substringBeforeLast('/'))?.folder != true) -> throw notFound()
            }
            keep = how.keep && old != null
        }
        if (!keep) onDisk { Files.createFile(prepared) }
        else looking(actor, serverId) { files, policy ->
            // Whoever goes on with a file can also read it back.
            policy.read(path).enforce()
            requireRoom(files.info(path)?.size ?: 0)
            Files.newOutputStream(prepared).use { if (!files.copyTo(path, it)) throw notFound() }
        }
        return prepared
    }

    /** While a file grows to [size] bytes. */
    fun requireRoomFor(size: Long, checkDisk: Boolean) {
        if (size > MAX_UPLOAD) throw tooLarge()
        if (checkDisk) requireRoom(0)
    }

    private fun receive(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(128 * 1024)
        var total = 0L
        var checkedAt = 0L
        while (true) {
            val read = from.read(buffer)
            if (read < 0) return
            total += read
            if (total > MAX_UPLOAD) throw tooLarge()
            // The stated length may be missing or wrong.
            if (total - checkedAt > 64L * 1024 * 1024) { requireRoom(0); checkedAt = total }
            to.write(buffer, 0, read)
        }
    }

    suspend fun makeFolder(actor: Actor, serverId: String, path: String) = changing(actor, serverId, "files.mkdir", path) { files, policy ->
        policy.change(path, folder = true).enforce()
        if (files.info(path.substringBeforeLast('/'))?.folder != true) throw notFound()
        if (files.info(path) != null) throw exists()
        Change(paths = listOf(path)) { files.makeFolder(path) }
    }

    suspend fun move(actor: Actor, serverId: String, from: String, to: String) = changing(actor, serverId, "files.move", from, mapOf("to" to listOf(from, to))) { files, policy ->
        val info = files.info(from) ?: throw notFound()
        val all = listOf(from to info) + if (info.folder) inside(files, from) else emptyList()
        for ((at, inner) in all) {
            if (inner == null) throw conflict("FILE_REFUSED", "\"${at.substringAfterLast('/')}\" is a link or a special file. Delete it first.")
            policy.change(at, inner.folder).enforce()
            policy.change(to + at.removePrefix(from), inner.folder, if (inner.folder) null else start(files, at)).enforce()
        }
        guardPermitted(files, to) { files.read(from, MAX_TEXT) ?: ByteArray(0) }
        Change(paths = listOf(from, to)) { files.move(from, to) }
    }

    /** @param only for apps that delete files and folders with different commands, and folders only when they are empty */
    suspend fun delete(actor: Actor, serverId: String, path: String, only: FileKind? = null) = changing(actor, serverId, "files.delete", path) { files, policy ->
        val parent = path.substringBeforeLast('/', "")
        // Links can be deleted too, so they must be found without opening them.
        val info = (if (parent.isEmpty()) null else files.list(parent)?.firstOrNull { it.name == path.substringAfterLast('/') }) ?: run {
            policy.change(path).enforce()
            throw notFound()
        }
        policy.change(path, info.info?.folder == true).enforce()
        if (info.info?.folder == true) for ((at, inner) in inside(files, path)) policy.change(at, inner?.folder == true).enforce()
        if (only != null && (only == FileKind.FOLDER) != (info.info?.folder == true)) throw conflict("FILE_REFUSED", if (only == FileKind.FOLDER) "This is not a folder." else "This is a folder.")
        Change(paths = listOf(path)) { if (only == FileKind.FOLDER) files.deleteEmptyFolder(path) else files.delete(path) }
    }

    /** Looks at every file of the archive before the first one is put in place. */
    suspend fun extract(actor: Actor, serverId: String, path: String, to: String) {
        val work = host.paths.staging.resolve("extract-${UUID.randomUUID()}")
        try {
            changing(actor, serverId, "files.extract", path, mapOf("to" to listOf(to))) { files, policy ->
                policy.read(path).enforce()
                if (file(files, path).size > 256L * 1024 * 1024) throw tooLarge()
                Files.createDirectory(work)
                val archive = work.resolve("archive.zip")
                Files.newOutputStream(archive).use { if (!files.copyTo(path, it)) throw notFound() }
                val unpacked = Files.createDirectory(work.resolve("files"))
                val placed = ZipArchive.open(archive).use { zip ->
                    for (name in zip.files) policy.change("$to/$name").enforce()
                    requireRoom(1024L * 1024 * 1024)
                    zip.extract(zip.files.associateWith { it }, unpacked)
                }
                for (file in placed) {
                    policy.change("$to/${file.path}", start = start(unpacked.resolve(file.path))).enforce()
                    guardPermitted(files, "$to/${file.path}") { Files.readAllBytes(unpacked.resolve(file.path)) }
                    if (files.info("$to/${file.path}") != null) throw conflict("EXISTS", "\"${file.path}\" is there already, and nothing was unpacked.")
                }
                Change(paths = placed.map { "$to/${it.path}" }) { for (file in placed) files.moveIn(unpacked.resolve(file.path), "$to/${file.path}", Expect.Nothing) }
            }
        } finally {
            withContext(Dispatchers.IO) { deleteTree(work) }
        }
    }

    // ---- configs ----

    suspend fun config(actor: Actor, serverId: String, path: String): ConfigView {
        val content = content(actor, serverId, path)
        val text = content.text ?: throw conflict("NOT_TEXT", "This file cannot be read as text.")
        return ConfigView(
            path, content.hash, content.changeBlocked,
            CfgFile.parse(text).entries.map { ConfigEntryView(it.section, it.key, it.value, it.description, it.type, it.default, it.options, it.several, it.min, it.max) },
        )
    }

    suspend fun changeConfig(actor: Actor, serverId: String, path: String, hash: String, changes: List<ConfigChange>): ConfigView {
        // Names only: a value may be a webhook or a password.
        val names = changes.map { "${it.section} / ${it.key}".take(200) }
        changing(actor, serverId, "files.config", path, mapOf("changed" to names.take(50))) { files, policy ->
            policy.read(path).enforce()
            val old = files.read(path, MAX_TEXT) ?: throw notFound()
            if (ServerFiles.sha256(old) != hash) throw changed()
            var config = CfgFile.parse(decodeText(old) ?: throw conflict("NOT_TEXT", "This file cannot be read as text."))
            val entries = config.entries.associateBy { it.section to it.key }
            val problems = changes.mapNotNull { change ->
                val entry = entries[change.section to change.key] ?: throw changed()
                entry.problemWith(change.value)?.let { "${change.section}/${change.key}" to it }
            }
            if (problems.isNotEmpty()) throw ProblemException(HttpStatusCode.BadRequest, "INVALID_INPUT", "Check the marked fields.", problems.toMap())
            for (change in changes) config = checkNotNull(config.set(change.section, change.key, change.value))
            write(files, policy, path, hash, config.text.encodeToByteArray())
        }
        return config(actor, serverId, path)
    }

    // ---- earlier versions ----

    suspend fun versions(actor: Actor, serverId: String, path: String): VersionsView {
        looking(actor, serverId) { _, policy -> policy.read(path).enforce() }
        return db.query {
            val names = Users.selectAll().associate { it[Users.id] to it[Users.username] }
            VersionsView(
                FileVersions.selectAll().where { (FileVersions.serverId eq serverId) and (FileVersions.path eq path) }.orderBy(FileVersions.createdAt, SortOrder.DESC)
                    .map { VersionView(it[FileVersions.id], it[FileVersions.createdAt], names[it[FileVersions.authorId]], it[FileVersions.content].encodeToByteArray().size) },
            )
        }
    }

    suspend fun version(actor: Actor, serverId: String, versionId: String): VersionText {
        val row = db.query { FileVersions.selectAll().where { (FileVersions.serverId eq serverId) and (FileVersions.id eq versionId) }.singleOrNull() } ?: throw notFound()
        looking(actor, serverId) { _, policy -> policy.read(row[FileVersions.path]).enforce() }
        return VersionText(row[FileVersions.content])
    }

    /** Call inside a transaction. Keeps what is about to be replaced. */
    private fun keep(actor: Actor, serverId: String, path: String, content: ByteArray) {
        if (content.size > MAX_VERSION) return
        val text = decodeText(content) ?: return
        FileVersions.insert {
            it[id] = UUID.randomUUID().toString()
            it[FileVersions.serverId] = serverId
            it[FileVersions.path] = path
            it[sha256] = ServerFiles.sha256(content)
            it[FileVersions.content] = text
            it[authorId] = actor.userId
            it[createdAt] = clock.now()
        }
        val old = FileVersions.selectAll().where { (FileVersions.serverId eq serverId) and (FileVersions.path eq path) }
            .orderBy(FileVersions.createdAt, SortOrder.DESC).drop(KEPT).map { it[FileVersions.id] }
        if (old.isNotEmpty()) FileVersions.deleteWhere { id inList old }
    }

    // ---- shared steps ----

    /** @property run is the only step that touches the server's folder. */
    class Change(val prepared: List<Path> = emptyList(), val paths: List<String>, val replaced: Pair<String, ByteArray>? = null, val run: () -> Unit)

    /** For [PlayerListService], which checks its own permission and builds its own text. */
    suspend fun saveList(actor: Actor, serverId: String, path: String, hash: String, diff: Map<String, List<String>>, text: String) =
        changing(actor, serverId, "lists.change", path, diff) { files, policy -> write(files, policy, path, hash, text.encodeToByteArray(), lockoutConfirmed = true) }

    /** Null if there is no such file. */
    suspend fun bytes(serverId: String, path: String): ByteArray? = onDisk { host.files(serverId).read(path, MAX_TEXT) }

    private suspend fun <T> looking(actor: Actor, serverId: String, block: (ServerFiles, FilePolicy) -> T): T {
        val policy = policy(actor, serverId)
        return onDisk { block(host.files(serverId), policy) }
    }

    /** The first look at what someone wants to change. A try to bring in code without the right to is put on record. */
    private suspend fun <T> trying(actor: Actor, serverId: String, action: String, path: String, block: (ServerFiles, FilePolicy) -> T): T = try {
        looking(actor, serverId, block)
    } catch (e: ProblemException) {
        if (e.code == "NEEDS_MODS") db.query { audit(clock.now(), actor, action, serverId, path.take(1024), AuditOutcome.DENIED) }
        throw e
    }

    /**
     * Prepares a change, then saves its record and makes it in one transaction. The file is touched last, so when the
     * database cannot save the record, nothing has happened.
     */
    private suspend fun changing(actor: Actor, serverId: String, action: String, path: String, diff: Map<String, List<String>> = emptyMap(), prepare: (ServerFiles, FilePolicy) -> Change) {
        locks.computeIfAbsent(serverId) { Mutex() }.withLock {
            val change = trying(actor, serverId, action, path, prepare)
            val restart = change.paths.any { FilePolicy.needsRestart(it) || FilePolicy.areaOf(it) == FileArea.CONFIG }
            try {
                onDisk {
                    db.query {
                        change.replaced?.let { (at, old) -> keep(actor, serverId, at, old) }
                        if (restart) renewFileStamp(serverId)
                        audit(clock.now(), actor, action, serverId, path.take(1024), diff = diff)
                        change.run()
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { change.prepared.forEach(Files::deleteIfExists) }
            }
            if (restart) monitor.reload(monitor.get(serverId))
        }
    }

    private suspend fun policy(actor: Actor, serverId: String): FilePolicy {
        val access: Access = db.query { loadAccess(actor.userId) }
        val off = monitor.get(serverId).status?.ended == true && db.query { operations.active(serverId) } == null
        return FilePolicy({ scope: Scope -> access.can(scope, serverId) }, off)
    }

    private suspend fun <T> onDisk(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: FileRefused) {
            throw conflict("FILE_REFUSED", e.message ?: "This file cannot be used.")
        } catch (_: ChangedOnDisk) {
            throw changed()
        } catch (e: ModProblem) {
            throw ProblemException(HttpStatusCode.BadRequest, "BAD_ARCHIVE", e.message ?: "The archive cannot be used.")
        }
    }

    private fun file(files: ServerFiles, path: String): FileInfo = files.info(path)?.takeUnless { it.folder } ?: throw notFound()

    /** Everything below a folder, folders before what is in them. Null for links and special files. */
    private fun inside(files: ServerFiles, folder: String): List<Pair<String, FileInfo?>> = buildList {
        val waiting = ArrayDeque(listOf(folder))
        while (waiting.isNotEmpty()) {
            val at = waiting.removeFirst()
            for ((name, info) in files.list(at).orEmpty()) {
                if (size >= MAX_INSIDE) throw conflict("TOO_MANY_FILES", "There are too many files in this folder to do this at once.")
                add("$at/$name" to info)
                if (info?.folder == true) waiting += "$at/$name"
            }
        }
    }

    private class FirstBytes : OutputStream() {
        val bytes = ArrayList<Byte>()
        override fun write(b: Int) { if (bytes.size < 4) bytes += b.toByte() else throw Enough() }
        class Enough : RuntimeException(null, null, false, false)
    }

    private fun start(files: ServerFiles, path: String): ByteArray {
        val first = FirstBytes()
        try { files.copyTo(path, first) } catch (_: FirstBytes.Enough) { }
        return first.bytes.toByteArray()
    }
    private fun start(file: Path): ByteArray = Files.newInputStream(file).use { it.readNBytes(4) }

    /** For the history, if it is worth keeping there. */
    private fun small(files: ServerFiles, path: String): ByteArray? = files.info(path)?.takeIf { !it.folder && it.size <= MAX_VERSION }?.let { files.read(path, MAX_VERSION) }

    /** The first permitted player locks everyone else out. Only the Players page can ask whether that is wanted. */
    private fun guardPermitted(files: ServerFiles, path: String, content: () -> ByteArray) {
        if (path != "save/${ListKind.PERMITTED.fileName}") return
        fun any(bytes: ByteArray?) = PlayerList.parse(bytes?.decodeToString().orEmpty()).entries.isNotEmpty()
        if (!any(files.read(path, MAX_TEXT)) && any(content())) throw conflict("LOCKS_OUT", "With the first player on this list, nobody else can join any more. Add players on the Players page.")
    }

    private fun requireRoom(bytes: Long) {
        val free = host.resources.host()?.diskFree ?: return
        if (free - bytes < host.minFreeDiskBytes) throw conflict("DISK_FULL", "There is not enough free disk space for this.")
    }

    private fun changed() = conflict("CHANGED_ON_DISK", "This file has changed since you opened it.")
    private fun exists() = conflict("EXISTS", "There is already something with this name.")
    private fun tooLarge() = ProblemException(HttpStatusCode.PayloadTooLarge, "TOO_LARGE", "This is too large.")

    companion object {
        const val MAX_TEXT = 5 * 1024 * 1024
        private const val MAX_VERSION = 1024 * 1024
        private const val MAX_UPLOAD = 2L * 1024 * 1024 * 1024
        private const val MAX_INSIDE = 50_000
        private const val KEPT = 10
    }
}

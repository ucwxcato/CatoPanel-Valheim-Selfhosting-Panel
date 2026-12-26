package dev.catopanel.daemon.service

import dev.catopanel.daemon.db.LoginChallenges
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.RecoveryCodes
import dev.catopanel.daemon.db.Sessions
import dev.catopanel.daemon.db.SftpCredentials
import dev.catopanel.daemon.db.UserTotp
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.FailureDelay
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.security.RateLimiter
import dev.catopanel.daemon.security.Totp
import dev.catopanel.daemon.security.newToken
import dev.catopanel.daemon.security.passwordProblem
import dev.catopanel.daemon.security.sameText
import dev.catopanel.daemon.security.sha256Hex
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

@Serializable
data class GrantView(val scope: String, val serverId: String? = null)

@Serializable
data class Me(val id: String, val username: String, val twoFactorEnabled: Boolean, val csrfToken: String, val grants: List<GrantView>) {
    override fun toString() = "Me(id=$id)"
}

@Serializable
data class SessionView(
    val id: String, val current: Boolean, val createdAt: Long, val lastSeenAt: Long, val ip: String?, val userAgent: String?,
)

/** [token] goes into the cookie and is never stored or logged. */
class NewSession(val token: String, val me: Me)

sealed interface LoginOutcome {
    class SignedIn(val session: NewSession) : LoginOutcome
    class CodeRequired(val challenge: String) : LoginOutcome
}

class AuthService(
    private val db: PanelDatabase,
    private val key: PanelKey,
    private val hasher: PasswordHasher,
    private val clock: Clock,
) {
    private val logins = RateLimiter(5, MINUTE, clock)
    private val codes = RateLimiter(10, 15 * MINUTE, clock)
    private val delays = FailureDelay(clock)

    suspend fun login(client: Client, username: String, password: String): LoginOutcome {
        logins.hit(limitKey(client.ip))?.let { throw tooMany(it) }
        val account = normalizeUsername(username)
        delays.wait(account)
        val user = db.query { Users.selectAll().where { Users.usernameNorm eq account }.singleOrNull() }
        val stored = user?.get(Users.passwordHash)
        val correct = hasher.verify(password, stored)
        if (user == null || stored == null || !correct || user[Users.disabledAt] != null) {
            delays.failed(account)
            // An unknown name is not recorded: it is sometimes a password typed into the wrong field.
            if (user != null) db.query {
                audit(clock.now(), client, user[Users.id], user[Users.username], "auth.login", outcome = AuditOutcome.FAILED)
            }
            throw ProblemException(HttpStatusCode.Unauthorized, "SIGN_IN_FAILED", "The user name or password is wrong.")
        }
        val userId = user[Users.id]
        val rehashed = if (hasher.isOutdated(stored)) hasher.hash(password) else null
        val outcome = db.query {
            val now = clock.now()
            Sessions.deleteWhere { expiresAt less now }
            LoginChallenges.deleteWhere { expiresAt less now }
            // The password was checked outside this transaction. It may have changed since.
            val same = Users.selectAll().where { (Users.id eq userId) and (Users.passwordHash eq stored) and Users.disabledAt.isNull() }.any()
            if (!same) return@query null
            if (rehashed != null) Users.update({ Users.id eq userId }) { it[passwordHash] = rehashed }
            if (hasTwoFactor(userId)) {
                val challenge = newToken()
                LoginChallenges.insert {
                    it[idHash] = sha256Hex(challenge)
                    it[LoginChallenges.userId] = userId
                    it[attempts] = 0
                    it[expiresAt] = now + 5 * MINUTE
                }
                LoginOutcome.CodeRequired(challenge)
            } else {
                audit(now, client, userId, user[Users.username], "auth.login")
                LoginOutcome.SignedIn(startSession(userId, client, now))
            }
        } ?: throw ProblemException(HttpStatusCode.Unauthorized, "SIGN_IN_FAILED", "The user name or password is wrong.")
        if (outcome is LoginOutcome.SignedIn) delays.succeeded(account)
        return outcome
    }

    suspend fun verifyChallenge(client: Client, challenge: String, code: String): NewSession {
        logins.hit("code " + limitKey(client.ip))?.let { throw tooMany(it) }
        val hash = sha256Hex(challenge)
        val userId = db.query { LoginChallenges.selectAll().where { LoginChallenges.idHash eq hash }.singleOrNull()?.get(LoginChallenges.userId) }
        // Per account as well: someone with the password could otherwise keep asking for new challenges.
        if (userId != null) codes.hit(userId)?.let { throw tooMany(it) }
        val session = db.query {
            val now = clock.now()
            val row = LoginChallenges.selectAll().where { LoginChallenges.idHash eq hash }.singleOrNull() ?: return@query null
            if (row[LoginChallenges.expiresAt] < now || row[LoginChallenges.attempts] >= 5) {
                LoginChallenges.deleteWhere { idHash eq hash }
                return@query null
            }
            val user = Users.selectAll().where { (Users.id eq row[LoginChallenges.userId]) and Users.disabledAt.isNull() }.singleOrNull()
                ?: return@query null
            val id = user[Users.id]
            if (!acceptCode(id, code, now)) {
                LoginChallenges.update({ LoginChallenges.idHash eq hash }) { it[attempts] = attempts + 1 }
                audit(now, client, id, user[Users.username], "auth.code", outcome = AuditOutcome.FAILED)
                return@query null
            }
            LoginChallenges.deleteWhere { LoginChallenges.userId eq id }
            audit(now, client, id, user[Users.username], "auth.login")
            startSession(id, client, now) to user[Users.usernameNorm]
        } ?: throw ProblemException(HttpStatusCode.Unauthorized, "CODE_REFUSED", "This code did not work. If it keeps failing, sign in again.")
        delays.succeeded(session.second)
        return session.first
    }

    /** Null when the cookie is unknown, too old, or its user was disabled. */
    suspend fun authenticate(token: String, client: Client): Actor? = db.query {
        val now = clock.now()
        val hash = sha256Hex(token)
        val row = (Sessions innerJoin Users).selectAll().where { (Sessions.idHash eq hash) and Users.disabledAt.isNull() }.singleOrNull()
            ?: return@query null
        if (row[Sessions.expiresAt] <= now || row[Sessions.lastSeenAt] + IDLE_MS <= now) {
            Sessions.deleteWhere { idHash eq hash }
            return@query null
        }
        if (now - row[Sessions.lastSeenAt] > MINUTE) Sessions.update({ Sessions.idHash eq hash }) { it[lastSeenAt] = now }
        Actor(row[Users.id], row[Users.username], hash, csrfToken(token), row[Sessions.reauthAt], client)
    }

    fun isRecent(actor: Actor) = clock.now() - actor.reauthAt < RECENT_MS

    suspend fun me(actor: Actor): Me = db.query { loadMe(actor.userId, actor.csrfToken) }

    suspend fun logout(actor: Actor) = db.query {
        Sessions.deleteWhere { idHash eq actor.sessionHash }
        audit(clock.now(), actor, "auth.logout")
    }

    suspend fun reauthenticate(actor: Actor, password: String, code: String?) {
        checkPassword(actor, password, "password")
        val accepted = db.query {
            val now = clock.now()
            val ok = !hasTwoFactor(actor.userId) || (code != null && acceptCode(actor.userId, code, now))
            if (ok) Sessions.update({ Sessions.idHash eq actor.sessionHash }) { it[reauthAt] = now }
            else audit(now, actor, "auth.reauth", outcome = AuditOutcome.FAILED)
            ok
        }
        if (!accepted) throw invalid("code", if (code == null) "Enter the code from your authenticator app." else "This code did not work.")
    }

    suspend fun changePassword(actor: Actor, current: String, new: String) {
        checkPassword(actor, current, "currentPassword")
        passwordProblem(new, actor.username)?.let { throw invalid("newPassword", it) }
        val hash = hasher.hash(new)
        db.query {
            val now = clock.now()
            Users.update({ Users.id eq actor.userId }) {
                it[passwordHash] = hash
                it[updatedAt] = now
            }
            Sessions.deleteWhere { (userId eq actor.userId) and (idHash neq actor.sessionHash) }
            LoginChallenges.deleteWhere { userId eq actor.userId }
            SftpCredentials.deleteWhere { userId eq actor.userId }
            audit(now, actor, "auth.password")
        }
    }

    private suspend fun checkPassword(actor: Actor, password: String, field: String) {
        logins.hit("user " + actor.userId)?.let { throw tooMany(it) }
        val stored = db.query { Users.selectAll().where { Users.id eq actor.userId }.single()[Users.passwordHash] }
        if (hasher.verify(password, stored)) return
        db.query { audit(clock.now(), actor, "auth.reauth", outcome = AuditOutcome.FAILED) }
        throw invalid(field, "This is not your current password.")
    }

    suspend fun sessions(actor: Actor): List<SessionView> = db.query {
        val now = clock.now()
        Sessions.selectAll().where { Sessions.userId eq actor.userId }
            .filter { it[Sessions.expiresAt] > now && it[Sessions.lastSeenAt] + IDLE_MS > now }
            .map {
                SessionView(
                    publicId(it[Sessions.idHash]), it[Sessions.idHash] == actor.sessionHash, it[Sessions.createdAt],
                    it[Sessions.lastSeenAt], it[Sessions.ip], it[Sessions.userAgent],
                )
            }.sortedByDescending { it.lastSeenAt }
    }

    suspend fun endSession(actor: Actor, id: String) = db.query {
        val hash = Sessions.selectAll().where { Sessions.userId eq actor.userId }.map { it[Sessions.idHash] }.firstOrNull { publicId(it) == id }
            ?: throw notFound()
        Sessions.deleteWhere { idHash eq hash }
        audit(clock.now(), actor, "auth.session.end")
    }

    // ---- two-factor ----

    /** Returns the secret. It does nothing until [confirmTwoFactor]. */
    suspend fun enrollTwoFactor(actor: Actor): ByteArray = db.query {
        if (hasTwoFactor(actor.userId)) throw conflict("ALREADY_ON", "Two-factor sign-in is already on.")
        val secret = Totp.newSecret()
        UserTotp.deleteWhere { userId eq actor.userId }
        UserTotp.insert {
            it[userId] = actor.userId
            it[secretEnc] = key.encrypt(secret, totpContext(actor.userId))
            it[lastUsedStep] = 0
        }
        secret
    }

    suspend fun confirmTwoFactor(actor: Actor, code: String): List<String> {
        codes.hit(actor.userId)?.let { throw tooMany(it) }
        return db.query {
            val now = clock.now()
            val row = UserTotp.selectAll().where { UserTotp.userId eq actor.userId }.singleOrNull()
            if (row == null || row[UserTotp.confirmedAt] != null) throw conflict("NOT_ENROLLING", "Start setting up two-factor again.")
            val secret = key.decrypt(row[UserTotp.secretEnc], totpContext(actor.userId))
            val step = Totp.match(secret, code, now, row[UserTotp.lastUsedStep])
                ?: throw invalid("code", "This code did not work. Check that your phone's clock is right.")
            UserTotp.update({ UserTotp.userId eq actor.userId }) {
                it[confirmedAt] = now
                it[lastUsedStep] = step
            }
            RecoveryCodes.deleteWhere { userId eq actor.userId }
            val recovery = List(10) { Totp.newRecoveryCode() }
            for (text in recovery) RecoveryCodes.insert {
                it[id] = UUID.randomUUID().toString()
                it[userId] = actor.userId
                it[codeHash] = key.hmac(recoveryText(actor.userId, text))
            }
            audit(now, actor, "auth.2fa.on")
            recovery
        }
    }

    suspend fun disableTwoFactor(actor: Actor) = db.query {
        removeTwoFactor(actor.userId)
        audit(clock.now(), actor, "auth.2fa.off")
    }

    /** Uses up the code: neither a 6-digit code nor a recovery code works twice. */
    private fun acceptCode(userId: String, code: String, now: Long): Boolean {
        val digits = code.filterNot { it.isWhitespace() }
        if (digits.length == 6 && digits.all { it in '0'..'9' }) {
            val row = UserTotp.selectAll().where { (UserTotp.userId eq userId) and UserTotp.confirmedAt.isNotNull() }.singleOrNull() ?: return false
            val step = Totp.match(key.decrypt(row[UserTotp.secretEnc], totpContext(userId)), digits, now, row[UserTotp.lastUsedStep]) ?: return false
            UserTotp.update({ UserTotp.userId eq userId }) { it[lastUsedStep] = step }
            return true
        }
        val hash = key.hmac(recoveryText(userId, code))
        return RecoveryCodes.update({ (RecoveryCodes.userId eq userId) and (RecoveryCodes.codeHash eq hash) and RecoveryCodes.usedAt.isNull() }) {
            it[usedAt] = now
        } == 1
    }

    private fun recoveryText(userId: String, code: String) = "recovery $userId ${Totp.normalizeRecoveryCode(code)}"
    private fun totpContext(userId: String) = "totp $userId"

    /** Call inside a transaction. */
    internal fun startSession(userId: String, client: Client, now: Long): NewSession {
        val token = newToken()
        val csrf = csrfToken(token)
        Sessions.insert {
            it[idHash] = sha256Hex(token)
            it[Sessions.userId] = userId
            it[csrfHash] = sha256Hex(csrf)
            it[createdAt] = now
            it[reauthAt] = now
            it[lastSeenAt] = now
            it[expiresAt] = now + ABSOLUTE_MS
            it[ip] = client.ip.take(45)
            it[userAgent] = client.userAgent?.take(255)
        }
        return NewSession(token, loadMe(userId, csrf))
    }

    fun csrfMatches(actor: Actor, sent: String?) = sent != null && sameText(sent, actor.csrfToken)

    // Derived from the cookie, so a page reload can get it again although neither is stored.
    private fun csrfToken(token: String) = sha256Hex("csrf $token")

    private fun loadMe(userId: String, csrf: String): Me {
        val name = Users.selectAll().where { Users.id eq userId }.single()[Users.username]
        val access = loadAccess(userId)
        val grants = access.global.map { GrantView(it.id) } +
            access.servers.flatMap { (server, scopes) -> scopes.map { GrantView(it.id, server) } }
        return Me(userId, name, hasTwoFactor(userId), csrf, grants)
    }

    private fun publicId(hash: String) = hash.take(16)

    companion object {
        private const val MINUTE = 60_000L
        private const val IDLE_MS = 12 * 60 * MINUTE
        private const val RECENT_MS = 10 * MINUTE
        const val ABSOLUTE_MS = 7 * 24 * 60 * MINUTE

        /** Call inside a transaction. */
        fun hasTwoFactor(userId: String) = UserTotp.selectAll().where { (UserTotp.userId eq userId) and UserTotp.confirmedAt.isNotNull() }.any()

        /** Call inside a transaction. */
        fun removeTwoFactor(userId: String) {
            UserTotp.deleteWhere { UserTotp.userId eq userId }
            RecoveryCodes.deleteWhere { RecoveryCodes.userId eq userId }
            LoginChallenges.deleteWhere { LoginChallenges.userId eq userId }
        }

        /** One person's IPv6 connection usually has a whole /64 to pick addresses from. */
        fun limitKey(ip: String) = if (':' in ip) java.net.InetAddress.getByName(ip).address.take(8).joinToString(":") else ip
    }
}

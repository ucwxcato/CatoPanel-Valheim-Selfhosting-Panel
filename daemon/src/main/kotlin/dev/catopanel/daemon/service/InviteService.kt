package dev.catopanel.daemon.service

import dev.catopanel.core.access.Access
import dev.catopanel.core.access.GrantDecision
import dev.catopanel.core.access.Scope
import dev.catopanel.core.access.decideServerGrants
import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.db.Invites
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.security.RateLimiter
import dev.catopanel.daemon.security.newToken
import dev.catopanel.daemon.security.passwordProblem
import dev.catopanel.daemon.security.sha256Hex
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

@Serializable
data class InviteView(val id: String, val label: String, val scopes: List<String>, val invitedBy: String, val expiresAt: Long)

@Serializable
data class NewInvite(val token: String, val expiresAt: Long) {
    override fun toString() = "NewInvite(expiresAt=$expiresAt)"
}

@Serializable
data class InviteOffer(val serverName: String, val invitedBy: String, val scopes: List<String>, val expiresAt: Long)

class InviteService(
    private val db: PanelDatabase,
    private val auth: AuthService,
    private val hasher: PasswordHasher,
    private val clock: Clock,
) {
    private val tries = RateLimiter(10, 60_000, clock)

    suspend fun create(actor: Actor, serverId: String, label: String, scopes: Set<Scope>): NewInvite {
        val name = label.trim()
        if (name.isEmpty() || name.length > 64 || name.any { it.isISOControl() }) throw invalid("label", "Enter a name of up to 64 characters.")
        if (scopes.isEmpty()) throw invalid("scopes", "Choose at least one permission.")
        val token = newToken()
        val now = clock.now()
        val expires = now + 72 * 3_600_000L
        val decision = db.query {
            // A new person has nothing yet, so this is the same question as giving them all of it.
            val decision = decideServerGrants(loadAccess(actor.userId), NOBODY, false, serverId, scopes)
            if (decision is GrantDecision.Allowed) Invites.insert {
                it[id] = UUID.randomUUID().toString()
                it[tokenHash] = sha256Hex(token)
                it[Invites.serverId] = serverId
                it[scopesJson] = PanelJson.encodeToString(decision.scopes.map { scope -> scope.id })
                it[createdBy] = actor.userId
                it[expiresAt] = expires
                it[Invites.label] = name
            }
            val outcome = if (decision is GrantDecision.Allowed) AuditOutcome.OK else AuditOutcome.DENIED
            audit(now, actor, "invite.create", serverId, name, outcome, mapOf("scopes" to scopes.map { it.id }))
            decision
        }
        if (decision is GrantDecision.Refused) throw AccessService.refusal(decision.reason)
        return NewInvite(token, expires)
    }

    suspend fun list(serverId: String): List<InviteView> = db.query {
        open().filter { it[Invites.serverId] == serverId }.map {
            InviteView(it[Invites.id], it[Invites.label], scopeIds(it), username(it[Invites.createdBy]), it[Invites.expiresAt])
        }.sortedBy { it.expiresAt }
    }

    suspend fun revoke(actor: Actor, serverId: String, inviteId: String) = db.query {
        val row = open().firstOrNull { it[Invites.serverId] == serverId && it[Invites.id] == inviteId } ?: throw notFound()
        val offered = scopes(row)
        if (!loadAccess(actor.userId).grantable(serverId).containsAll(offered)) {
            throw forbidden("NOT_HELD", "You can only withdraw invites for permissions you have yourself.")
        }
        Invites.update({ Invites.id eq inviteId }) { it[revokedAt] = clock.now() }
        audit(clock.now(), actor, "invite.revoke", serverId, row[Invites.label])
    }

    suspend fun inspect(client: Client, token: String): InviteOffer {
        limit(client)
        return db.query {
            val row = usable(token) ?: throw refused()
            val server = liveServer(checkNotNull(row[Invites.serverId])) ?: throw refused()
            InviteOffer(server[Servers.displayName], username(row[Invites.createdBy]), scopeIds(row), row[Invites.expiresAt])
        }
    }

    /** Makes a new account. It is signed in and active at once. */
    suspend fun accept(client: Client, token: String, username: String, password: String): NewSession {
        limit(client)
        db.query { usable(token) } ?: throw refused()
        usernameProblem(username)?.let { throw invalid("username", it) }
        passwordProblem(password, username)?.let { throw invalid("password", it) }
        val hash = hasher.hash(password)
        return db.query {
            val now = clock.now()
            val norm = normalizeUsername(username)
            if (Users.selectAll().where { Users.usernameNorm eq norm }.any()) throw invalid("username", "This name is taken.")
            val userId = createUser(username, hash, now)
            val actor = Actor(userId, username, "", "", now, client)
            take(token, actor, now)
            auth.startSession(userId, client, now)
        }
    }

    /** Adds the offered access to the account that is signed in. */
    suspend fun join(actor: Actor, token: String): String {
        limit(actor.client)
        return db.query { take(token, actor, clock.now()) }
    }

    private fun take(token: String, actor: Actor, now: Long): String {
        val row = usable(token) ?: throw refused()
        val serverId = checkNotNull(row[Invites.serverId])
        if (row[Invites.createdBy] == actor.userId) throw conflict("OWN_INVITE", "You made this invite yourself. Send the link to the person it is for.")
        // The condition makes it single use even if two people open the link at the same moment.
        val taken = Invites.update({ (Invites.id eq row[Invites.id]) and Invites.acceptedAt.isNull() }) {
            it[acceptedAt] = now
            it[acceptedBy] = actor.userId
        }
        if (taken != 1) throw refused()
        val added = scopes(row) - loadAccess(actor.userId).servers[serverId].orEmpty()
        AccessService.addGrants(row[Invites.createdBy], actor.userId, serverId, added, now)
        audit(now, actor, "invite.accept", serverId, row[Invites.label], diff = mapOf("added" to added.map { it.id }))
        return serverId
    }

    /** Null if the invite is used, withdrawn or too old, or if its maker could no longer give what it offers. */
    private fun usable(token: String): ResultRow? {
        val row = open().firstOrNull { it[Invites.tokenHash] == sha256Hex(token) } ?: return null
        val serverId = row[Invites.serverId] ?: return null
        val maker = Users.selectAll().where { (Users.id eq row[Invites.createdBy]) and Users.disabledAt.isNull() }.singleOrNull() ?: return null
        val offered = scopes(row)
        if (liveServer(serverId) == null || offered.isEmpty()) return null
        return row.takeIf { loadAccess(maker[Users.id]).grantable(serverId).containsAll(offered) }
    }

    private fun open() = Invites.selectAll()
        .where { Invites.acceptedAt.isNull() and Invites.revokedAt.isNull() and (Invites.expiresAt greater clock.now()) }.toList()

    private fun scopeIds(row: ResultRow) = PanelJson.decodeFromString<List<String>>(row[Invites.scopesJson])
    private fun scopes(row: ResultRow) = scopeIds(row).mapNotNullTo(LinkedHashSet(), Scope::of)
    private fun username(id: String) = Users.selectAll().where { Users.id eq id }.single()[Users.username]
    private fun limit(client: Client) { tries.hit(AuthService.limitKey(client.ip))?.let { throw tooMany(it) } }

    // One answer for every cause, so a link tells a stranger nothing.
    private fun refused() = ProblemException(HttpStatusCode.NotFound, "INVITE_INVALID", "This invite does not work any more. Ask for a new one.")

    companion object {
        private val NOBODY = Access(emptySet(), emptyMap())

        /** Call inside a transaction. */
        fun createUser(username: String, passwordHash: String, now: Long): String {
            val userId = UUID.randomUUID().toString()
            Users.insert {
                it[id] = userId
                it[Users.username] = username.trim()
                it[usernameNorm] = normalizeUsername(username)
                it[Users.passwordHash] = passwordHash
                it[createdAt] = now
                it[updatedAt] = now
            }
            return userId
        }
    }
}

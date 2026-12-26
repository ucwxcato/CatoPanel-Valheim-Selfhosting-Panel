package dev.catopanel.daemon.service

import dev.catopanel.core.access.Access
import dev.catopanel.core.access.GrantDecision
import dev.catopanel.core.access.GrantRefusal
import dev.catopanel.core.access.Scope
import dev.catopanel.core.access.decideGlobalGrants
import dev.catopanel.core.access.decideServerGrants
import dev.catopanel.daemon.db.Grants
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.db.Sessions
import dev.catopanel.daemon.db.SftpCredentials
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.sha256Hex
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

@Serializable
data class ServerView(val id: String, val name: String, val state: String, val createdAt: Long)

@Serializable
data class MemberView(
    val userId: String,
    val username: String,
    val scopes: List<String>,
    /** Send back in If-Match when changing [scopes]. */
    val version: String,
    val twoFactorEnabled: Boolean,
    val disabled: Boolean,
    /** Has everything through the panel-wide admin permission. */
    val panelAdmin: Boolean,
)

@Serializable
data class MembersView(val members: List<MemberView>, val grantable: List<String>)

@Serializable
data class UserView(
    val id: String,
    val username: String,
    val scopes: List<String>,
    val version: String,
    val twoFactorEnabled: Boolean,
    val disabled: Boolean,
    val serverCount: Int,
    val createdAt: Long,
)

/** Call inside a transaction. Unknown scopes, for example from a newer version, give nothing. */
fun loadAccess(userId: String): Access {
    val rows = Grants.selectAll().where { Grants.userId eq userId }.mapNotNull { row -> Scope.of(row[Grants.scope])?.let { row[Grants.serverId] to it } }
    val global = rows.filter { it.first == null && !it.second.perServer }.mapTo(LinkedHashSet()) { it.second }
    val servers = LinkedHashMap<String, MutableSet<Scope>>()
    for ((server, scope) in rows) if (server != null && scope.perServer) servers.getOrPut(server, ::LinkedHashSet) += scope
    return Access(global, servers)
}

/** Call inside a transaction. */
fun liveServer(serverId: String) = Servers.selectAll().where { (Servers.id eq serverId) and Servers.deletedAt.isNull() }.singleOrNull()

/** The version of a set of permissions, so two people editing at once cannot undo each other unnoticed. */
fun scopesVersion(scopes: Collection<Scope>) = sha256Hex(scopes.map { it.id }.sorted().joinToString(" ")).take(16)

class AccessService(private val db: PanelDatabase, private val clock: Clock) {
    /** Throws unless the actor holds every scope right now. A server they cannot see looks like one that does not exist. */
    suspend fun require(actor: Actor, scopes: List<Scope>, serverId: String?, action: String) {
        val allowed = db.query {
            val access = loadAccess(actor.userId)
            if (serverId != null && (liveServer(serverId) == null || !access.can(Scope.SERVER_VIEW, serverId))) throw notFound()
            val missing = scopes.filterNot { if (it.perServer) access.can(it, checkNotNull(serverId)) else access.can(it) }
            if (missing.isNotEmpty()) {
                audit(clock.now(), actor, action, serverId, outcome = AuditOutcome.DENIED, diff = mapOf("missing" to missing.map { it.id }))
            }
            missing.isEmpty()
        }
        if (!allowed) throw forbidden()
    }

    /**
     * Runs [block], for example a live stream, and cancels it once the session or the permission is gone.
     */
    suspend fun whileAllowed(actor: Actor, scope: Scope, serverId: String, everyMs: Long = CHECK_MS, block: suspend () -> Unit) =
        whileTrue(everyMs, { signedIn(actor) && liveServer(serverId) != null && loadAccess(actor.userId).can(scope, serverId) }, block)

    /** The same for a stream that only needs a session. What it shows must be filtered each time. */
    suspend fun whileSignedIn(actor: Actor, block: suspend () -> Unit) = whileTrue(CHECK_MS, { signedIn(actor) }, block)

    private fun signedIn(actor: Actor) = (Sessions innerJoin Users).selectAll()
        .where { (Sessions.idHash eq actor.sessionHash) and Users.disabledAt.isNull() }.any { it[Sessions.expiresAt] > clock.now() }

    /** Something that is different whenever the user's permissions are. */
    fun changes(actor: Actor): Flow<String> = flow {
        while (true) {
            emit(db.query { loadAccess(actor.userId).let { access -> "${access.global.sorted()} ${access.servers.mapValues { it.value.sorted() }.toSortedMap()}" } })
            delay(CHECK_MS)
        }
    }.distinctUntilChanged()

    private suspend fun whileTrue(everyMs: Long, allowed: () -> Boolean, block: suspend () -> Unit) = coroutineScope {
        val work = launch { block() }
        val watch = launch {
            while (true) {
                delay(everyMs)
                if (!db.query { allowed() }) work.cancelAndJoin()
            }
        }
        work.join()
        watch.cancel()
    }

    /** [state] tells what a server is doing. */
    suspend fun servers(actor: Actor, state: (String) -> String): List<ServerView> = db.query {
        val access = loadAccess(actor.userId)
        Servers.selectAll().where { Servers.deletedAt.isNull() }.orderBy(Servers.createdAt)
            .filter { access.can(Scope.SERVER_VIEW, it[Servers.id]) }.map { serverView(it, state) }
    }

    suspend fun server(id: String, state: (String) -> String): ServerView = db.query { serverView(liveServer(id) ?: throw notFound(), state) }

    private fun serverView(row: ResultRow, state: (String) -> String) =
        ServerView(row[Servers.id], row[Servers.displayName], state(row[Servers.id]), row[Servers.createdAt])

    // ---- members of one server ----

    suspend fun members(actor: Actor, serverId: String): MembersView = db.query {
        val everyone = Users.selectAll().map { it to loadAccess(it[Users.id]) }
        val members = everyone.filter { (_, access) -> access.isAdmin || access.servers[serverId] != null }.map { (user, access) ->
            val scopes = access.servers[serverId].orEmpty()
            MemberView(
                user[Users.id], user[Users.username], scopes.map { it.id }.sorted(), scopesVersion(scopes),
                AuthService.hasTwoFactor(user[Users.id]), user[Users.disabledAt] != null, access.isAdmin,
            )
        }
        MembersView(members.sortedBy { it.username.lowercase() }, loadAccess(actor.userId).grantable(serverId).map { it.id })
    }

    /** An empty [requested] removes the member. */
    suspend fun setMember(actor: Actor, serverId: String, userId: String, version: String, requested: Set<Scope>) = decided(actor, "access.change", serverId, userId) {
        val target = loadAccess(userId)
        // Only people who already have access. Otherwise this would tell which user IDs exist.
        val current = target.servers[serverId] ?: throw notFound()
        val decision = decideServerGrants(loadAccess(actor.userId), target, userId == actor.userId, serverId, requested)
        if (decision is GrantDecision.Allowed) {
            if (scopesVersion(current) != version) throw stale()
            replaceGrants(actor, userId, serverId, current, decision.scopes)
            endUnusableSftp(userId)
        }
        decision
    }

    // ---- everyone ----

    suspend fun users(): List<UserView> = db.query {
        Users.selectAll().map { user ->
            val access = loadAccess(user[Users.id])
            UserView(
                user[Users.id], user[Users.username], access.global.map { it.id }.sorted(), scopesVersion(access.global),
                AuthService.hasTwoFactor(user[Users.id]), user[Users.disabledAt] != null, access.servers.size, user[Users.createdAt],
            )
        }.sortedBy { it.username.lowercase() }
    }

    suspend fun setGlobalGrants(actor: Actor, userId: String, version: String, requested: Set<Scope>) = decided(actor, "users.grants", null, userId) {
        val current = loadAccess(userId).global
        if (Users.selectAll().where { Users.id eq userId }.empty()) throw notFound()
        val decision = decideGlobalGrants(loadAccess(actor.userId), userId == actor.userId, requested)
        if (decision is GrantDecision.Allowed) {
            if (scopesVersion(current) != version) throw stale()
            replaceGrants(actor, userId, null, current, decision.scopes)
            requireAnAdmin()
            endUnusableSftp(userId)
        }
        decision
    }

    suspend fun setDisabled(actor: Actor, userId: String, disabled: Boolean) = onAccount(actor, userId, if (disabled) "users.disable" else "users.enable") {
        val now = clock.now()
        Users.update({ Users.id eq userId }) {
            it[disabledAt] = if (disabled) now else null
            it[updatedAt] = now
        }
        if (disabled) Sessions.deleteWhere { Sessions.userId eq userId }
        requireAnAdmin()
    }

    suspend fun endSessions(actor: Actor, userId: String) = onAccount(actor, userId, "users.sessions.end") {
        Sessions.deleteWhere { Sessions.userId eq userId }
    }

    suspend fun resetTwoFactor(actor: Actor, userId: String) = onAccount(actor, userId, "users.2fa.reset", adminTargets = false) {
        AuthService.removeTwoFactor(userId)
        Sessions.deleteWhere { Sessions.userId eq userId }
    }

    /** Account actions on someone else. Only an admin may touch an admin, and nobody may if [adminTargets] is false. */
    private suspend fun onAccount(actor: Actor, userId: String, action: String, adminTargets: Boolean = true, change: () -> Unit) {
        val refusal = db.query {
            val name = Users.selectAll().where { Users.id eq userId }.singleOrNull()?.get(Users.username) ?: throw notFound()
            // Read again here: an earlier check may be outdated by a change that ran in between.
            val caller = loadAccess(actor.userId)
            val target = loadAccess(userId)
            val refused = when {
                !caller.can(Scope.USERS_MANAGE) -> forbidden()
                userId == actor.userId -> forbidden("OWN_ACCOUNT", "Use Your account for your own sign-in.")
                target.isAdmin && !adminTargets -> forbidden("TARGET_IS_ADMIN", "An admin's two-factor can only be reset on the server itself, with ctl reset-2fa.")
                target.isAdmin && !caller.isAdmin -> forbidden("TARGET_IS_ADMIN", "Only an admin can do this to an admin.")
                else -> null
            }
            if (refused == null) change()
            audit(clock.now(), actor, action, target = name, outcome = if (refused == null) AuditOutcome.OK else AuditOutcome.DENIED)
            refused
        }
        if (refusal != null) throw refusal
    }

    /** Runs [decide] in one transaction and records a refusal, which would otherwise be rolled back with the exception. */
    private suspend fun decided(actor: Actor, action: String, serverId: String?, target: String, decide: () -> GrantDecision) {
        val decision = db.query {
            decide().also {
                if (it is GrantDecision.Refused) {
                    audit(clock.now(), actor, action, serverId, target, AuditOutcome.DENIED, mapOf("reason" to listOf(it.reason.name)))
                }
            }
        }
        if (decision is GrantDecision.Refused) throw refusal(decision.reason)
    }

    private fun replaceGrants(actor: Actor, userId: String, serverId: String?, current: Set<Scope>, wanted: Set<Scope>) {
        val now = clock.now()
        val added = wanted - current
        val removed = current - wanted
        for (scope in removed) Grants.deleteWhere {
            (Grants.userId eq userId) and (Grants.scope eq scope.id) and (if (serverId == null) Grants.serverId.isNull() else Grants.serverId eq serverId)
        }
        addGrants(actor.userId, userId, serverId, added, now)
        val name = Users.selectAll().where { Users.id eq userId }.single()[Users.username]
        audit(
            now, actor, if (serverId == null) "users.grants" else "access.change", serverId, name,
            diff = mapOf("added" to added.map { it.id }, "removed" to removed.map { it.id }),
        )
    }

    /** Nothing may leave the panel without an enabled admin. Runs in the same serialised transaction as the change. */
    private fun requireAnAdmin() {
        val admins = (Grants innerJoin Users).selectAll()
            .where { (Grants.scope eq Scope.ADMIN.id) and Grants.serverId.isNull() and Users.disabledAt.isNull() }
        if (admins.empty()) throw conflict("LAST_ADMIN", "The panel needs at least one admin.")
    }

    private fun stale(): ProblemException = conflict("STALE", "Someone else changed this access. Look at it again before saving.")

    companion object {
        /** Checking every 3 seconds keeps the promised limit of 5. */
        private const val CHECK_MS = 3_000L

        /** Call inside a transaction. */
        fun addGrants(grantedBy: String?, userId: String, serverId: String?, scopes: Set<Scope>, now: Long) {
            for (scope in scopes) Grants.insert {
                it[id] = UUID.randomUUID().toString()
                it[Grants.userId] = userId
                it[Grants.serverId] = serverId
                it[Grants.scope] = scope.id
                it[Grants.grantedBy] = grantedBy
                it[createdAt] = now
            }
        }

        /** Call inside a transaction, after taking something away. A password must not come back to life with the permission. */
        private fun endUnusableSftp(userId: String) {
            val access = loadAccess(userId)
            for (server in SftpCredentials.selectAll().where { SftpCredentials.userId eq userId }.map { it[SftpCredentials.serverId] }) {
                if (!access.can(Scope.SERVER_SFTP, server)) SftpCredentials.deleteWhere { (SftpCredentials.userId eq userId) and (SftpCredentials.serverId eq server) }
            }
        }

        fun refusal(reason: GrantRefusal): ProblemException = forbidden(
            reason.name,
            when (reason) {
                GrantRefusal.NOT_A_MANAGER -> "You do not have permission to change access."
                GrantRefusal.OWN_ACCESS -> "You cannot change your own access."
                GrantRefusal.TARGET_IS_ADMIN -> "Only an admin can change an admin's access."
                GrantRefusal.WRONG_LEVEL -> "This permission does not belong here."
                GrantRefusal.NOT_HELD -> "You can only give or take away permissions you have yourself."
            },
        )

        /** Turns IDs from a request into scopes. */
        fun parseScopes(ids: List<String>): Set<Scope> = ids.mapTo(LinkedHashSet()) { Scope.of(it) ?: throw invalid("scopes", "Unknown permission.") }
    }
}

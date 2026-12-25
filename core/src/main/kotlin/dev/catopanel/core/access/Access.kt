package dev.catopanel.core.access

/** What one user has been granted. Build it from current grants for every request; never keep it in a session. */
class Access(val global: Set<Scope>, val servers: Map<String, Set<Scope>>) {
    val isAdmin: Boolean get() = Scope.ADMIN in global

    fun can(scope: Scope): Boolean {
        require(!scope.perServer) { "${scope.id} needs a server" }
        return isAdmin || scope in global
    }

    fun can(scope: Scope, serverId: String): Boolean {
        require(scope.perServer) { "${scope.id} is not a server permission" }
        if (isAdmin) return true
        val granted = servers[serverId].orEmpty()
        return scope in granted || Scope.SERVER_ADMIN in granted || (scope == Scope.SERVER_VIEW && granted.isNotEmpty())
    }

    /** Server permissions this user may give to or take from someone else on that server. */
    fun grantable(serverId: String): Set<Scope> =
        if (!can(Scope.SERVER_USERS_MANAGE, serverId)) emptySet()
        else Scope.entries.filterTo(LinkedHashSet()) { it.perServer && can(it, serverId) }
}

sealed interface GrantDecision {
    data class Allowed(val scopes: Set<Scope>) : GrantDecision
    data class Refused(val reason: GrantRefusal) : GrantDecision
}

enum class GrantRefusal { NOT_A_MANAGER, OWN_ACCESS, TARGET_IS_ADMIN, WRONG_LEVEL, NOT_HELD }

/**
 * Decides whether [caller] may replace the target's permissions on one server with [requested].
 * An empty set removes access. Every scope that would be added or removed must be one the caller holds.
 */
fun decideServerGrants(caller: Access, target: Access, sameUser: Boolean, serverId: String, requested: Set<Scope>): GrantDecision {
    val grantable = caller.grantable(serverId)
    val wanted = normalizeServerScopes(requested)
    val current = target.servers[serverId].orEmpty()
    val changed = (wanted - current) + (current - wanted)
    val refusal = when {
        grantable.isEmpty() -> GrantRefusal.NOT_A_MANAGER
        sameUser -> GrantRefusal.OWN_ACCESS
        target.isAdmin && !caller.isAdmin -> GrantRefusal.TARGET_IS_ADMIN
        requested.any { !it.perServer } -> GrantRefusal.WRONG_LEVEL
        !grantable.containsAll(changed) -> GrantRefusal.NOT_HELD
        else -> return GrantDecision.Allowed(wanted)
    }
    return GrantDecision.Refused(refusal)
}

/** The same for panel-wide permissions, which only an admin can change. */
fun decideGlobalGrants(caller: Access, sameUser: Boolean, requested: Set<Scope>): GrantDecision {
    val refusal = when {
        !caller.isAdmin -> GrantRefusal.NOT_A_MANAGER
        sameUser -> GrantRefusal.OWN_ACCESS
        requested.any { it.perServer } -> GrantRefusal.WRONG_LEVEL
        else -> return GrantDecision.Allowed(requested)
    }
    return GrantDecision.Refused(refusal)
}

/** Any access includes seeing the server. */
fun normalizeServerScopes(scopes: Set<Scope>): Set<Scope> = if (scopes.isEmpty()) scopes else scopes + Scope.SERVER_VIEW

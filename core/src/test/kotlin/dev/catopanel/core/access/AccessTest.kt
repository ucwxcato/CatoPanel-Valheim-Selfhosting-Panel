package dev.catopanel.core.access

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class AccessTest {
    private val none = Access(emptySet(), emptyMap())
    private val admin = Access(setOf(Scope.ADMIN), emptyMap())
    private fun on(server: String, vararg scopes: Scope) = Access(emptySet(), mapOf(server to scopes.toSet()))
    private val serverScopes = Scope.entries.filter { it.perServer }

    @Test
    fun `admin and server admin imply the rest, but only at their level`() {
        for (scope in Scope.entries) {
            if (!scope.perServer) {
                assertTrue(admin.can(scope))
                assertFalse(on("a", Scope.SERVER_ADMIN).can(scope), scope.id)
            } else {
                assertTrue(admin.can(scope, "a"))
                assertTrue(on("a", Scope.SERVER_ADMIN).can(scope, "a"))
                assertFalse(on("a", Scope.SERVER_ADMIN).can(scope, "b"), "leaks to another server: ${scope.id}")
                assertFalse(none.can(scope, "a"))
            }
        }
    }

    @Test
    fun `one permission gives itself and view, nothing more`() {
        for (held in serverScopes - Scope.SERVER_ADMIN) for (asked in serverScopes) {
            assertEquals(asked == held || asked == Scope.SERVER_VIEW, on("a", held).can(asked, "a"), "${held.id} -> ${asked.id}")
        }
    }

    @Test
    fun `asking at the wrong level is a programming error, not a yes`() {
        assertThrows(IllegalArgumentException::class.java) { admin.can(Scope.SERVER_VIEW) }
        assertThrows(IllegalArgumentException::class.java) { admin.can(Scope.ADMIN, "a") }
    }

    private fun refusal(caller: Access, target: Access, requested: Set<Scope>, self: Boolean = false) =
        (decideServerGrants(caller, target, self, "a", requested) as? GrantDecision.Refused)?.reason

    @Test
    fun `nobody can give, change or remove what they do not hold`() {
        val manager = on("a", Scope.SERVER_USERS_MANAGE, Scope.SERVER_START)
        assertEquals(null, refusal(manager, none, setOf(Scope.SERVER_START)))
        assertEquals(GrantRefusal.NOT_HELD, refusal(manager, none, setOf(Scope.SERVER_MODS_MANAGE)))
        assertEquals(GrantRefusal.NOT_HELD, refusal(manager, none, setOf(Scope.SERVER_ADMIN)))
        val modder = on("a", Scope.SERVER_VIEW, Scope.SERVER_MODS_MANAGE)
        assertEquals(GrantRefusal.NOT_HELD, refusal(manager, modder, emptySet()))
        assertEquals(GrantRefusal.NOT_HELD, refusal(manager, modder, setOf(Scope.SERVER_START)))
        // Leaving that one alone while changing another is fine.
        assertEquals(null, refusal(manager, modder, setOf(Scope.SERVER_MODS_MANAGE, Scope.SERVER_START)))
        // Holding every single scope is still not server.admin, which also covers scopes added later.
        val everything = on("a", *(serverScopes - Scope.SERVER_ADMIN).toTypedArray())
        assertEquals(GrantRefusal.NOT_HELD, refusal(everything, none, setOf(Scope.SERVER_ADMIN)))
        assertEquals(null, refusal(on("a", Scope.SERVER_ADMIN), none, setOf(Scope.SERVER_ADMIN)))
    }

    @Test
    fun `other refusals`() {
        assertEquals(GrantRefusal.NOT_A_MANAGER, refusal(on("a", Scope.SERVER_START), none, setOf(Scope.SERVER_START)))
        assertEquals(GrantRefusal.NOT_A_MANAGER, refusal(on("b", Scope.SERVER_ADMIN), none, setOf(Scope.SERVER_VIEW)))
        assertEquals(GrantRefusal.OWN_ACCESS, refusal(admin, admin, setOf(Scope.SERVER_START), self = true))
        assertEquals(GrantRefusal.TARGET_IS_ADMIN, refusal(on("a", Scope.SERVER_ADMIN), admin, setOf(Scope.SERVER_START)))
        assertEquals(GrantRefusal.WRONG_LEVEL, refusal(admin, none, setOf(Scope.ADMIN)))
        val users = Access(setOf(Scope.USERS_MANAGE), emptyMap())
        assertEquals(GrantDecision.Refused(GrantRefusal.NOT_A_MANAGER), decideGlobalGrants(users, false, setOf(Scope.USERS_VIEW)))
        assertEquals(GrantDecision.Refused(GrantRefusal.OWN_ACCESS), decideGlobalGrants(admin, true, emptySet()))
        assertEquals(GrantDecision.Refused(GrantRefusal.WRONG_LEVEL), decideGlobalGrants(admin, false, setOf(Scope.SERVER_VIEW)))
        assertEquals(GrantDecision.Allowed(setOf(Scope.ADMIN)), decideGlobalGrants(admin, false, setOf(Scope.ADMIN)))
    }

    @Test
    fun `no allowed change ever gives more than the caller has`() {
        val random = Random(20261225)
        fun some() = serverScopes.filterTo(HashSet()) { random.nextInt(4) == 0 }
        repeat(20_000) {
            val caller = Access(emptySet(), mapOf("a" to some() + Scope.SERVER_USERS_MANAGE))
            val target = Access(emptySet(), mapOf("a" to some()))
            val decision = decideServerGrants(caller, target, false, "a", some())
            if (decision is GrantDecision.Allowed) {
                val after = Access(emptySet(), mapOf("a" to decision.scopes))
                for (scope in serverScopes) {
                    assertTrue(!after.can(scope, "a") || caller.can(scope, "a") || target.can(scope, "a"), scope.id)
                    assertTrue(after.can(scope, "a") || caller.can(scope, "a") || !target.can(scope, "a"), "removed ${scope.id}")
                }
            }
        }
    }

    @Test
    fun `presets match the plan`() {
        fun ids(preset: RolePreset) = preset.scopes.map { it.id.removePrefix("server.") }.sorted()
        assertEquals(listOf("console.view", "view"), ids(RolePreset.VIEWER))
        assertEquals(listOf("console.view", "lists.edit", "lists.view", "view"), ids(RolePreset.MODERATOR))
        assertEquals((ids(RolePreset.MODERATOR) + listOf("audit.view", "install", "settings.view", "start", "stop")).sorted(), ids(RolePreset.OPERATOR))
        assertTrue(Scope.SERVER_USERS_MANAGE !in RolePreset.MANAGER.scopes && Scope.SERVER_SECRETS_VIEW !in RolePreset.MANAGER.scopes)
        assertTrue(RolePreset.entries.all { preset -> preset.scopes.all { it.perServer } && Scope.SERVER_VIEW in preset.scopes })
    }
}

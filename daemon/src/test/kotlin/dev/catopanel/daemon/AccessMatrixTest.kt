package dev.catopanel.daemon

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.http.Need
import dev.catopanel.daemon.http.RouteRuleKey
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.Client
import dev.catopanel.daemon.security.sha256Hex
import io.ktor.http.HttpMethod
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.getAllRoutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

private const val SERVER = "abc123def456"
private const val OTHER = "zzz999zzz999"

/** Every route against every kind of caller. */
class AccessMatrixTest {
    @TempDir
    lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private class Found(val method: String, val path: String, val need: Need?, val recent: Boolean)

    private fun TestPanel.apiRoutes() = routes.getAllRoutes().mapNotNull { route ->
        val method = (route.selector as? HttpMethodRouteSelector)?.method ?: HttpMethod("ANY")
        val path = route.toString().substringBefore("/(method:")
        val rule = route.attributes.getOrNull(RouteRuleKey)
        if (path.startsWith("/api/v1/")) Found(method.value, path.removePrefix("/api/v1"), rule?.need, rule?.recentSignIn == true) else null
    }

    @Test
    fun `every route has a rule, and it is the one in the contract`() = panel.test {
        val built = apiRoutes()
        assertTrue(built.size > 25, "${built.size} routes")
        assertEquals(emptyList<String>(), built.filter { it.need == null }.map { "${it.method} ${it.path}" }, "routes without a scope")

        @Suppress("UNCHECKED_CAST")
        val contract = (OpenApi.document["paths"] as Map<String, Map<String, Any>>).flatMap { (path, item) ->
            item.filterKeys { it in setOf("get", "post", "put", "patch", "delete") }.map { (method, value) ->
                val operation = value as Map<String, Any>
                val scope = when (val it = operation["x-scope"]) { is List<*> -> it.joinToString("+"); else -> it.toString() }
                "${method.uppercase()} $path" to "$scope recent=${operation["x-recent-sign-in"] == true}"
            }
        }.toMap()
        for (route in built) assertEquals(contract["${route.method} ${route.path}"], "${route.need!!.label} recent=${route.recent}", "${route.method} ${route.path}")

        assertEquals(emptySet<String>(), contract.keys - built.map { "${it.method} ${it.path}" }.toSet(), "in the contract but not built")
    }

    @Test
    fun `scope names are the same in the contract`() {
        @Suppress("UNCHECKED_CAST")
        val schemas = (OpenApi.document["components"] as Map<String, Map<String, Map<String, Any>>>).getValue("schemas")
        assertEquals(schemas.getValue("Scope")["enum"], Scope.entries.map { it.id })
    }

    /** Calls a route with harmless input. What matters is only whether the caller got past the permission check. */
    private suspend fun Browser.attempt(route: Found): String {
        val path = route.path.replace("{serverId}", SERVER).replace(Regex("""\{\w+}"""), "nobody")
        if (path.endsWith("/events") || path.endsWith("/stream")) return peek(path)
        return send(route.method, path, "{}".takeIf { route.method != "GET" }, mapOf("If-Match" to "x")).code().trim()
    }

    @Test
    fun `each route refuses everyone who lacks its scope, and lets through who has it`() = panel.test {
        server(SERVER)
        server(OTHER)
        val scoped = apiRoutes().filter { it.need is Need.Scopes }
        val stranger = Browser(this)
        for (route in apiRoutes().filter { it.need !is Need.Public && it.need !is Need.Challenge }) {
            assertEquals("401 SIGNED_OUT", stranger.attempt(route), "${route.method} ${route.path}")
        }
        for (scope in scoped.flatMap { (it.need as Need.Scopes).scopes.toList() }.distinct()) {
            val rest = Scope.entries.toSet() - scope - Scope.ADMIN - Scope.SERVER_ADMIN
            user("without-${scope.id}", rest.filter { !it.perServer }.toSet(), mapOf(SERVER to rest.filter { it.perServer }.toSet(), OTHER to setOf(Scope.SERVER_ADMIN)))
            user("only-${scope.id}", setOf(scope).filter { !it.perServer }.toSet(), if (scope.perServer) mapOf(SERVER to setOf(scope)) else emptyMap())
            val without = signedIn("without-${scope.id}")
            val only = signedIn("only-${scope.id}")
            for (route in scoped.filter { scope in (it.need as Need.Scopes).scopes }) {
                val name = "${route.method} ${route.path}"
                // server.view comes with any other permission on the server, so nothing can be "everything but view".
                if (scope != Scope.SERVER_VIEW) assertEquals("403 FORBIDDEN", without.attempt(route), name)
                if ((route.need as Need.Scopes).scopes.size > 1) assertEquals("403 FORBIDDEN", only.attempt(route), "$name with half of what it needs")
                else assertFalse(only.attempt(route) in setOf("403 FORBIDDEN", "401 SIGNED_OUT"), "$name refused its own scope")
            }
        }
        for ((index, route) in scoped.filter { (it.need as Need.Scopes).scopes.size > 1 }.withIndex()) {
            user("both-$index", servers = mapOf(SERVER to (route.need as Need.Scopes).scopes.toSet()))
            assertFalse(signedIn("both-$index").attempt(route).startsWith("403"), route.path)
        }
        assertTrue(audit().any { "DENIED" in it }, "refusals are recorded")
    }

    @Test
    fun `a server you cannot see looks like one that does not exist`() = panel.test {
        server(SERVER)
        user("Astrid", setOf(Scope.USERS_MANAGE, Scope.USERS_VIEW), mapOf(OTHER to emptySet()))
        val astrid = signedIn("Astrid")
        for (route in apiRoutes().filter { "{serverId}" in it.path }) {
            assertEquals("404 NOT_FOUND", astrid.attempt(route), "${route.method} ${route.path}")
        }
        assertEquals("[]", astrid.send("GET", "/servers").json().toString())
    }

    @Test
    fun `routes that need a recent sign-in ask again after ten minutes`() = panel.test {
        server(SERVER)
        user("Owner", setOf(Scope.ADMIN))
        val owner = signedIn("Owner")
        now += 10 * 60_000
        val recent = apiRoutes().filter { it.recent }
        assertTrue(recent.size >= 10)
        for (route in recent) assertEquals("403 RECENT_SIGN_IN_REQUIRED", owner.attempt(route), "${route.method} ${route.path}")
        assertEquals("400 INVALID_INPUT", owner.send("POST", "/auth/reauth", """{"password":"wrong"}""").code())
        assertEquals("204 ", owner.send("POST", "/auth/reauth", """{"password":"$PASSWORD"}""").code())
        assertEquals("404 NOT_FOUND", owner.send("POST", "/users/nobody/end-sessions").code())
    }

    @Test
    fun `a moderator can edit lists but not see settings`() = panel.test {
        server(SERVER)
        val id = user("Bjorn", servers = mapOf(SERVER to RolePreset.MODERATOR.scopes))
        val actor = Actor(id, "Bjorn", "", "", now, Client("127.0.0.1", null, "r"))
        services.access.require(actor, listOf(Scope.SERVER_LISTS_EDIT), SERVER, "test")
        val refused = runCatching { services.access.require(actor, listOf(Scope.SERVER_SETTINGS_VIEW), SERVER, "test") }
        assertEquals("FORBIDDEN", refused.exceptionOrNull()?.message)
    }

    @Test
    fun `a live stream ends soon after access is removed or the user signs out`() = panel.test {
        server(SERVER)
        val id = user("Bjorn", servers = mapOf(SERVER to setOf(Scope.SERVER_CONSOLE_VIEW)))
        user("Owner", setOf(Scope.ADMIN))
        val owner = signedIn("Owner")
        suspend fun closesAfter(change: suspend (Browser) -> Unit) {
            val bjorn = signedIn("Bjorn")
            val actor = Actor(id, "Bjorn", sha256Hex(bjorn.cookie!!), "", now, Client("127.0.0.1", null, "r"))
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val stream = launch { services.access.whileAllowed(actor, Scope.SERVER_CONSOLE_VIEW, SERVER, everyMs = 50) { started.complete(Unit); awaitCancellation() } }
                started.await()
                kotlinx.coroutines.delay(200)
                assertTrue(stream.isActive, "closed too early")
                change(bjorn)
                withTimeout(2_000) { stream.join() }
            }
        }
        closesAfter { it.send("POST", "/auth/logout") }
        closesAfter {
            val version = owner.send("GET", "/servers/$SERVER/members").json().at("members")!!.let { list ->
                (list as kotlinx.serialization.json.JsonArray).first { m -> m.text("username") == "Bjorn" }.text("version")
            }
            assertEquals("204 ", owner.send("DELETE", "/servers/$SERVER/members/$id", headers = mapOf("If-Match" to version)).code())
        }
    }
}

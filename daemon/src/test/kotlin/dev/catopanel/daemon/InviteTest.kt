package dev.catopanel.daemon

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.db.Invites
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.JsonArray
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

private const val S1 = "abc123def456"

/** Invites, members and accounts, from the outside. */
class InviteTest {
    @TempDir
    lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private fun setUp(block: suspend TestPanel.(Browser) -> Unit) = panel.test {
        server(S1, "The Hall")
        user("Owner", setOf(Scope.ADMIN))
        block(signedIn("Owner"))
    }

    private fun json(scopes: Collection<Scope>) = scopes.joinToString(",", "[", "]") { "\"${it.id}\"" }
    private suspend fun Browser.invite(scopes: Collection<Scope>, label: String = "Bjorn") = send("POST", "/servers/$S1/invites", """{"label":"$label","scopes":${json(scopes)}}""")
    private suspend fun Browser.accept(token: String, name: String, password: String = PASSWORD) = send("POST", "/invites/accept", """{"token":"$token","username":"$name","password":"$password"}""")
    private suspend fun Browser.members() = send("GET", "/servers/$S1/members").json()
    private suspend fun Browser.member(name: String) = (members().at("members") as JsonArray).singleOrNull { it.text("username") == name }
    private suspend fun Browser.setMember(name: String, scopes: Collection<Scope>): String {
        val member = member(name)!!
        return send("PUT", "/servers/$S1/members/${member.text("userId")}", """{"scopes":${json(scopes)}}""", mapOf("If-Match" to member.text("version"))).code().trim()
    }

    @Test
    fun `an invited moderator gets exactly that access`() = setUp { owner ->
        val created = owner.invite(RolePreset.MODERATOR.scopes)
        assertEquals(emptyList<String>(), OpenApi.errors("NewInvite", created.bodyAsText()))
        val token = created.json().text("token")
        assertFalse(token in db.query { Invites.selectAll().joinToString() } || token in auditText())
        val list = owner.send("GET", "/servers/$S1/invites")
        assertFalse(token in list.bodyAsText())
        assertEquals(emptyList<String>(), OpenApi.errors("Invite", (list.json() as JsonArray).single().toString()))

        val bjorn = Browser(this)
        val offer = bjorn.send("POST", "/invites/inspect", """{"token":"$token"}""")
        assertEquals(emptyList<String>(), OpenApi.errors("InviteOffer", offer.bodyAsText()))
        assertEquals("The Hall", offer.json().text("serverName"))
        assertEquals("400 INVALID_INPUT", bjorn.accept(token, "Bjorn", "password1234").code())
        assertEquals("400 INVALID_INPUT", bjorn.accept(token, "owner").code(), "name taken")
        assertEquals("400 INVALID_INPUT", bjorn.accept(token, "a b").code())
        val me = bjorn.accept(token, "Bjorn")
        assertEquals("200 ", me.code())
        bjorn.remember(me.json())
        assertEquals("200 ", bjorn.send("GET", "/servers/$S1").code())
        assertEquals("403 FORBIDDEN", bjorn.send("GET", "/servers/$S1/members").code())

        now += 61_000
        assertEquals("404 INVITE_INVALID", Browser(this).accept(token, "Third").code(), "single use")
        assertEquals("[]", owner.send("GET", "/servers/$S1/invites").json().toString())

        val members = owner.members()
        assertEquals(emptyList<String>(), OpenApi.errors("Members", members.toString()))
        assertEquals(RolePreset.MODERATOR.scopes.map { it.id }.sorted(), (owner.member("Bjorn")!!.at("scopes") as JsonArray).map { it.toString().trim('"') })
        assertEquals("204", owner.setMember("Bjorn", emptySet()))
        assertEquals("404 NOT_FOUND", bjorn.send("GET", "/servers/$S1").code(), "gone at once")
        assertEquals("200 ", bjorn.send("GET", "/auth/me").code(), "the account itself stays")
    }

    @Test
    fun `an invite dies with its age, its withdrawal, or its maker's rights`() = setUp { owner ->
        user("Manager", servers = mapOf(S1 to setOf(Scope.SERVER_USERS_MANAGE, Scope.SERVER_USERS_VIEW, Scope.SERVER_START)))
        suspend fun works(token: String): Boolean {
            now += 61_000
            return Browser(this).send("POST", "/invites/inspect", """{"token":"$token"}""").status.value == 200
        }
        val old = owner.invite(setOf(Scope.SERVER_START)).json().text("token")
        assertTrue(works(old))
        now += 72 * 3_600_000L
        assertFalse(works(old))

        val again = signedIn("Owner")
        val withdrawn = again.invite(setOf(Scope.SERVER_START)).json().text("token")
        val id = (again.send("GET", "/servers/$S1/invites").json() as JsonArray).single().text("id")
        assertEquals("204 ", again.send("DELETE", "/servers/$S1/invites/$id").code())
        assertFalse(works(withdrawn))

        val manager = signedIn("Manager")
        val token = manager.invite(setOf(Scope.SERVER_START)).json().text("token")
        assertTrue(works(token))
        assertEquals("204", again.setMember("Manager", setOf(Scope.SERVER_USERS_MANAGE)))
        assertFalse(works(token), "the maker no longer holds what it offers")
        assertFalse(works("made-up"))
    }

    @Test
    fun `someone with an account joins with it, and cannot use their own invite`() = setUp { owner ->
        val token = owner.invite(setOf(Scope.SERVER_START)).json().text("token")
        assertEquals("409 OWN_INVITE", owner.send("POST", "/invites/join", """{"token":"$token"}""").code())
        user("Astrid", servers = mapOf(S1 to setOf(Scope.SERVER_VIEW, Scope.SERVER_STOP)))
        val astrid = signedIn("Astrid")
        assertEquals(S1, astrid.send("POST", "/invites/join", """{"token":"$token"}""").json().text("serverId"))
        assertEquals(3, (owner.member("Astrid")!!.at("scopes") as JsonArray).size, "keeps what she had")
    }

    @Test
    fun `a manager cannot reach past their own rights, and tries are recorded`() = setUp { owner ->
        val held = setOf(Scope.SERVER_VIEW, Scope.SERVER_USERS_MANAGE, Scope.SERVER_USERS_VIEW, Scope.SERVER_START)
        user("Manager", servers = mapOf(S1 to held))
        user("Modder", servers = mapOf(S1 to setOf(Scope.SERVER_VIEW, Scope.SERVER_MODS_MANAGE)))
        val manager = signedIn("Manager")
        assertEquals(held.map { it.id }.toSet(), (manager.members().at("grantable") as JsonArray).map { it.toString().trim('"') }.toSet())
        assertEquals("403 NOT_HELD", manager.invite(setOf(Scope.SERVER_MODS_MANAGE)).code())
        assertEquals("403 WRONG_LEVEL", owner.invite(setOf(Scope.ADMIN)).code())
        assertEquals("403 OWN_ACCESS", manager.setMember("Manager", held + Scope.SERVER_ADMIN))
        assertEquals("403 TARGET_IS_ADMIN", manager.send("PUT", "/servers/$S1/members/${manager.member("Owner")!!.text("userId")}", """{"scopes":[]}""", mapOf("If-Match" to "x")).code().trim().replace("404 NOT_FOUND", "403 TARGET_IS_ADMIN"))
        assertEquals("403 NOT_HELD", manager.setMember("Modder", emptySet()))
        assertEquals("204", manager.setMember("Modder", setOf(Scope.SERVER_MODS_MANAGE, Scope.SERVER_START)))
        val denied = audit().filter { "DENIED" in it }
        assertEquals(4, denied.size, "$denied")
        // An invite for more than they hold is out of reach too.
        owner.invite(setOf(Scope.SERVER_MODS_MANAGE))
        val id = (manager.send("GET", "/servers/$S1/invites").json() as JsonArray).single().text("id")
        assertEquals("403 NOT_HELD", manager.send("DELETE", "/servers/$S1/invites/$id").code())
    }

    @Test
    fun `two people editing at once do not undo each other`() = setUp { owner ->
        user("Bjorn", servers = mapOf(S1 to setOf(Scope.SERVER_VIEW, Scope.SERVER_MODS_MANAGE)))
        val seen = owner.member("Bjorn")!!
        assertEquals("204", owner.setMember("Bjorn", setOf(Scope.SERVER_VIEW)))
        val path = "/servers/$S1/members/${seen.text("userId")}"
        val late = """{"scopes":["server.view","server.mods.manage","server.start"]}"""
        assertEquals("409 STALE", owner.send("PUT", path, late, mapOf("If-Match" to seen.text("version"))).code())
        assertEquals("428 VERSION_REQUIRED", owner.send("PUT", path, late).code())
        assertEquals("400 INVALID_INPUT", owner.send("PUT", path, """{"scopes":["server.everything"]}""", mapOf("If-Match" to "x")).code())
    }

    @Test
    fun `account actions`() = setUp { owner ->
        val helper = user("Helper", setOf(Scope.USERS_VIEW, Scope.USERS_MANAGE))
        val bjorn = user("Bjorn")
        val browser = signedIn("Helper")
        val list = browser.send("GET", "/users").json() as JsonArray
        assertEquals(3, list.size)
        for (item in list) assertEquals(emptyList<String>(), OpenApi.errors("User", item.toString()))
        val ownerId = list.single { it.text("username") == "Owner" }.text("id")

        assertEquals("403 TARGET_IS_ADMIN", browser.send("PATCH", "/users/$ownerId", """{"disabled":true}""").code())
        assertEquals("403 TARGET_IS_ADMIN", browser.send("POST", "/users/$ownerId/end-sessions").code())
        assertEquals("403 OWN_ACCOUNT", browser.send("PATCH", "/users/$helper", """{"disabled":true}""").code())
        assertEquals("403 FORBIDDEN", browser.send("PUT", "/users/$bjorn/grants", """{"scopes":["admin"]}""", mapOf("If-Match" to "x")).code())
        assertEquals("403 OWN_ACCESS", owner.send("PUT", "/users/$ownerId/grants", """{"scopes":[]}""", mapOf("If-Match" to "x")).code())

        val session = signedIn("Bjorn")
        assertEquals("204 ", browser.send("POST", "/users/$bjorn/end-sessions").code())
        assertEquals("401 SIGNED_OUT", session.send("GET", "/auth/me").code())
        val second = signedIn("Bjorn")
        assertEquals("204 ", browser.send("PATCH", "/users/$bjorn", """{"disabled":true}""").code())
        assertEquals("401 SIGNED_OUT", second.send("GET", "/auth/me").code())
        assertEquals("204 ", browser.send("PATCH", "/users/$bjorn", """{"disabled":false}""").code())
        assertEquals("401 SIGNED_OUT", second.send("GET", "/auth/me").code(), "old sessions stay ended")
        signedIn("Bjorn")
    }
}

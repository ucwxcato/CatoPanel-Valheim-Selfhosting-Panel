package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.db.AuditEvents
import dev.catopanel.daemon.db.Servers
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ActivityTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private fun JsonElement.actions() = at("events")!!.jsonArray.map { it.text("action") }
    private suspend fun Browser.activity(path: String): JsonElement = send("GET", path).let {
        assertEquals(200, it.status.value, it.bodyAsText())
        assertEquals(emptyList<String>(), OpenApi.errors("ActivityPage", it.bodyAsText()))
        it.json()
    }

    @Test
    fun `shows what happened, newest first, and addresses only for the whole panel`() = panel.test {
        server(HALL, "The hall")
        server(FORGE, "The forge")
        user("Astrid", setOf(Scope.ADMIN))
        user("Bjorn", servers = mapOf(HALL to setOf(Scope.SERVER_VIEW, Scope.SERVER_AUDIT_VIEW)))
        val astrid = signedIn("Astrid")
        val bjorn = signedIn("Bjorn")
        assertEquals("200 ", astrid.send("POST", "/servers/$HALL/settings/reveal-password").code())
        assertEquals("200 ", astrid.send("POST", "/servers/$FORGE/settings/reveal-password").code())
        assertEquals("403 FORBIDDEN", bjorn.send("GET", "/servers/$HALL/mods").code())

        val all = astrid.activity("/audit")
        assertEquals(listOf("GET /servers/{serverId}/mods", "settings.reveal", "settings.reveal", "auth.login", "auth.login"), all.actions())
        val events = all.at("events")!!.jsonArray
        assertEquals(listOf("Bjorn", "DENIED", "The hall"), listOf("actor", "outcome", "serverName").map(events[0]::text))
        assertEquals("server.mods.view", events[0].at("details")!!.at("missing")!!.jsonArray[0].toString().trim('"'))
        assertTrue(events.all { it.at("ip") != null })

        val hall = bjorn.activity("/servers/$HALL/audit")
        assertEquals(listOf("GET /servers/{serverId}/mods", "settings.reveal"), hall.actions(), "nothing of the other server, and no sign-ins")
        assertTrue(hall.at("events")!!.jsonArray.all { it.at("ip") == null })

        assertEquals(listOf("auth.login", "auth.login"), astrid.activity("/audit?group=SIGN_IN").actions())
        assertEquals(listOf("settings.reveal", "settings.reveal"), astrid.activity("/audit?group=SETTINGS").actions())
        assertEquals(1, astrid.activity("/audit?group=PROBLEMS").actions().size)
        assertEquals("403 FORBIDDEN", bjorn.send("GET", "/audit").code())
        assertEquals("404 NOT_FOUND", bjorn.send("GET", "/servers/$FORGE/audit").code())
        assertEquals("400 BAD_REQUEST", astrid.send("GET", "/audit?group=NOPE").code())
        assertEquals("400 BAD_REQUEST", astrid.send("GET", "/audit?before=yesterday").code())

        db.query { Servers.update({ Servers.id eq FORGE }) { it[deletedAt] = now } }
        assertEquals("The forge", astrid.activity("/audit?group=SETTINGS").at("events")!!.jsonArray[0].text("serverName"), "a deleted server keeps its name")
    }

    @Test
    fun `older pages miss nothing and repeat nothing, also when many things happen at once`() = panel.test {
        user("Astrid", setOf(Scope.ADMIN))
        val astrid = signedIn("Astrid")
        val total = db.query {
            // Ten at a time in the same millisecond.
            repeat(120) { dev.catopanel.daemon.service.audit(now + it / 10, dev.catopanel.daemon.service.Client("127.0.0.1", null, "r"), null, "ctl", "mods.install", target = "$it") }
            AuditEvents.selectAll().count().toInt()
        }
        val seen = ArrayList<String>()
        var before: String? = null
        do {
            val page = astrid.activity("/audit" + (before?.let { "?before=$it" } ?: ""))
            val events = page.at("events")!!.jsonArray
            assertTrue(events.size <= 50)
            seen += events.map { it.text("id") }
            before = page.at("next")?.let { page.text("next") }
        } while (before != null)
        assertEquals(total, seen.size)
        assertEquals(total, seen.toSet().size)
    }

    @Test
    fun `entries go after the time in the config, and not before`() = panel.test {
        user("Astrid", setOf(Scope.ADMIN))
        signedIn("Astrid")
        now += 179 * DAY
        signedIn("Astrid")
        assertEquals(0, services.activity.dropOld())
        now += 2 * DAY
        assertEquals(1, services.activity.dropOld())
        assertEquals(1, audit().size)
    }

    private companion object {
        const val HALL = "abc123def456"
        const val FORGE = "zzz999zzz999"
        const val DAY = 86_400_000L
    }
}

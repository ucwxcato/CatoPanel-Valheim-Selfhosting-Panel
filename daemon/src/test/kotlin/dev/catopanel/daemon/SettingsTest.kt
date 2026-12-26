package dev.catopanel.daemon

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import dev.catopanel.core.launch.LaunchFile
import dev.catopanel.core.lifecycle.UnitActivity
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

private const val HALL = "abc123def456"
private const val OTHER = "zzz999zzz999"

class SettingsTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private suspend fun TestPanel.owner(): Browser { server(HALL, "The hall"); user("Owner", setOf(Scope.ADMIN)); return signedIn("Owner") }
    private suspend fun Browser.settings() = send("GET", "/servers/$HALL/settings").json()
    private fun JsonElement.with(vararg changes: Pair<String, Any?>): String = JsonObject(
        (at("draft") as JsonObject).toMutableMap().apply {
            for ((name, value) in changes) when (value) {
                null -> remove(name)
                is JsonElement -> put(name, value)
                is Int -> put(name, JsonPrimitive(value))
                is Boolean -> put(name, JsonPrimitive(value))
                else -> put(name, JsonPrimitive("$value"))
            }
        },
    ).toString()
    private suspend fun Browser.draft(vararg changes: Pair<String, Any?>): HttpResponse {
        val now = settings()
        return send("PUT", "/servers/$HALL/settings/draft", now.with(*changes), mapOf("If-Match" to now.text("revision")))
    }
    private suspend fun Browser.preview(): HttpResponse = send("POST", "/servers/$HALL/settings/preview", """{"revision":${settings().text("revision")}}""")
    private suspend fun Browser.apply(preview: JsonElement, name: String? = null): HttpResponse = send(
        "POST", "/servers/$HALL/settings/apply",
        """{"revision":${preview.text("revision")},"previewHash":"${preview.text("previewHash")}"${name?.let { ",\"confirmName\":\"$it\"" }.orEmpty()}}""",
    )
    private suspend fun Browser.change(vararg changes: Pair<String, Any?>) {
        assertEquals("200 ", draft(*changes).code())
        val preview = preview().json()
        assertEquals("200 ", apply(preview, "The hall").code())
    }
    private suspend fun fields(response: HttpResponse) = (response.json().at("fieldErrors") as JsonObject).keys
    private fun JsonElement.list(name: String) = (at(name) as JsonArray).map { it.jsonPrimitive.content }
    private fun valid(schema: String, json: JsonElement) = assertEquals(emptyList<String>(), OpenApi.errors(schema, json.toString()))
    private fun rules(preset: String = "hard", key: String = "nomap") = kotlinx.serialization.json.Json.parseToJsonElement("""{"preset":"$preset","modifiers":{"raids":"none"},"keys":["$key"]}""")

    @Test
    fun `a draft changes nothing until it is reviewed and applied`() = panel.test {
        val owner = owner()
        valid("SettingsView", owner.settings())
        val saved = owner.draft("name" to "The new hall", "backups" to 6).json()
        valid("SettingsView", saved)
        assertEquals(listOf("true", "Owner"), listOf("hasDraft", "editedBy").map(saved::text))
        assertEquals("The hall" to "The new hall", saved.at("applied")!!.text("name") to saved.at("draft")!!.text("name"))
        assertTrue(live(HALL) { it.draft }.let { it.name == "The hall" && !it.restartRequired })

        val preview = owner.preview().json()
        valid("SettingsPreview", preview)
        assertEquals("""[{"field":"name","before":"The hall","after":"The new hall"},{"field":"backups","before":"4","after":"6"}]""", preview.at("changes").toString())
        assertEquals(listOf("-name 'The new hall'", "-backups 6"), preview.list("command") - preview.list("previousCommand").toSet())
        assertEquals("false", preview.text("confirmName"))

        val applied = owner.apply(preview).json()
        assertEquals("false", applied.text("hasDraft"))
        assertEquals("The new hall", live(HALL) { !it.draft }.name)
        assertEquals("The new hall", (owner.send("GET", "/servers").json() as JsonArray).single().text("name"))
        assertTrue("panel: Settings applied by Owner" in consoleText(HALL))
        assertTrue(audit().containsAll(listOf("settings.draft OK Owner", "settings.apply OK Owner")))
    }

    @Test
    fun `a start uses what was applied, not the draft`() = panel.test {
        val owner = owner()
        suspend fun argv() = LaunchFile.decode(paths.launchFile(HALL).readBytes())!!.argv
        owner.change("port" to 2470, "world" to "Hearth")
        owner.draft("port" to 2480)
        assertEquals("202 ", owner.send("POST", "/servers/$HALL/actions/start").code())
        live(HALL) { it.state == "RUNNING" && it.operation?.finishedAt != null }
        assertTrue(argv().containsAll(listOf("2470", "Hearth")))
        assertFalse("2480" in argv())
        assertTrue(live(HALL) { it.draft }.let { !it.restartRequired && it.port == 2470 })

        // Applied while it runs: the file it would come back with after a crash stays the same.
        val before = argv()
        assertEquals(listOf("RESTART", "CONNECTIVITY"), owner.preview().json().list("impacts"))
        owner.change()
        assertTrue(live(HALL) { it.restartRequired }.port == 2480)
        assertEquals(before, argv())
        assertEquals("202 ", owner.send("POST", "/servers/$HALL/actions/restart").code())
        live(HALL) { it.state == "RUNNING" && !it.restartRequired && it.operation?.kind == "RESTART" && it.operation.finishedAt != null }
        assertTrue("2480" in argv())

        // Back to what it runs with: nothing to restart for.
        owner.change("port" to 2470)
        live(HALL) { it.restartRequired }
        owner.change("port" to 2480)
        live(HALL) { !it.restartRequired }
    }

    @Test
    fun `a preview goes stale when anything it showed has changed`() = panel.test {
        val owner = owner()
        val first = owner.settings()
        owner.draft("backups" to 5)
        assertEquals("409 STALE", owner.send("PUT", "/servers/$HALL/settings/draft", first.with("backups" to 9), mapOf("If-Match" to first.text("revision"))).code())
        assertEquals("409 STALE", owner.send("DELETE", "/servers/$HALL/settings/draft", headers = mapOf("If-Match" to first.text("revision"))).code())
        assertEquals("428 VERSION_REQUIRED", owner.send("PUT", "/servers/$HALL/settings/draft", first.with()).code())

        val preview = owner.preview().json()
        owner.draft("backups" to 7)
        assertEquals("409 STALE", owner.apply(preview).code())
        assertEquals("409 STALE", owner.send("POST", "/servers/$HALL/settings/preview", """{"revision":2}""").code())

        // The same draft, but an old world has turned up under its name.
        val again = owner.preview().json()
        val worlds = paths.servers.resolve("$HALL/save/worlds_local").createDirectories()
        worlds.resolve("Midgard.fwl").writeText("old")
        assertEquals("409 PREVIEW_STALE", owner.apply(again).code())
        assertEquals("409 PREVIEW_STALE", owner.send("POST", "/servers/$HALL/settings/apply", """{"revision":${again.text("revision")},"previewHash":"guess"}""").code())
        assertEquals("4", owner.settings().at("applied")!!.text("backups"))
    }

    @Test
    fun `changes to the world need the server's name`() = panel.test {
        val owner = owner()
        val worlds = paths.servers.resolve("$HALL/save/worlds_local").createDirectories()
        worlds.resolve("Ancient.fwl").writeText("old")
        worlds.resolve("Ancient.db").writeText("old")
        worlds.resolve("Midgard").createDirectories()
        worlds.resolve("Midgard_backup_auto-20261224").createDirectories()
        assertEquals(listOf("Ancient", "Midgard"), owner.settings().list("worlds"))

        owner.draft("worldRules" to rules())
        val rules = owner.preview().json()
        assertEquals(listOf("WORLD") to "true", rules.list("impacts") to rules.text("confirmName"))
        assertTrue(rules.list("command").takeLast(4) == listOf("-resetmodifiers", "-preset hard", "-modifier raids none", "-setkey nomap"))
        for (name in listOf(null, "the hall")) assertEquals(setOf("confirmName"), fields(owner.apply(rules, name)))
        assertEquals("200 ", owner.apply(rules, "The hall").code())

        owner.draft("world" to "Ancient")
        assertEquals(listOf("WORLD", "WORLD_CONVERSION"), owner.preview().json().list("impacts"))
    }

    @Test
    fun `mistakes are refused with their field`() = panel.test {
        val owner = owner()
        server(OTHER)
        val cases = listOf(
            "port" to 2459, "port" to 80, "name" to "", "name" to "-x", "world" to "a/b", "password" to "abc", "password" to "The hall",
            "saveIntervalSeconds" to 5, "backups" to 101,
        )
        for ((field, value) in cases) assertEquals(setOf(field), fields(owner.draft(field to value)), "$field $value")
        assertEquals(setOf("worldRules.keys"), fields(owner.draft("worldRules" to rules(key = "firehazards"))))
        assertEquals("400 BAD_REQUEST", owner.draft("extra" to 1).code())
        assertEquals("false", owner.settings().text("hasDraft"))

        // Allowed as a draft, but it cannot be applied before the pack is there.
        assertEquals("200 ", owner.draft("runner" to "BEPINEX").code())
        assertEquals(setOf("runner"), fields(owner.preview()))
        assertEquals("202 ", owner.send("POST", "/servers/$HALL/install", """{"mode":"pack"}""").code())
        assertEquals("SUCCEEDED", finished(HALL).state)
        assertEquals("READY", owner.settings().text("bepInEx"))
        owner.change()
        assertEquals("BEPINEX", live(HALL) { !it.draft }.runner)
    }

    @Test
    fun `a failed pack install leaves a server without mods as good as it was`() = panel.test {
        val owner = owner()
        packages.problem = "Thunderstore could not be reached."
        owner.send("POST", "/servers/$HALL/install", """{"mode":"pack"}""")
        assertEquals("FAILED", finished(HALL).state)
        assertEquals("STOPPED" to emptyList<String>(), live(HALL) { true }.let { it.state to it.notices })
        assertEquals("202 ", owner.send("POST", "/servers/$HALL/actions/start").code())
    }

    @Test
    fun `applying a port reserves it and gives the old one back`() = panel.test {
        val owner = owner()
        server(OTHER)
        owner.draft("port" to 2470)
        val preview = owner.preview().json()
        // Another server takes it between the review and the click.
        val taken = owner.send("POST", "/servers", """{"name":"Third","world":"Midgard","password":"longships","port":2471}""")
        assertEquals("202 ", taken.code())
        assertEquals(setOf("port"), fields(owner.apply(preview)))
        owner.change("port" to 2480)
        assertEquals("202 ", owner.send("POST", "/servers", """{"name":"Fourth","world":"Midgard","password":"longships","port":2456}""").code())
    }

    /** On a machine where PufferPanel also runs games, a stopped one still owns its ports. */
    @Test
    fun `ports kept for something else are not used, but a server keeps the ones it has`() = panel.test {
        val owner = owner()
        reservedPorts = setOf(2456, 2457, 2458, 2459, 2461)
        val offered = owner.send("GET", "/servers/defaults").json().text("port").toInt()
        assertTrue(offered !in reservedPorts && offered + 1 !in reservedPorts, "$offered")
        for (port in listOf(2458, 2460)) {
            assertEquals(setOf("port"), fields(owner.send("POST", "/servers", """{"name":"Third","world":"Midgard","password":"longships","port":$port}""")), "$port")
            assertEquals(setOf("port"), fields(owner.draft("port" to port)), "$port")
        }
        owner.change("backups" to 9)
    }

    @Test
    fun `going back to what applies leaves no draft, and discarding brings the password back too`() = panel.test {
        val owner = owner()
        owner.draft("backups" to 9)
        val same = owner.draft("backups" to 4).json()
        assertEquals("false" to "1", same.text("hasDraft") to same.text("revision"))
        val changed = owner.draft("password" to "new longships", "backups" to 9).json()
        assertEquals("true" to "3", changed.text("passwordChanged") to changed.text("revision"))
        val discarded = owner.send("DELETE", "/servers/$HALL/settings/draft", headers = mapOf("If-Match" to "3")).json()
        assertEquals(listOf("false", "false", "1"), listOf("hasDraft", "passwordChanged", "revision").map(discarded::text))
        assertEquals("""{"password":"longships"}""", owner.send("POST", "/servers/$HALL/settings/reveal-password").bodyAsText())
        assertEquals("4", owner.draft("backups" to 8).json().text("revision"), "a revision number never comes back with other content")
    }

    @Test
    fun `nothing is applied while the server is busy`() = panel.test {
        val owner = owner()
        owner.draft("backups" to 5)
        val preview = owner.preview().json()
        systemd.readyAfterMs = 5_000
        systemd.stopTakesMs = 400
        owner.send("POST", "/servers/$HALL/actions/start")
        live(HALL) { it.operation?.finishedAt != null }
        owner.send("POST", "/servers/$HALL/actions/stop")
        assertEquals("409 OPERATION_IN_PROGRESS", owner.apply(preview).code())
        finished(HALL)
        assertEquals("200 ", owner.apply(preview).code(), "whether it runs does not make a preview stale")
    }

    @Test
    fun `running without mods keeps a draft, but not its mods`() = panel.test {
        val owner = owner()
        owner.send("POST", "/servers/$HALL/install", """{"mode":"pack"}""")
        finished(HALL)
        owner.change("runner" to "BEPINEX")
        owner.draft("backups" to 7)
        assertEquals("204 ", owner.send("POST", "/servers/$HALL/install/vanilla").code())
        val now = owner.settings()
        assertEquals(listOf("4", "VANILLA"), listOf("backups", "runner").map(now.at("applied")!!::text))
        assertEquals(listOf("7", "VANILLA"), listOf("backups", "runner").map(now.at("draft")!!::text))
    }

    @Test
    fun `settings the game did not understand are pointed out`() = panel.test {
        val owner = owner()
        owner.send("POST", "/servers/$HALL/actions/start")
        live(HALL) { it.state == "RUNNING" }
        systemd.say(HALL, "Could not parse 'bogus' as a modifier")
        assertEquals(listOf("SETTING_REFUSED"), live(HALL) { it.notices.isNotEmpty() }.notices)
        systemd.set(dev.catopanel.host.supervisor.ServerUnit(dev.catopanel.host.supervisor.UnitKind.SERVER, HALL), dev.catopanel.core.lifecycle.UnitStatus(UnitActivity.INACTIVE))
        live(HALL) { "SETTING_REFUSED" !in it.notices }
    }

    @Test
    fun `showing the password needs a recent sign-in`() = panel.test {
        val owner = owner()
        now += 11 * 60_000
        assertEquals("403 RECENT_SIGN_IN_REQUIRED", owner.send("POST", "/servers/$HALL/settings/reveal-password").code())
    }

    @Test
    fun `someone who may edit but not see the password can only replace it`() = panel.test {
        val owner = owner()
        user("Manager", servers = mapOf(HALL to RolePreset.MANAGER.scopes))
        val manager = signedIn("Manager")
        assertEquals("403 FORBIDDEN", manager.send("POST", "/servers/$HALL/settings/reveal-password").code())
        assertEquals("200 ", manager.draft("password" to "new longships").code())
        assertEquals("Manager", owner.preview().json().text("editedBy"))
        val both = owner.send("POST", "/servers/$HALL/settings/reveal-password").json()
        valid("RevealedPassword", both)
        assertEquals("longships" to "new longships", both.text("password") to both.text("draftPassword"))
        assertTrue("settings.reveal OK Owner" in audit())
        assertNull(manager.settings().at("draft")!!.at("password"))
    }
}

/** The password may be in the encrypted column, in the launch file and in the answer of the one route that reveals it. */
class RedactionTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `no password in answers, activity, console, database or logs`() {
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger("ROOT") as Logger
        val level = root.level
        root.level = Level.DEBUG
        root.addAppender(lines)
        val answers = StringBuilder()
        try {
            TestPanel(dir).use { panel ->
                panel.test {
                    server(HALL, "The hall")
                    user("Owner", setOf(Scope.ADMIN))
                    val owner = signedIn("Owner")
                    suspend fun send(method: String, path: String, body: String? = null, headers: Map<String, String> = emptyMap()) =
                        owner.send(method, "/servers/$HALL$path", body, headers).bodyAsText().also { answers.append(it) }
                    val draft = (owner.send("GET", "/servers/$HALL/settings").json().at("draft") as JsonObject).toString().dropLast(1)
                    send("GET", "/settings")
                    send("PUT", "/settings/draft", """$draft,"password":"$NEW"}""", mapOf("If-Match" to "1"))
                    // Bad requests are the easiest place to repeat what was sent.
                    send("PUT", "/settings/draft", """$draft,"password":"$NEW","password2":"$NEW"}""", mapOf("If-Match" to "2"))
                    send("PUT", "/settings/draft", """$draft,"password":"$NEW"""", mapOf("If-Match" to "2"))
                    send("PUT", "/settings/draft", """$draft,"password":["$NEW"]}""", mapOf("If-Match" to "2"))
                    val preview = send("POST", "/settings/preview", """{"revision":2}""").let(kotlinx.serialization.json.Json::parseToJsonElement)
                    assertTrue("********" in preview.toString())
                    send("POST", "/settings/apply", """{"revision":2,"previewHash":"${preview.text("previewHash")}"}""")
                    send("POST", "/actions/start")
                    live(HALL) { it.state == "RUNNING" && it.operation?.finishedAt != null }
                    assertTrue(NEW in paths.launchFile(HALL).readBytes().decodeToString())
                    send("GET", "")
                    answers.append(auditText()).append(consoleText(HALL))
                    assertTrue(NEW in owner.send("POST", "/servers/$HALL/settings/reveal-password").bodyAsText())
                }
            }
        } finally {
            root.detachAppender(lines)
            root.level = level
        }
        val logged = synchronized(lines) { lines.list.toList() }.filterNotNull().joinToString("\n") { "${it.loggerName} ${it.formattedMessage} ${it.throwableProxy?.message.orEmpty()}" }
        assertTrue(logged.isNotEmpty())
        val database = Files.list(dir).use { all -> all.filter { it.fileName.toString().startsWith("api.db") }.toList() }.joinToString("") { it.readBytes().toString(Charsets.ISO_8859_1) }
        for (password in listOf(NEW, "longships")) for ((place, text) in mapOf("answers" to answers.toString(), "database" to database, "logs" to logged)) {
            assertFalse(password in text, "$password in $place: ${text.lines().firstOrNull { password in it }?.take(300)}")
        }
    }

    private companion object { const val NEW = "Xq7-wintermead" }
}

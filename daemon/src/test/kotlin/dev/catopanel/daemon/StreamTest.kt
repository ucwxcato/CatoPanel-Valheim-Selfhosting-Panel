package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.http.SESSION_COOKIE
import dev.catopanel.daemon.servers.ConsoleLog
import dev.catopanel.daemon.servers.Cursor
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readLine
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE

private const val HALL = "abc123def456"

class StreamTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private class Event(val name: String, val data: JsonElement, val id: String?)

    /** Reads a stream until [use] is done with it. */
    private suspend fun Browser.stream(path: String, after: String? = null, use: suspend (Channel<Event>, Job) -> Unit) = coroutineScope {
        val events = Channel<Event>(Channel.UNLIMITED)
        val reader = launch {
            panel.http.prepareGet("/api/v1$path") {
                header("Cookie", "$SESSION_COOKIE=$cookie")
                if (after != null) header("Last-Event-ID", after)
            }.execute { response ->
                assertEquals("text/event-stream", response.headers["Content-Type"]?.substringBefore(';'), "${response.status}")
                assertEquals("no", response.headers["X-Accel-Buffering"])
                val body = response.bodyAsChannel()
                var fields = mutableMapOf<String, String>()
                while (true) {
                    val line = body.readLine() ?: break
                    if (line.isEmpty()) {
                        fields["event"]?.let { events.send(Event(it, Json.parseToJsonElement(fields.getValue("data")), fields["id"])) }
                        fields = mutableMapOf()
                    } else if (!line.startsWith(":")) fields[line.substringBefore(": ")] = line.substringAfter(": ")
                }
            }
        }
        withTimeout(15_000) { use(events, reader) }
        reader.cancel()
    }

    private fun Event.lines() = (data.at("lines") as JsonArray).map { it.text("text") }
    private suspend fun Channel<Event>.linesUntil(last: String): List<Event> = buildList { do add(receive()) while (this.none { it.name == "lines" && last in it.lines() }) }
    private fun log(text: String) { Files.createDirectories(panel.paths.logs(HALL)); Files.writeString(panel.paths.logs(HALL).resolve("console.log"), text, CREATE, APPEND) }

    @Test
    fun `the console shows history and then goes on, without a missing or repeated line`() = panel.test {
        log((1..500).joinToString("") { "old $it\n" })
        server(HALL)
        user("Astrid", servers = mapOf(HALL to setOf(Scope.SERVER_CONSOLE_VIEW)))
        val astrid = signedIn("Astrid")
        services.monitor.get(HALL)
        var last = ""
        astrid.stream("/servers/$HALL/console/stream") { events, _ ->
            val seen = coroutineScope {
                launch { for (i in 1..300) { log("new $i\n"); if (i % 10 == 0) delay(5) } }
                events.linesUntil("new 300")
            }
            assertEquals(emptyList<String>(), seen.flatMap { OpenApi.errors("ConsoleLines", it.data.toString()) })
            assertEquals((1..500).map { "old $it" } + (1..300).map { "new $it" }, seen.flatMap { it.lines() })
            last = seen.first { "old 200" in it.lines() }.id!!
        }
        // The connection broke. The browser says what it had, and gets exactly the rest.
        astrid.stream("/servers/$HALL/console/stream", after = last) { events, _ ->
            assertEquals((201..500).map { "old $it" } + (1..300).map { "new $it" }, events.linesUntil("new 300").flatMap { it.lines() })
        }
        // A page that was hidden for a while opens a new stream and names the line itself.
        astrid.stream("/servers/$HALL/console/stream?after=$last") { events, _ -> assertEquals("old 201", events.receive().lines().first()) }
        // A cursor from a log that no longer exists: say so, and show what there is.
        astrid.stream("/servers/$HALL/console/stream", after = "9:1") { events, _ ->
            assertEquals("gap", events.receive().name)
            assertEquals("old 1", events.receive().lines().first())
        }
        assertEquals("400 INVALID_INPUT", astrid.send("GET", "/servers/$HALL/console/stream?source=../x").code())
    }

    @Test
    fun `says so when lines were dropped before a slow reader got them`() {
        val path = dir.resolve("x.log")
        val console = ConsoleLog(path, "server", 1_000_000, 5) { _, _ -> null }
        fun write(numbers: IntRange) { Files.writeString(path, numbers.joinToString("") { "line $it\n" }, CREATE, APPEND); console.poll(5) }
        write(1..10)
        val early = Cursor.parse(console.after(null).lines[4].cursor)
        console.note("Stop requested by Astrid", 6)
        assertEquals(listOf("line 6", "line 10", "Stop requested by Astrid"), console.after(early).lines.map { it.text }.let { listOf(it.first(), it[4], it.last()) })
        // Between two lines, so its cursor is that of the line before with a number.
        assertTrue(console.after(null).lines.last().cursor.endsWith(".1"))
        write(11..5000)
        val late = console.after(early)
        assertTrue(late.gap)
        assertEquals(ConsoleLog.MAX_LINES, late.lines.size)
        assertEquals("line 5000", late.lines.last().text)
        assertEquals(false, console.after(Cursor.parse(late.lines.last().cursor)).gap)
        write(5001..5001)
        assertEquals(listOf("line 5001"), console.after(Cursor.parse(late.lines.last().cursor)).lines.map { it.text })
    }

    @Test
    fun `keeps going through a rotation and marks it`() {
        val path = dir.resolve("x.log")
        val console = ConsoleLog(path, "server", 200, 2) { _, _ -> null }
        val seen = mutableListOf<String>()
        var cursor: Cursor? = null
        for (i in 1..60) {
            Files.writeString(path, "line $i\n", CREATE, APPEND)
            console.poll(1)
            console.after(cursor).run { assertTrue(!gap); seen += lines.map { it.text }; lines.lastOrNull()?.let { cursor = Cursor.parse(it.cursor) } }
        }
        assertEquals((1..60).map { "line $it" }, seen.filter { it.startsWith("line") })
        assertTrue(seen.count { "new one was started" in it } in 1..5)
        // The same lines again after a restart, except what has been rotated away twice.
        val again = ConsoleLog(path, "server", 200, 2) { _, _ -> null }.also { it.load(1) }.after(null).lines.map { it.text }
        assertEquals((60 - again.size + 1..60).map { "line $it" }, again)
    }

    @Test
    fun `live events start with everything and follow each change`() = panel.test {
        server(HALL, "The hall")
        user("Astrid", servers = mapOf(HALL to setOf(Scope.SERVER_START)))
        val astrid = signedIn("Astrid")
        astrid.stream("/servers/$HALL/events") { events, _ ->
            suspend fun next(name: String, until: (JsonElement) -> Boolean): JsonElement { while (true) events.receive().let { if (it.name == name && until(it.data)) return it.data } }
            assertEquals(emptyList<String>(), OpenApi.errors("ServerDetail", next("server") { true }.toString()))
            assertEquals(202, astrid.send("POST", "/servers/$HALL/actions/start").status.value)
            next("server") { it.text("state") == "RUNNING" }
            assertEquals(emptyList<String>(), OpenApi.errors("StatsUpdate", next("stats") { it.at("sample")!!.at("cpuPercent") != null }.toString()))
        }
    }

    @Test
    fun `the panel stream shows only what the user may see, also after a change`() = panel.test {
        server(HALL)
        server("zzz999zzz999")
        services.monitor.loadAll()
        val id = user("Astrid", servers = mapOf(HALL to setOf(Scope.SERVER_VIEW)))
        user("Owner", setOf(Scope.ADMIN))
        signedIn("Astrid").stream("/events") { events, _ ->
            val first = events.receive()
            assertEquals(listOf(HALL), (first.data as JsonArray).map { it.text("id") })
            assertEquals(emptyList<String>(), first.data.flatMap { OpenApi.errors("ServerSummary", it.toString()) })
            db.query { dev.catopanel.daemon.service.AccessService.addGrants(null, id, "zzz999zzz999", setOf(Scope.SERVER_VIEW), now) }
            assertEquals("access", events.receive().name)
            assertEquals(2, (events.receive().data as JsonArray).size)
        }
    }

    @Test
    fun `an open console closes within five seconds when access is taken away`() = panel.test {
        server(HALL)
        val id = user("Bjorn", servers = mapOf(HALL to setOf(Scope.SERVER_CONSOLE_VIEW)))
        user("Owner", setOf(Scope.ADMIN))
        val owner = signedIn("Owner")
        log("hello\n")
        signedIn("Bjorn").stream("/servers/$HALL/console/stream") { events, reader ->
            events.receive()
            val version = (owner.send("GET", "/servers/$HALL/members").json().at("members") as JsonArray).first { it.text("username") == "Bjorn" }.text("version")
            assertEquals("204 ", owner.send("DELETE", "/servers/$HALL/members/$id", headers = mapOf("If-Match" to version)).code())
            withTimeout(5_000) { reader.join() }
        }
    }

    @Test
    fun `a session with too many streams loses its oldest, not the page just opened`() = panel.test {
        server(HALL)
        user("Astrid", servers = mapOf(HALL to setOf(Scope.SERVER_VIEW)))
        val astrid = signedIn("Astrid")
        suspend fun nest(depth: Int, use: suspend () -> Unit) {
            if (depth == 0) use() else astrid.stream("/servers/$HALL/events") { events, _ -> events.receive(); nest(depth - 1, use) }
        }
        astrid.stream("/servers/$HALL/events") { oldest, oldestReader ->
            oldest.receive()
            nest(11) {
                assertTrue(oldestReader.isActive)
                nest(1) { withTimeout(5_000) { oldestReader.join() } }
            }
        }
    }
}

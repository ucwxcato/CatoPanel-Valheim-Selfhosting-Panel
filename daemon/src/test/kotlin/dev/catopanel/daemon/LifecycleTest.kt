package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.core.launch.LaunchFile
import dev.catopanel.testkit.FakePackages
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The rows of DEVPLAN section 13 about lifecycle and installs, with a pretend systemd. */
class LifecycleTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private fun form(port: Int = 2456, name: String = "The hall", password: String = "longships", more: String = "") =
        """{"name":"$name","world":"Midgard","password":"$password","port":$port$more}"""

    private suspend fun TestPanel.owner(): Browser { user("Owner", setOf(Scope.ADMIN)); return signedIn("Owner") }

    /** Creates a server and waits for its install to end. */
    private suspend fun TestPanel.created(owner: Browser, port: Int = 2456): String {
        val id = owner.send("POST", "/servers", form(port)).also { assertEquals(202, it.status.value) }.json().text("id")
        finished(id)
        return id
    }
    private suspend fun Browser.act(id: String, action: String) = send("POST", "/servers/$id/actions/$action").code().trim()
    private suspend fun TestPanel.running(owner: Browser): String = created(owner).also {
        assertEquals("202", owner.act(it, "start"))
        live(it) { now -> now.state == "RUNNING" && now.operation?.finishedAt != null }
    }
    private suspend fun fields(response: io.ktor.client.statement.HttpResponse) = response.json().at("fieldErrors")!!

    @Test
    fun `a new server gets the game and the newest pack, then starts with both`() = panel.test {
        val owner = owner()
        val answer = owner.send("POST", "/servers", form()).json()
        assertEquals(emptyList<String>(), OpenApi.errors("ServerSummary", answer.toString()))
        assertEquals("INSTALLING", answer.text("state"))
        val id = answer.text("id")
        val done = finished(id)
        assertEquals("SUCCEEDED" to null, done.state to done.message)
        val detail = owner.send("GET", "/servers/$id").json()
        assertEquals(emptyList<String>(), OpenApi.errors("ServerDetail", detail.toString()))
        assertEquals(listOf("STOPPED", "5.4.2360", "27032955", "BEPINEX"), listOf("state", "packVersion", "gameBuild", "runner").map { detail.text(it) })

        val started = owner.send("POST", "/servers/$id/actions/start")
        assertEquals(emptyList<String>(), OpenApi.errors("Operation", started.json().toString()))
        val live = live(id) { it.state == "RUNNING" }
        assertEquals("1.0.32", live.gameVersion)
        val launch = LaunchFile.decode(paths.launchFile(id).readBytes())!!
        assertEquals("1", launch.env["DOORSTOP_ENABLED"])
        assertTrue(launch.argv.containsAll(listOf("The hall", "Midgard", "longships", "2456")))
        assertFalse("longships" in auditText() || "longships" in consoleText(id) || "longships" in detail.toString())
        assertTrue("panel: Start requested by Owner" in consoleText(id))
    }

    @Test
    fun `refuses a form with mistakes and names each field`() = panel.test {
        val owner = owner()
        val port = listOf("port")
        created(owner)
        val mistakes = mapOf(
            form(2455) to port, form(2457) to port, form(80) to port,
            form(3000, password = "abc") to listOf("password"), form(3000, name = "longships ahoy") to listOf("password"),
            form(80, name = "") to listOf("port", "name"),
        )
        for ((body, expected) in mistakes) {
            val response = owner.send("POST", "/servers", body)
            assertEquals(expected.toSet(), (fields(response) as kotlinx.serialization.json.JsonObject).keys, body)
        }
        assertEquals("400 BAD_REQUEST", owner.send("POST", "/servers", form(3000, more = ""","runner":"SOMETHING"""")).code())
        freeDisk = 1_000_000_000
        assertEquals("409 DISK_FULL", owner.send("POST", "/servers", form(3000)).code())
        assertEquals(1, (owner.send("GET", "/servers").json() as JsonArray).size)
        assertEquals("2458", owner.send("GET", "/servers/defaults").json().text("port"))
    }

    @Test
    fun `a request sent twice creates one server`() = panel.test {
        val owner = owner()
        val key = mapOf("Idempotency-Key" to "abc")
        val ids = (1..2).map { owner.send("POST", "/servers", form(), key).json().text("id") }
        assertEquals(1, ids.toSet().size)
        finished(ids[0])
        val starts = (1..2).map { owner.send("POST", "/servers/${ids[0]}/actions/start", headers = key).json().text("id") }
        assertEquals(1, starts.toSet().size)
    }

    @Test
    fun `whoever creates a server can use it, and nobody else can`() = panel.test {
        user("Maker", setOf(Scope.SERVERS_CREATE))
        user("Other", setOf(Scope.SERVERS_CREATE))
        val maker = signedIn("Maker")
        val id = maker.send("POST", "/servers", form()).json().text("id")
        finished(id)
        assertEquals("202", maker.act(id, "start"))
        assertEquals("404 NOT_FOUND", signedIn("Other").act(id, "stop"))
    }

    @Test
    fun `without the pack the game is kept, and the owner chooses to retry or to play without mods`() = panel.test {
        val owner = owner()
        packages.problem = "Thunderstore could not be reached."
        val id = created(owner)
        val live = live(id) { true }
        assertEquals("NEEDS_ATTENTION", live.operation!!.state)
        assertTrue(live.operation.message!!.let { "could not be reached" in it && "The game is installed" in it })
        assertEquals(listOf("STOPPED" to listOf("PACK_MISSING")), listOf(live.state to live.notices))
        assertEquals("409 PACK_MISSING", owner.act(id, "start"))

        packages.problem = null
        packages.files = FakePackages.pack("export SOMETHING_NEW=1\n")
        owner.send("POST", "/servers/$id/install", """{"mode":"pack"}""")
        assertTrue("does not know yet" in finished(id).message!!)
        assertEquals("409 PACK_MISSING", owner.act(id, "start"))

        packages.files = FakePackages.pack()
        assertEquals(202, owner.send("POST", "/servers/$id/install", """{"mode":"pack"}""").status.value)
        assertEquals("SUCCEEDED", finished(id).state)
        assertEquals("202", owner.act(id, "start"))
        assertEquals(1, systemd.calls.count { "steamcmd" in it && it.startsWith("start") }, "the game was not downloaded again")
    }

    @Test
    fun `can go on without mods, but only when the owner says so`() = panel.test {
        val owner = owner()
        packages.problem = "Thunderstore could not be reached."
        val id = created(owner)
        assertEquals("204 ", owner.send("POST", "/servers/$id/install/vanilla").code())
        assertEquals("VANILLA" to emptyList<String>(), live(id) { true }.let { it.runner to it.notices })
        assertEquals("202", owner.act(id, "start"))
        live(id) { it.state == "RUNNING" }
        assertFalse(LaunchFile.decode(paths.launchFile(id).readBytes())!!.env.keys.any { "DOORSTOP" in it || it == "LD_PRELOAD" })
        assertEquals("409 SERVER_RUNNING", owner.send("POST", "/servers/$id/install", """{"mode":"update"}""").code())
    }

    @Test
    fun `a full disk is explained, blocks the start and can be repaired`() = panel.test {
        val owner = owner()
        systemd.steamFailures += 8 to "Error! App '896660' state is 0x202 after update job."
        val id = created(owner)
        val live = live(id) { true }
        assertEquals("INSTALL_FAILED" to "FAILED", live.state to live.operation!!.state)
        assertTrue(live.operation.message!!.let { "0x202" in it && "disk is full" in it })
        assertEquals(1, systemd.calls.count { it.startsWith("start") }, "trying again would not help")
        assertEquals("409 NOT_INSTALLED", owner.act(id, "start"))
        assertEquals(202, owner.send("POST", "/servers/$id/install", """{"mode":"repair"}""").status.value)
        assertEquals("SUCCEEDED", finished(id).state)
        assertEquals("STOPPED", live(id) { true }.state)
    }

    @Test
    fun `a passing failure is tried once more, and an exit code of 0 is not believed`() = panel.test {
        val owner = owner()
        systemd.steamFailures += 0 to "Timed out waiting for update to start"
        val id = created(owner)
        assertEquals("SUCCEEDED", finished(id).state)
        assertTrue("Trying once more" in consoleText(id))
        repeat(2) { systemd.steamFailures += 5 to "ERROR! Something" }
        owner.send("POST", "/servers/$id/install", """{"mode":"update"}""")
        assertEquals("SteamCMD stopped with exit code 5.", finished(id).message)
    }

    @Test
    fun `an update that finds the files in use leaves the server as it was`() = panel.test {
        val owner = owner()
        val id = created(owner)
        systemd.steamFailures += 75 to ""
        owner.send("POST", "/servers/$id/install", """{"mode":"update"}""")
        assertEquals("FAILED", finished(id).state)
        assertEquals("STOPPED", live(id) { true }.state)
        assertEquals("202", owner.act(id, "start"))
    }

    @Test
    fun `of two people who act at once, one is refused`() = panel.test {
        val owner = owner()
        systemd.installTakesMs = 300
        val id = owner.send("POST", "/servers", form()).json().text("id")
        assertEquals("409 OPERATION_IN_PROGRESS", owner.act(id, "start"))
        assertEquals("409 OPERATION_IN_PROGRESS", owner.send("POST", "/servers/$id/install", """{"mode":"update"}""").code())
        finished(id)
        val answers = coroutineScope { (1..6).map { async { owner.act(id, "start") } }.awaitAll() }
        assertEquals(1, answers.count { it == "202" }, answers.toString())
        assertEquals(5, answers.count { it.startsWith("409") }, answers.toString())
    }

    @Test
    fun `stops with a saved world, and says no to a second stop`() = panel.test {
        val owner = owner()
        val id = running(owner)
        assertEquals("409 ALREADY_RUNNING", owner.act(id, "start"))
        assertEquals("202", owner.act(id, "stop"))
        val live = live(id) { it.state == "STOPPED" && it.operation?.finishedAt != null }
        assertEquals(emptyList<String>(), live.notices)
        assertTrue(live.lastSaveAt != null)
        assertEquals("409 NOT_RUNNING", owner.act(id, "stop"))
        assertEquals("409 NOT_RUNNING", owner.act(id, "kill"))
    }

    @Test
    fun `shows each step of a stop at once, not at the next look at all servers`() {
        TestPanel(dir.resolve("slow").also(Files::createDirectories), pace = dev.catopanel.daemon.servers.Pace(units = 60_000, logs = 10, settle = 10, afterStart = 10)).use { slow ->
            slow.test {
                val owner = owner()
                val id = running(owner)
                systemd.stopTakesMs = 500
                assertEquals("202", owner.act(id, "stop"))
                live(id) { it.state == "STOPPING" }
                live(id) { it.state == "STOPPED" }
            }
        }
    }

    @Test
    fun `a server that ignores the stop can be killed while it is stopping`() = panel.test {
        val owner = owner()
        val id = running(owner)
        systemd.ignoresInterrupt = true
        owner.act(id, "stop")
        live(id) { it.state == "STOPPING" }
        assertEquals("409 OPERATION_IN_PROGRESS", owner.act(id, "start"))
        assertEquals("202", owner.act(id, "kill"))
        val live = live(id) { it.state == "STOPPED" && it.operation?.finishedAt != null }
        assertEquals(listOf("UNSAFE_STOP"), live.notices)
        assertTrue(audit().any { it.startsWith("server.kill OK Owner") })
    }

    @Test
    fun `a kill asks for the stop first, so that systemd does not start it again`() = panel.test {
        val owner = owner()
        val id = running(owner)
        systemd.calls.clear()
        assertEquals("202", owner.act(id, "kill"))
        assertTrue("last save" in finished(id).message!!)
        assertEquals(listOf("stop", "kill"), systemd.calls.map { it.substringBefore(' ') })
        assertEquals("STOPPED", live(id) { true }.state)
    }

    @Test
    fun `restarts, unless someone kills it on the way`() = panel.test {
        val owner = owner()
        val id = running(owner)
        val before = systemd.calls.size
        assertEquals("202", owner.act(id, "restart"))
        live(id) { it.state == "RUNNING" && it.operation?.finishedAt != null }
        assertEquals(listOf("stop", "reset-failed", "start"), systemd.calls.drop(before).map { it.substringBefore(' ') })
        systemd.ignoresInterrupt = true
        owner.act(id, "restart")
        live(id) { it.state == "STOPPING" && it.operation?.phase == "STOPPING" }
        assertEquals("202", owner.act(id, "kill"))
        assertEquals("The restart was cancelled.", finished(id).message)
        assertEquals("STOPPED", live(id) { true }.state)
    }

    @Test
    fun `shows a crash, comes back by itself, and stays down when stopped in between`() = panel.test {
        val owner = owner()
        val id = running(owner)
        systemd.crash(id)
        live(id) { it.state == "BACKOFF" }
        assertEquals(1, live(id) { it.state == "RUNNING" }.restarts)
        systemd.crash(id, restartAfterMs = 60_000)
        live(id) { it.state == "BACKOFF" }
        assertEquals("202", owner.act(id, "stop"))
        assertEquals(emptyList<String>(), live(id) { it.state == "STOPPED" && it.operation?.finishedAt != null }.notices)
    }

    @Test
    fun `says why a start did not work`() = panel.test {
        val owner = owner()
        val id = created(owner)
        busyPort = 2457
        assertEquals("409 PORT_BUSY", owner.act(id, "start"))
        busyPort = 0
        systemd.unreachable = true
        assertEquals("503 SYSTEMD_UNAVAILABLE", owner.act(id, "start"))
        assertEquals("UNKNOWN", live(id) { it.state == "UNKNOWN" }.state)
        systemd.unreachable = false
        systemd.exitsAtOnceWith = 65
        assertEquals("202", owner.act(id, "start"))
        assertTrue("launch file is damaged" in finished(id).message!!)
        assertEquals(listOf("LAUNCH_FILE_DAMAGED"), live(id) { it.state == "CRASHED" }.notices)
        // The next start writes the file again.
        systemd.exitsAtOnceWith = null
        paths.launchFile(id).writeText("damaged")
        assertEquals("202", owner.act(id, "start"))
        live(id) { it.state == "RUNNING" }
        assertTrue(LaunchFile.decode(paths.launchFile(id).readBytes()) != null)
    }

    @Test
    fun `warns after a game update that mods may not fit`() = panel.test {
        val owner = owner()
        val id = running(owner)
        owner.act(id, "stop")
        live(id) { it.state == "STOPPED" && it.operation?.finishedAt != null }
        val manifest = paths.servers.resolve("$id/game/steamapps/appmanifest_896660.acf")
        manifest.writeText(manifest.readText().replace("27032955", "28000000"))
        services.monitor.reload(services.monitor.get(id))
        assertEquals(listOf("GAME_UPDATED"), live(id) { true }.notices)
    }

    @Test
    fun `deletes only a stopped server, only with its name, and keeps the files unless told otherwise`() = panel.test {
        val owner = owner()
        val id = running(owner)
        suspend fun delete(server: String, body: String) = owner.send("DELETE", "/servers/$server", body).code().trim()
        assertEquals("409 SERVER_RUNNING", delete(id, """{"confirmName":"The hall"}"""))
        owner.act(id, "stop")
        live(id) { it.state == "STOPPED" && it.operation?.finishedAt != null }
        assertEquals("400 INVALID_INPUT", delete(id, """{"confirmName":"the hall"}"""))
        assertEquals("204", delete(id, """{"confirmName":"The hall"}"""))
        assertEquals("404 NOT_FOUND", owner.send("GET", "/servers/$id").code())
        assertTrue(paths.servers.resolve("$id/game").exists())
        assertFalse(paths.launchFile(id).exists(), "it holds the password")

        val second = created(owner)
        assertEquals("204", delete(second, """{"confirmName":"The hall","deleteFiles":true}"""))
        assertFalse(paths.servers.resolve(second).exists() || paths.logs(second).exists())
        assertEquals(listOf(id), Files.list(paths.servers).use { all -> all.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `goes on with an install after the panel was restarted in the middle`() {
        lateinit var id: String
        panel.test {
            systemd.installTakesMs = 400
            id = owner().send("POST", "/servers", form()).json().text("id")
            live(id) { it.operation?.run { phase == "GAME" && percent == 42.0 && step == "downloading" } == true }
        }
        panel.stopPanel()
        panel.test {
            assertEquals("SUCCEEDED", finished(id).state)
            assertEquals(1, systemd.calls.count { it.startsWith("start") }, "SteamCMD was not started twice")
            assertEquals("5.4.2360", live(id) { true }.packVersion)
        }
    }

    @Test
    fun `finds out that an install ended while the panel was away`() {
        lateinit var id: String
        panel.test {
            systemd.installTakesMs = 200
            id = owner().send("POST", "/servers", form()).json().text("id")
            live(id) { it.operation?.phase == "GAME" }
        }
        panel.stopPanel()
        Thread.sleep(400)
        panel.test { assertEquals("SUCCEEDED", finished(id).state) }
    }

    @Test
    fun `a restart of the panel leaves the server alone and knows it again`() {
        lateinit var id: String
        var pid = 0L
        panel.test {
            id = running(owner())
            pid = services.monitor.get(id).status!!.mainPid
            systemd.say(id, "Got handshake from client 76561190000000002", "Server: New peer connected,sending global keys", "Got character ZDOID from Astrid : 1000000001:1")
            live(id) { it.players.count == 1 }
        }
        panel.stopPanel()
        panel.test {
            val live = live(id) { it.state == "RUNNING" }
            assertEquals(pid, services.monitor.get(id).status!!.mainPid)
            assertEquals(listOf("Astrid"), live.players.players!!.map { it.name })
            assertEquals(1, systemd.calls.count { it.startsWith("start catopanel-server") })
        }
    }

    @Test
    fun `after a reboot only the servers that were running come back, one after another`() {
        val ids = mutableListOf<String>()
        panel.test {
            val owner = owner()
            for (port in listOf(2456, 2466, 2476)) ids += created(owner, port)
            for (id in ids.take(2)) { owner.act(id, "start"); live(id) { it.state == "RUNNING" && it.operation?.finishedAt != null } }
        }
        panel.stopPanel()
        // Only the panel restarted: a server that ended by itself stays down.
        val unit = dev.catopanel.host.supervisor.ServerUnit(dev.catopanel.host.supervisor.UnitKind.SERVER, ids[0])
        panel.systemd.set(unit, dev.catopanel.core.lifecycle.UnitStatus.STOPPED)
        panel.test {
            Thread.sleep(300)
            assertEquals(listOf("STOPPED_UNEXPECTEDLY"), live(ids[0]) { it.state == "STOPPED" }.notices)
        }
        panel.stopPanel()
        for (id in ids) panel.systemd.set(unit.copy(id = id), dev.catopanel.core.lifecycle.UnitStatus.STOPPED)
        panel.bootId = "boot-2"
        panel.systemd.calls.clear()
        panel.test {
            for (id in ids.take(2)) live(id) { it.state == "RUNNING" }
            Thread.sleep(300)
            assertEquals(ids.take(2).toSet(), systemd.calls.filter { it.startsWith("start") }.map { it.substringAfter('@').substringBefore('.') }.toSet())
            assertEquals("STOPPED", live(ids[2]) { true }.state)
        }
    }

    @Test
    fun `samples usage and leaves gaps where there is nothing to measure`() = panel.test {
        val owner = owner()
        val id = running(owner)
        live(id) { true }
        Thread.sleep(200)
        val stats = owner.send("GET", "/servers/$id/stats").json()
        assertEquals(emptyList<String>(), OpenApi.errors("Stats", stats.toString()))
        val samples = stats.at("samples") as JsonArray
        assertTrue(samples.any { it.at("cpuPercent") == null } && samples.any { it.at("cpuPercent") != null })
        assertTrue(samples.last().at("memoryBytes")!!.jsonPrimitive.content.toLong() > 0)
    }
}

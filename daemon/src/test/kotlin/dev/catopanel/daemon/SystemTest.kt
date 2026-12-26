package dev.catopanel.daemon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.fail
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The rows of DEVPLAN section 13 marked L: the real daemon as its own user, real systemd and polkit, a pretend game. */
@Tag("systemd")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SystemTest {
    private val repo = Path.of(System.getProperty("catopanel.repo"))
    private val base = "http://127.0.0.1:8420"
    private val http = HttpClient.newHttpClient()
    private var cookie = ""
    private var csrf = ""
    private var port = 2456

    private fun sh(vararg command: String, timeout: Long = 60): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        check(process.waitFor(timeout, TimeUnit.SECONDS) && process.exitValue() == 0) { "${command.joinToString(" ")}: $output" }
        return output
    }
    private fun bash(script: String) = sh("bash", "-c", script)
    private fun show(id: String, property: String, unit: String = "server") = sh("systemctl", "show", "--value", "-p", property, "catopanel-$unit@$id")

    @BeforeAll
    fun install() {
        sh("bash", "$repo/testkit/linux/install.sh", repo.toString(), System.getProperty("java.home"), timeout = 180)
        val tools = Path.of("/usr/lib/catopanel/test").createDirectories()
        for (file in listOf("testkit/linux/fake-steamcmd.sh", "testkit/src/main/resources/fake-valheim.sh")) {
            sh("install", "-m", "755", repo.resolve(file).toString(), tools.toString())
        }
        // The real SteamCMD, if there is one, stays where it is and is only covered up for the unit.
        Path.of("/run/systemd/system/catopanel-steamcmd@.service.d").createDirectories().resolve("test.conf").writeText(
            "[Service]\nExecStartPre=\nBindReadOnlyPaths=/usr/lib/catopanel/test/fake-steamcmd.sh:/var/lib/cato-steam/steamcmd/steamcmd.sh\n",
        )
        bash("mkdir -p /var/lib/cato-steam/steamcmd; [[ -e /var/lib/cato-steam/steamcmd/steamcmd.sh ]] || touch /var/lib/cato-steam/steamcmd/steamcmd.sh; chown -R valheim:valheim /var/lib/cato-steam")
        // Same rules with shorter waits. M0 has measured the real ones.
        Path.of("/run/systemd/system/catopanel-server@.service.d").createDirectories().resolve("test.conf").writeText(
            "[Unit]\nStartLimitBurst=3\n[Service]\nTimeoutStopSec=5\nRestartSec=2\nRestartSteps=0\nRestartMaxDelaySec=infinity\n",
        )
        sh("systemctl", "daemon-reload")
        startPanel()
    }

    @AfterAll
    fun clean() { bash("systemctl stop catopanel 'catopanel-server@*' 'catopanel-steamcmd@*'; systemctl reset-failed 'catopanel*' || true") }

    private fun startPanel() {
        sh("systemctl", "start", "catopanel")
        wait("the panel") { runCatching { call("GET", "/readyz", api = "").statusCode() == 200 }.getOrDefault(false) }
        val answer = call("POST", "/auth/login", """{"username":"Owner","password":"$PASSWORD"}""")
        cookie = answer.headers().firstValue("set-cookie").get().substringBefore(';')
        csrf = json(answer).at("me")!!.text("csrfToken")
    }

    private fun call(method: String, path: String, body: String? = null, api: String = "/api/v1", ifMatch: String? = null): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI("$base$api$path")).header("Origin", "http://localhost:8420").header("Cookie", cookie.ifEmpty { "x=y" }).header("X-CSRF-Token", csrf.ifEmpty { "x" })
            .header("Content-Type", "application/json").apply { if (ifMatch != null) header("If-Match", ifMatch) }.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()).build(),
        HttpResponse.BodyHandlers.ofString(),
    )
    private fun json(answer: HttpResponse<String>): JsonElement = Json.parseToJsonElement(answer.body())
    private fun code(answer: HttpResponse<String>) = if (answer.statusCode() < 300) "${answer.statusCode()}" else "${answer.statusCode()} ${json(answer).text("code")}"

    private fun wait(what: String, seconds: Int = 30, done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
        while (!done()) {
            if (System.nanoTime() > until) fail("Waited $seconds s for $what.\n${bash("journalctl -u catopanel -n 30 --no-pager -o cat; systemctl status 'catopanel-*' --no-pager -n 0 || true")}")
            // The panel takes 300 requests a minute from one person.
            Thread.sleep(if (seconds > 60) 1_000 else 300)
        }
    }
    private fun detail(id: String) = json(call("GET", "/servers/$id"))
    private fun state(id: String) = detail(id).text("state")
    private fun waitFor(id: String, state: String, seconds: Int = 30) = wait("$id to be $state, not ${state(id)}", seconds) { state(id) == state }
    private fun notices(id: String) = (detail(id).at("notices") as JsonArray).map { it.toString().trim('"') }
    private fun act(id: String, action: String) = code(call("POST", "/servers/$id/actions/$action"))
    private fun waitForEnd(id: String) = wait("the operation on $id") { detail(id).at("operation")?.at("finishedAt") != null }

    private fun create(options: String = "", slow: Int = 0): String {
        val answer = call("POST", "/servers", """{"name":"Hall $port","world":"Midgard","password":"longships","port":$port,"runner":"VANILLA"}""")
        assertEquals(202, answer.statusCode(), answer.body())
        port += 2
        val id = json(answer).text("id")
        if (slow > 0) return id
        waitForEnd(id)
        assertEquals("STOPPED", state(id), detail(id).toString())
        if (options.isNotEmpty()) configure(id, options)
        return id
    }
    private fun configure(id: String, options: String) = Path.of("/srv/catopanel/servers/$id/game/fake-valheim.conf").writeText("$options\n").let { bash("chmod 644 /srv/catopanel/servers/$id/game/fake-valheim.conf") }
    private fun running(options: String = "") = create(options).also { assertEquals("202", act(it, "start")); waitFor(it, "RUNNING"); waitForEnd(it) }

    @Test
    fun `OpenSSH can move files and do nothing else`() {
        val id = running()
        val folder = Files.createTempDirectory("sftp-test")
        val password = json(call("POST", "/servers/$id/sftp/password")).text("password")
        fun ask(answer: String) = folder.resolve("ask").writeText("#!/bin/sh\necho '$answer'\n").let { bash("chmod 700 $folder/ask") }
        val options = "-o BatchMode=no -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile=$folder/known -o NumberOfPasswordPrompts=1 -o ConnectTimeout=10"
        val env = "cd $folder; export SSH_ASKPASS=$folder/ask SSH_ASKPASS_REQUIRE=force;"
        val to = "Owner.$id@127.0.0.1"
        fun sftp(vararg lines: String) = bash("$env printf '%s\n' ${lines.joinToString(" ") { "'$it'" }} | sftp $options -P 5658 -b - $to 2>&1")
        ask(password)

        bash("head -c 30000000 /dev/urandom > $folder/big.txt; head -c 9000000 $folder/big.txt > $folder/part.txt")
        val config = "/game/BepInEx/config"
        bash("runuser -u catopanel -- mkdir -p -m 2770 /srv/catopanel/servers/$id$config")
        val listed = sftp("ls /", "cd $config", "put big.txt", "put part.txt rest.txt", "reput big.txt rest.txt", "get big.txt back.txt", "mkdir sub", "rename rest.txt sub/rest.txt", "ls -l sub")
        assertTrue("/mods-disabled" in listed && "30000000" in listed, listed)
        bash("cmp $folder/big.txt $folder/back.txt; cmp $folder/big.txt /srv/catopanel/servers/$id$config/sub/rest.txt")
        assertEquals("catopanel valheim", bash("stat -c '%U %G' /srv/catopanel/servers/$id$config/big.txt"))
        bash("runuser -u valheim -- cat /srv/catopanel/servers/$id$config/big.txt >/dev/null")
        assertTrue(runCatching { sftp("rmdir $config/sub") }.isFailure)
        sftp("rm $config/sub/rest.txt", "rmdir $config/sub", "rm $config/big.txt")
        assertTrue(runCatching { sftp("put part.txt /save/worlds_local/x.db") }.isFailure, "the server runs")

        // A link that a mod has planted.
        bash("ln -s /etc /srv/catopanel/servers/$id$config/out")
        assertFalse("passwd" in sftp("ls $config/out/"))
        for (line in listOf("get $config/out/passwd stolen", "put part.txt $config/out/x", "ln -s /etc $config/in", "ln $config/a $config/b")) assertTrue(runCatching { sftp(line) }.isFailure, line)
        assertFalse(folder.resolve("stolen").exists())
        sftp("rm $config/out")

        for (command in listOf("ssh $options -p 5658 $to id", "ssh $options -p 5658 $to </dev/null", "scp -O $options -P 5658 part.txt $to:$config/", "ssh $options -p 5658 -W 127.0.0.1:8420 $to </dev/null", "ssh $options -o ExitOnForwardFailure=yes -p 5658 -N -R 19999:127.0.0.1:22 $to")) {
            val result = runCatching { sh("timeout", "15", "bash", "-c", "$env $command 2>&1") }
            assertTrue(result.isFailure, "$command: ${result.getOrNull()}")
        }
        ask(PASSWORD)
        assertTrue(runCatching { sftp("ls") }.isFailure, "the account password")
        assertEquals("catopanel 600", bash("stat -c '%U %a' /var/lib/catopanel/sftp_host_key"))
        val shown = json(call("GET", "/servers/$id/sftp")).text("fingerprint")
        assertTrue(shown in bash("ssh-keygen -lf $folder/known"), shown)
        assertFalse(password in bash("journalctl -u catopanel --no-pager -o cat"))
        assertEquals("", bash("ls /srv/catopanel/staging"))
        folder.toFile().deleteRecursively()
        act(id, "stop")
    }

    @Test
    fun `folders and files have the owners the two users need`() {
        val id = running()
        assertEquals("catopanel valheim 2770", bash("stat -c '%U %G %a' /srv/catopanel/servers/$id"))
        assertEquals("catopanel valheim 2770", bash("stat -c '%U %G %a' /srv/catopanel/servers/$id/game"))
        assertEquals("catopanel valheim 640", bash("stat -c '%U %G %a' /srv/catopanel/launch/$id.launch"))
        assertEquals("catopanel", bash("stat -c '%U' /var/log/catopanel/servers/$id/console.log"), "or it could not be rotated")
        assertEquals("valheim", bash("ps -o user= -p ${show(id, "MainPID")}"))
        assertTrue(runCatching { bash("runuser -u valheim -- ls /srv/catopanel/staging") }.isFailure)
    }

    @Test
    fun `killing the panel leaves the server alone, and the console goes on without a gap`() {
        val id = running("FAKE_FLOOD_LINES=1500")
        val pid = show(id, "MainPID")
        val lines = CopyOnWriteArrayList<Pair<String, String>>()
        fun follow(after: String?): Thread = thread(isDaemon = true) {
            val _ = runCatching { // Ends with an error when the panel is killed.
                val request = HttpRequest.newBuilder(URI("$base/api/v1/servers/$id/console/stream")).header("Cookie", cookie).apply { if (after != null) header("Last-Event-ID", after) }.build()
                http.send(request, HttpResponse.BodyHandlers.ofLines()).body().forEach { line ->
                    if (line.startsWith("data: ")) (Json.parseToJsonElement(line.drop(6)).at("lines") as? JsonArray)?.forEach { if (it.text("source") == "server") lines += it.text("cursor") to it.text("text") }
                    if (line.startsWith("event: gap")) lines += "" to "GAP"
                }
            }
        }
        follow(null)
        wait("the first lines") { lines.any { it.second.endsWith("Opened Steam server") } }
        sh("systemctl", "kill", "--signal=SIGKILL", "catopanel")
        wait("the panel to be gone") { sh("systemctl", "show", "--value", "-p", "ActiveState", "catopanel") != "active" }
        // The game goes on talking while nobody listens.
        bash("for i in \$(seq 1 50); do echo \"while away \$i\" >> /var/log/catopanel/servers/$id/console.log; done")
        startPanel()
        assertEquals(pid, show(id, "MainPID"))
        waitFor(id, "RUNNING")
        follow(lines.last().first)
        wait("the lines from in between") { lines.any { it.second == "while away 50" } }
        val texts = lines.map { it.second }
        assertEquals((1..1500).map { "flood $it" }, texts.filter { it.startsWith("flood") })
        assertEquals((1..50).map { "while away $it" }, texts.filter { it.startsWith("while") })
        assertEquals(lines.size, lines.toSet().size)
        assertFalse("GAP" in texts)
    }

    @Test
    fun `the process runs with exactly what was applied, and only after a restart from the panel`() {
        fun argv(id: String) = Path.of("/proc/${show(id, "MainPID")}/cmdline").readText().removeSuffix("\u0000").split('\u0000')
            .dropWhile { it != "./valheim_server.x86_64" } // The pretend game is a script, so its shell comes first.
        fun compiled(id: String) = Path.of("/srv/catopanel/launch/$id.launch").readText().split('\u0000').filter { it.startsWith("A:") }.map { it.drop(2) }
        val id = running()
        val before = argv(id)
        assertEquals(compiled(id), before)
        bash("runuser -u valheim -- bash -c 'umask 007; mkdir -p /srv/catopanel/servers/$id/save/worlds_local; touch /srv/catopanel/servers/$id/save/worlds_local/Oldgard.fwl'")

        val view = json(call("GET", "/servers/$id/settings"))
        assertTrue("Oldgard" in view.at("worlds").toString(), "the panel can see worlds the game made")
        val name = "Björn's \$(touch /tmp/pwned) `id` & co; * %n"
        val secret = "p\$HOME 'x' \\ wört"
        val body = JsonObject((view.at("draft") as JsonObject) + mapOf(
            "name" to JsonPrimitive(name), "world" to JsonPrimitive("Old Gard 2"), "password" to JsonPrimitive(secret), "crossplay" to JsonPrimitive(true),
            "worldRules" to Json.parseToJsonElement("""{"preset":"hard","modifiers":{"raids":"none"},"keys":["nomap"]}"""),
        ))
        val saved = call("PUT", "/servers/$id/settings/draft", body.toString(), ifMatch = view.text("revision"))
        assertEquals(200, saved.statusCode(), saved.body())
        val revision = json(saved).text("revision")
        val preview = call("POST", "/servers/$id/settings/preview", """{"revision":$revision}""")
        val confirm = Json.encodeToString(detail(id).text("name"))
        val applied = call("POST", "/servers/$id/settings/apply", """{"revision":$revision,"previewHash":"${json(preview).text("previewHash")}","confirmName":$confirm}""")
        assertEquals(200, applied.statusCode(), applied.body())
        wait("the badge") { detail(id).text("restartRequired") == "true" }

        // A crash is not a decision to use the new settings.
        val pid = show(id, "MainPID")
        bash("kill -9 $pid")
        wait("the new process") { show(id, "MainPID") !in listOf("0", pid) && state(id) == "RUNNING" }
        assertEquals(before, argv(id))
        assertEquals("true", detail(id).text("restartRequired"))

        assertEquals("202", act(id, "restart"))
        waitForEnd(id)
        waitFor(id, "RUNNING")
        val after = argv(id)
        assertEquals(compiled(id), after)
        assertEquals(name, after[after.indexOf("-name") + 1])
        assertEquals(secret, after[after.indexOf("-password") + 1])
        assertEquals("Old Gard 2", after[after.indexOf("-world") + 1])
        assertEquals(listOf("-resetmodifiers", "-preset", "hard", "-modifier", "raids", "none", "-setkey", "nomap"), after.drop(after.indexOf("-resetmodifiers")).take(8))
        assertFalse(Path.of("/tmp/pwned").exists())
        wait("the badge to go") { detail(id).text("restartRequired") == "false" }
        val said = listOf(saved, preview, applied, call("GET", "/servers/$id/settings"), call("GET", "/servers/$id")).joinToString { it.body() } + bash("journalctl -u catopanel --no-pager -o cat")
        for (hidden in listOf(secret, "wört", "longships")) assertFalse(hidden in said, hidden)
    }

    @Test
    fun `the game can use what the panel writes, and links it plants lead nowhere`() {
        val id = running()
        val save = "/srv/catopanel/servers/$id/save"
        fun asGame(script: String) = bash("runuser -u valheim -- bash -c 'umask 007; $script'")
        asGame("echo V_first > $save/bannedlist.txt")
        val hash = (json(call("GET", "/servers/$id/lists")).at("lists") as JsonArray).first { it.text("kind") == "banned" }.text("hash")
        assertEquals("200", code(call("PUT", "/servers/$id/lists/banned", """{"add":"V_second"}""", ifMatch = hash)))
        assertEquals("V_first\nV_second", asGame("cat $save/bannedlist.txt"))
        asGame("echo V_third >> $save/bannedlist.txt")
        assertEquals("409 CHANGED_ON_DISK", code(call("PUT", "/servers/$id/lists/banned", """{"add":"V_x"}""", ifMatch = hash)))
        val folder = "game/BepInEx/config/made"
        asGame("mkdir -p /srv/catopanel/servers/$id/game/BepInEx/config") // As the pack would.
        assertEquals("204", code(call("POST", "/servers/$id/files/mkdir", """{"path":"$folder"}""")))
        assertEquals("200", code(call("PUT", "/servers/$id/files/content?path=$folder/a.cfg", """{"text":"a = 1"}""", ifMatch = "none")))
        asGame("echo b = 2 >> /srv/catopanel/servers/$id/$folder/a.cfg; echo x > /srv/catopanel/servers/$id/$folder/new; ln -s /etc /srv/catopanel/servers/$id/$folder/etc; ln -s /etc/catopanel/secret.key /srv/catopanel/servers/$id/$folder/key.txt")
        assertEquals("409 FILE_REFUSED", code(call("GET", "/servers/$id/files?path=$folder/etc")))
        assertEquals("409 FILE_REFUSED", code(call("GET", "/servers/$id/files/content?path=$folder/key.txt")))
        assertEquals("409 FILE_REFUSED", code(call("PUT", "/servers/$id/files/content?path=$folder/etc/x.txt", """{"text":"x"}""", ifMatch = "none")))
        assertFalse("root:" in call("GET", "/servers/$id/files/download?path=$folder").body())
        assertEquals("204", code(call("POST", "/servers/$id/files/delete", """{"path":"$folder"}""")))
        assertTrue(Path.of("/etc/passwd").exists() && Path.of("/etc/catopanel/secret.key").exists())
    }

    @Test
    fun `a clean stop saves, and also ends processes the game left behind`() {
        val id = running("FAKE_SPAWN_CHILD=1")
        val group = "/sys/fs/cgroup" + show(id, "ControlGroup")
        assertTrue(Path.of("$group/cgroup.procs").readText().lines().count { it.isNotBlank() } >= 2)
        assertEquals("202", act(id, "stop"))
        waitFor(id, "STOPPED")
        waitForEnd(id)
        assertEquals(emptyList<String>(), notices(id))
        assertTrue("World save (5/5) done" in Path.of("/var/log/catopanel/servers/$id/console.log").readText())
        assertFalse(Path.of(group).exists())
        assertEquals("202", act(id, "start"))
        waitFor(id, "RUNNING")
    }

    @Test
    fun `a server that ignores the stop is killed in the end, and the panel says so`() {
        val id = running("FAKE_IGNORE_SIGINT=1")
        act(id, "stop")
        waitFor(id, "STOPPING")
        waitFor(id, "STOPPED")
        waitForEnd(id)
        assertEquals(listOf("UNSAFE_STOP"), notices(id))
        assertTrue("was killed" in detail(id).at("operation")!!.text("message"))
    }

    @Test
    fun `a kill ends it at once and it stays down`() {
        val id = running("FAKE_IGNORE_SIGINT=1")
        val started = System.nanoTime()
        assertEquals("202", act(id, "kill"))
        waitForEnd(id)
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(4))
        Thread.sleep(3000)
        assertEquals("STOPPED", state(id))
        assertEquals("0", show(id, "MainPID"))
    }

    @Test
    fun `a crash loop ends, and a start by hand gives it a new chance`() {
        val id = running("FAKE_CRASH_AFTER=1")
        waitFor(id, "BACKOFF")
        waitFor(id, "CRASHED", 60)
        configure(id, "FAKE_CRASH_AFTER=")
        assertEquals("202", act(id, "start"))
        waitFor(id, "RUNNING")
    }

    @Test
    fun `a stop while it waits to start again keeps it down`() {
        val id = running("FAKE_CRASH_AFTER=1")
        waitFor(id, "BACKOFF")
        assertEquals("202", act(id, "stop"))
        waitForEnd(id)
        Thread.sleep(3000)
        assertEquals("STOPPED", state(id))
    }

    @Test
    fun `no start during an install, and no update while it runs`() {
        val id = running()
        assertEquals("409 SERVER_RUNNING", code(call("POST", "/servers/$id/install", """{"mode":"update"}""")))
        // The lock also holds against someone who goes around the panel.
        sh("systemctl", "start", "--no-block", "catopanel-steamcmd@$id")
        wait("the refusal") { show(id, "ExecMainStatus", "steamcmd") == "75" }
        assertEquals("RUNNING", state(id))
        act(id, "stop")
        waitForEnd(id)
        Path.of("/srv/catopanel/servers/$id/slow-install").writeText("3")
        assertEquals("202", code(call("POST", "/servers/$id/install", """{"mode":"update"}""")))
        assertEquals("409 OPERATION_IN_PROGRESS", act(id, "start"))
        wait("SteamCMD") { show(id, "ActiveState", "steamcmd") == "activating" }
        sh("systemctl", "start", "--no-block", "catopanel-server@$id")
        wait("the refusal") { show(id, "ExecMainStatus") == "75" }
        waitForEnd(id)
        assertEquals("SUCCEEDED", detail(id).at("operation")!!.text("state"))
        assertEquals("202", act(id, "start"))
        waitFor(id, "RUNNING")
    }

    @Test
    fun `an install that was cut off blocks the start until it is repaired`() {
        val id = create()
        val slow = Path.of("/srv/catopanel/servers/$id/slow-install").apply { writeText("20") }
        call("POST", "/servers/$id/install", """{"mode":"repair"}""")
        // Once by itself, then it gives up.
        wait("the panel to give up") {
            if (show(id, "ActiveState", "steamcmd") == "activating") sh("systemctl", "kill", "--signal=SIGKILL", "catopanel-steamcmd@$id")
            detail(id).at("operation")!!.at("finishedAt") != null
        }
        assertEquals("INSTALL_FAILED", state(id))
        assertEquals("409 NOT_INSTALLED", act(id, "start"))
        Files.delete(slow)
        assertEquals("202", code(call("POST", "/servers/$id/install", """{"mode":"repair"}""")))
        waitForEnd(id)
        assertEquals("202", act(id, "start"))
        waitFor(id, "RUNNING")
    }

    @Test
    fun `an install goes on by itself when the panel restarts in the middle`() {
        val id = create(slow = 1)
        wait("SteamCMD") { show(id, "ActiveState", "steamcmd") == "activating" || state(id) == "STOPPED" }
        sh("systemctl", "kill", "--signal=SIGKILL", "catopanel")
        startPanel()
        waitForEnd(id)
        assertEquals("STOPPED", state(id), detail(id).toString())
    }

    @Test
    fun `after a reboot the running servers come back and the stopped ones do not`() {
        val up = running()
        val down = create()
        sh("systemctl", "stop", "catopanel", "catopanel-server@$up")
        startPanel()
        Thread.sleep(3000)
        assertEquals(listOf("STOPPED_UNEXPECTEDLY"), notices(up), "a restart of the panel alone starts nothing")
        sh("systemctl", "stop", "catopanel")
        // WSL shares one kernel between its systems, so a real reboot would take everything else down too.
        bash("python3 -c \"import sqlite3; c=sqlite3.connect('/var/lib/catopanel/panel.db'); c.execute(\\\"update panel_state set value='another boot'\\\"); c.commit()\"; chown catopanel:catopanel /var/lib/catopanel/*")
        startPanel()
        waitFor(up, "RUNNING", 60)
        assertEquals("STOPPED", state(down))
        assertNotEquals("0", show(up, "MainPID"))
    }

    /** Downloads about 2 GB from Steam, and the pack from Thunderstore. */
    @Test
    @EnabledIfEnvironmentVariable(named = "CATO_LIVE_TESTS", matches = "1")
    fun `the real game runs with the newest pack and a real mod, without the mod, and without either`() {
        val dropIn = Path.of("/run/systemd/system/catopanel-steamcmd@.service.d/test.conf")
        val pretend = dropIn.readText()
        Files.delete(dropIn)
        sh("systemctl", "daemon-reload")
        try {
            val answer = call("POST", "/servers", """{"name":"Live hall","world":"Livegard","password":"longships","port":${port.also { port += 2 }}}""")
            val id = json(answer).text("id")
            val steps = mutableSetOf<String>()
            wait("the download", 1500) { detail(id).at("operation")!!.run { at("step")?.let { steps += it.toString() }; at("finishedAt") != null } }
            assertEquals("SUCCEEDED", detail(id).at("operation")!!.text("state"), detail(id).toString())
            assertEquals("202", act(id, "start"))
            waitFor(id, "RUNNING", 300)
            val live = detail(id)
            val log = Path.of("/var/log/catopanel/servers/$id/console.log")
            assertTrue("Chainloader startup complete" in log.readText())
            println("LIVE steps=$steps version=${live.text("gameVersion")} build=${live.text("gameBuild")} pack=${live.text("packVersion")}")
            fun mods() = json(call("GET", "/servers/$id/mods"))
            val plan = json(call("POST", "/servers/$id/mods/plan", """{"package":"ValheimModding-Jotunn"}"""))
            val added = call("POST", "/servers/$id/mods/install", """{"planId":"${plan.text("id")}","hash":"${plan.text("hash")}"}""")
            assertEquals(200, added.statusCode(), added.body())
            val mod = (mods().at("mods") as JsonArray).single()
            assertEquals("true", detail(id).text("restartRequired"))
            // systemd allows only 5 s here, which is too short for a real save.
            Path.of("/run/systemd/system/catopanel-server@$id.service.d").createDirectories().resolve("test.conf").writeText("[Service]\nTimeoutStopSec=150\n")
            sh("systemctl", "daemon-reload")
            assertEquals("202", act(id, "stop"))
            wait("the save", 160) { state(id) == "STOPPED" }
            waitForEnd(id)
            assertEquals(emptyList<String>(), notices(id))
            assertTrue(bash("find /srv/catopanel/servers/$id/save -name 'Livegard*'").isNotEmpty())

            /** Runs it once and gives what it logged and its environment, and then stops it. */
            fun once(): Pair<String, List<String>> {
                val from = log.readText().length
                assertEquals("202", act(id, "start"))
                waitFor(id, "RUNNING", 300)
                waitForEnd(id)
                val environment = Path.of("/proc/${show(id, "MainPID")}/environ").readText().split('\u0000')
                assertEquals("202", act(id, "stop"))
                wait("the save", 160) { state(id) == "STOPPED" }
                waitForEnd(id)
                return log.readText().drop(from) to environment
            }
            val (withMod, modded) = once()
            assertTrue("Loading [Jotunn ${mod.text("version")}]" in withMod && "Chainloader startup complete" in withMod, withMod.lines().filter { "BepInEx" in it }.joinToString("\n"))
            assertTrue(modded.any { it.startsWith("DOORSTOP_ENABLED") })
            val off = call("PUT", "/servers/$id/mods/${mod.text("id")}/enabled", """{"enabled":false}""")
            assertEquals(200, off.statusCode(), off.body())
            val (without, _) = once()
            assertTrue("Loading [Jotunn" !in without && "Chainloader startup complete" in without)
            assertEquals(204, call("POST", "/servers/$id/install/vanilla").statusCode())
            val (vanilla, plain) = once()
            assertTrue("BepInEx" !in vanilla, "BepInEx still ran")
            println("LIVE mod=${mod.text("version")} vanilla environment=${plain.map { it.substringBefore('=') }.filter { it.isNotEmpty() }} LD=${plain.filter { it.startsWith("LD_") }}")
            assertEquals(emptyList<String>(), plain.filter { it.startsWith("DOORSTOP") || it.startsWith("LD_PRELOAD") })
            val pack = mods().at("pack")!!.text("id")
            assertEquals(200, call("DELETE", "/servers/$id/mods/$pack").statusCode())
            assertTrue(bash("ls /srv/catopanel/servers/$id/game").lines().none { it == "start_server_bepinex.sh" })
        } finally {
            dropIn.writeText(pretend)
            sh("systemctl", "daemon-reload")
        }
    }

    /** The plan's load: 100,000 lines a minute and 10 people watching, one of them on a very slow connection. CATO_LOAD_MINUTES makes it longer. */
    @Test
    fun `a flood of log lines reaches every viewer whole, and the panel's memory stays level`() {
        val minutes = System.getenv("CATO_LOAD_MINUTES")?.toInt() ?: 1
        val id = running("FAKE_LINES_PER_SECOND=1700")
        val ending = java.util.concurrent.atomic.AtomicBoolean()
        val seen = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, Int>>() // viewer to lines and highest number
        val wrong = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val number = Regex(""""text":"load (\d+) """)
        val viewers = (0 until 10).map { viewer ->
            kotlin.concurrent.thread(isDaemon = true) {
                val request = HttpRequest.newBuilder(URI("$base/api/v1/servers/$id/console/stream")).header("Cookie", cookie).build()
                http.send(request, HttpResponse.BodyHandlers.ofInputStream()).body().bufferedReader().use { reader ->
                    var last = 0
                    var count = 0
                    while (!ending.get()) {
                        val line = reader.readLine() ?: break
                        if (viewer == 9) Thread.sleep(400)
                        if (viewer != 9 && line == "event: gap") wrong += "viewer $viewer lost lines after $last"
                        for (match in number.findAll(line)) {
                            val now = match.groupValues[1].toInt()
                            if (now <= last || (viewer != 9 && last != 0 && now != last + 1)) wrong += "viewer $viewer got $now after $last"
                            last = now
                            count++
                        }
                        seen[viewer] = count to last
                    }
                }
            }
        }
        val process = sh("systemctl", "show", "--value", "-p", "MainPID", "catopanel")
        fun memory() = Path.of("/proc/$process/status").readText().lines().first { it.startsWith("VmRSS") }.filter(Char::isDigit).toInt() / 1024
        fun ticks() = Path.of("/proc/$process/stat").readText().substringAfterLast(')').trim().split(' ').let { it[11].toLong() + it[12].toLong() }
        val used = ArrayList<Int>()
        val before = ticks()
        val end = System.nanoTime() + TimeUnit.MINUTES.toNanos(minutes.toLong())
        while (System.nanoTime() < end) { Thread.sleep(5_000); used += memory() }
        val processor = (ticks() - before).toDouble() / (minutes * 60)
        // Whatever the load, a click must still be answered.
        val slowest = (1..20).maxOf { val start = System.nanoTime(); assertEquals("RUNNING", state(id)); (System.nanoTime() - start) / 1_000_000 }
        val written = bash("ls /var/log/catopanel/servers/$id; du -sm /var/log/catopanel/servers/$id")
        ending.set(true)
        assertEquals("202", act(id, "stop"))
        waitFor(id, "STOPPED")
        viewers.forEach { it.join(3_000) }
        println("LOAD minutes=$minutes viewers=$seen memory MB=$used processor=${processor.toInt()}% of a core, slowest answer=$slowest ms, log=${written.lines()}")
        assertEquals(emptyList<String>(), wrong.toList().take(5))
        assertTrue((0 until 9).all { checkNotNull(seen[it]).first > 95_000 * minutes }, "$seen")
        assertTrue(used.last() < 900 && used.last() - used[used.size / 2] < 150, "$used")
        assertTrue(slowest < 1_000, "$slowest ms")
    }

    @Test
    fun `usage agrees with what the kernel says about the process`() {
        val id = running()
        val pid = show(id, "MainPID")
        // A steady load inside the server's own group.
        val group = show(id, "ControlGroup")
        val load = ProcessBuilder("bash", "-c", "echo \$\$ > '/sys/fs/cgroup$group/cgroup.procs' && exec sha256sum /dev/zero").start()
        Thread.sleep(18_000)
        val measured = bash("top -b -d 5 -n 2 -p ${load.pid()} | tail -1 | awk '{print \$9}'").toDouble()
        val last = (json(call("GET", "/servers/$id/stats")).at("samples") as JsonArray).last()
        val shown = last.text("cpuPercent").toDouble()
        val anon = Files.readAllLines(Path.of("/sys/fs/cgroup$group/memory.stat")).first { it.startsWith("anon ") }.substringAfter(' ').toLong()
        load.destroy() // Only now, because its memory counts too.
        assertTrue(shown in measured * 0.9..measured * 1.1, "top $measured, panel $shown")
        assertTrue(last.text("memoryBytes").toLong() in (anon * 0.9).toLong()..(anon * 1.1).toLong(), "kernel $anon, panel ${last.text("memoryBytes")}")
        assertEquals(pid, show(id, "MainPID"))
    }
}

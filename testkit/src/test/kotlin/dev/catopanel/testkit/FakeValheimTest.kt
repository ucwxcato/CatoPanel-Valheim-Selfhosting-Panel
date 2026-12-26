package dev.catopanel.testkit

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText

@EnabledOnOs(OS.LINUX, disabledReason = "The game and its signals are Linux only")
class FakeValheimTest {
    @TempDir
    lateinit var dir: Path
    private var process: Process? = null
    private val log get() = dir.resolve("console.log")

    @AfterEach
    fun cleanUp() {
        process?.descendants()?.forEach { it.destroyForcibly() }
        process?.destroyForcibly()
    }

    private fun start(vararg args: String, options: Map<String, String> = emptyMap()): Process {
        val binary = FakeValheim.installInto(dir)
        return ProcessBuilder(listOf(binary.toString()) + args).directory(dir.toFile())
            .redirectErrorStream(true).redirectOutput(log.toFile())
            .apply { environment() += options }.start().also { process = it }
    }

    private fun waitForLog(text: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!(log.exists() && text in log.readText())) {
            check(System.nanoTime() < deadline) { "Never logged '$text'. Log:\n${log.readText().takeLast(2000)}" }
            Thread.sleep(20)
        }
    }

    private fun signal(name: String, pid: Long) =
        assertEquals(0, ProcessBuilder("kill", "-$name", "$pid").start().waitFor())

    @Test
    fun `becomes ready, then saves and exits cleanly on SIGINT`() {
        val server = start("-name", "Test")
        waitForLog("Game server connected")
        signal("INT", server.pid())
        assertTrue(server.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, server.exitValue())
        assertTrue("World save (5/5) done" in log.readText())
    }

    @Test
    fun `its lines match the captured logs`() {
        val captured = listOf("vanilla-existing-world.log", "crossplay.log")
            .joinToString("\n") { Path.of(System.getProperty("catopanel.fixtures"), "logs", it).readText() }
        val server = start("-name", "CatoTest", "-crossplay")
        waitForLog("join code")
        signal("INT", server.pid())
        server.waitFor(10, TimeUnit.SECONDS)
        val stamp = Regex("""^\d\d/\d\d/\d{4} \d\d:\d\d:\d\d: """)
        val lines = log.readLines()
        assertTrue(lines.size >= 6)
        assertTrue(lines.first() in captured, lines.first())
        for (line in lines.drop(1)) {
            assertTrue(stamp.containsMatchIn(line), line)
            val message = line.replace(stamp, "").substringBefore(" Total time")
            assertTrue(message in captured, "Not in any captured log: $message")
        }
    }

    @Test
    fun `can ignore SIGINT and still be killed`() {
        val server = start(options = mapOf("FAKE_IGNORE_SIGINT" to "1"))
        waitForLog("Game server connected")
        signal("INT", server.pid())
        assertFalse(server.waitFor(1500, TimeUnit.MILLISECONDS))
        signal("KILL", server.pid())
        assertTrue(server.waitFor(5, TimeUnit.SECONDS))
        assertFalse("World save" in log.readText())
    }

    @Test
    fun `can crash after becoming ready`() {
        val server = start(options = mapOf("FAKE_CRASH_AFTER" to "0"))
        assertTrue(server.waitFor(10, TimeUnit.SECONDS))
        assertEquals(139, server.exitValue())
        assertTrue("Game server connected" in log.readText())
    }

    @Test
    fun `can flood the log without losing lines`() {
        start(options = mapOf("FAKE_FLOOD_LINES" to "50000"))
        waitForLog("Game server connected")
        val flood = log.readLines().filter { it.startsWith("flood ") }
        assertEquals((1..50000).map { "flood $it" }, flood)
    }

    @Test
    fun `can leave a child behind`() {
        val server = start(options = mapOf("FAKE_SPAWN_CHILD" to "1"))
        waitForLog("Game server connected")
        val pid = Regex("""Fake child (\d+)""").find(log.readText())!!.groupValues[1].toLong()
        val child = ProcessHandle.of(pid).orElseThrow()
        signal("KILL", server.pid())
        server.waitFor(5, TimeUnit.SECONDS)
        assertTrue(child.isAlive)
        child.destroyForcibly()
    }

    @Test
    fun `reads options from a file and records exact arguments`() {
        Files.writeString(dir.resolve("fake-valheim.conf"), "FAKE_NEVER_READY=1\nFAKE_ARGV_FILE=argv.bin\nPATH=/nowhere\n")
        val args = arrayOf("-name", "Two words \"\$(id)\" `x` ᚠ", "-password", "")
        start(*args)
        waitForLog("Valheim version")
        Thread.sleep(500)
        assertEquals(args.joinToString("") { "$it\u0000" }, dir.resolve("argv.bin").readText())
        assertFalse("Game server connected" in log.readText())
    }
}

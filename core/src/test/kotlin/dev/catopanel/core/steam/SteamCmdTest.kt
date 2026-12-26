package dev.catopanel.core.steam

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.io.path.readText

class SteamCmdTest {
    private fun path(name: String) = Path.of(System.getProperty("catopanel.fixtures"), "steamcmd", name)
    private fun output(name: String) = SteamOutput().also { path(name).readLines().forEach(it::line) }
    private val manifest = AppManifest.parse(path("appmanifest-complete.acf").readText())

    @Test
    fun `accepts a real successful run`() {
        val output = output("validate-success.log")
        assertTrue(output.installed)
        assertEquals(AppManifest(true, "27032955"), manifest)
        assertNull(judgeInstall(0, output, manifest, true, 1))
    }

    @Test
    fun `reads progress`() {
        val output = SteamOutput()
        output.line("\u001B[0m Update state (0x5) verifying install, progress: 64.53 (1411733942 / 2187879577)")
        assertEquals(SteamProgress("verifying install", 64.53), output.progress)
    }

    @Test
    fun `explains the failures seen in M0`() {
        val full = judgeInstall(8, output("error-0x202-disk-full.log"), null, false, 300_000_000)!!
        assertEquals("0x202", full.code)
        assertTrue("disk is full" in full.message && "0.3 GB" in full.message)
        assertEquals("0x602", judgeInstall(8, output("error-0x602-unwritable.log"), null, false, 1)!!.code)
    }

    @Test
    fun `an exit code of 0 is not enough`() {
        val good = output("validate-success.log")
        assertEquals("NO_SUCCESS", judgeInstall(0, SteamOutput(), manifest, true, 1)!!.code)
        assertEquals("INCOMPLETE", judgeInstall(0, good, null, true, 1)!!.code)
        // 1026 is what a run killed half-way left behind.
        val partial = AppManifest.parse(path("appmanifest-complete.acf").readText().replace("\"StateFlags\"\t\t\"4\"", "\"StateFlags\"\t\t\"1026\""))
        assertFalse(partial.complete)
        assertEquals("INCOMPLETE", judgeInstall(0, good, partial, true, 1)!!.code)
        assertEquals("NO_BINARY", judgeInstall(0, good, manifest, false, 1)!!.code)
        assertEquals("EXIT", judgeInstall(null, good, manifest, true, 1)!!.code)
        assertFalse(judgeInstall(75, SteamOutput(), null, false, 1)!!.retry)
    }
}

package dev.catopanel.core.logs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.ZoneOffset
import kotlin.io.path.readLines
import kotlin.io.path.readText

class ServerLogTest {
    private fun fixture(name: String) = Path.of(System.getProperty("catopanel.fixtures"), "logs", name).readLines()

    /** Every state in which the given fact had a new value, in order. */
    private fun <T> history(lines: List<String>, fact: (LogFacts) -> T): List<T> {
        val log = ServerLog(ZoneOffset.UTC)
        return lines.map { log.line(it, 1); fact(log.facts) }.fold(mutableListOf()) { all, it -> if (all.isEmpty() || all.last() != it) all += it; all }
    }

    private fun run(vararg lines: String): ServerLog {
        val log = ServerLog(ZoneOffset.UTC)
        log.line("[UnityMemory] Configuration Parameters - Can be set up in boot.config", 1)
        for (line in lines) log.line("12/25/2026 18:46:42: $line", 1)
        return log
    }

    @Test
    fun `needs both lines before a server counts as ready`() {
        for (name in listOf("vanilla-new-world.log", "vanilla-existing-world.log", "bepinex.log", "crossplay.log")) {
            val lines = fixture(name)
            assertEquals(listOf(false, true), history(lines) { it.ready }, name)
            assertEquals("1.0.32", history(lines) { it.gameVersion }.last(), name)
            assertTrue(history(lines) { it.shuttingDown }.last(), name)
        }
        val lines = fixture("vanilla-new-world.log")
        assertTrue(lines.indexOfFirst { it.endsWith("Game server connected") } < lines.indexOfFirst { it.endsWith("Opened Steam server") })
        assertFalse(run("Game server connected").facts.ready)
        assertFalse(run("Opened Steam server").facts.ready)
    }

    @Test
    fun `finds the join code, the pack and the last save`() {
        assertEquals(listOf(null, "123456", null), history(fixture("crossplay-players.log")) { it.joinCode })
        assertEquals("5.4.2360", history(fixture("bepinex.log")) { it.bepInExVersion }.last())
        assertEquals(1_798_224_556_000, history(fixture("vanilla-players.log")) { it.lastSaveAt }[1]) // 18:49:16
    }

    @Test
    fun `follows real players through leaving, a kick, a ban and coming back`() {
        val seen = history(fixture("vanilla-players.log")) { it.online.count to it.online.players?.map(Player::name) }
        val here = 1 to listOf("Astrid")
        val loading = 1 to emptyList<String>()
        val nobody = 0 to emptyList<String>()
        // Joined, left, joined, kicked, refused while banned (never counted), joined, left. The name goes a line before the socket.
        assertEquals(listOf(nobody, loading, here, loading, nobody, loading, here, nobody, loading, here, loading, nobody), seen)
        assertEquals(listOf(nobody, loading, here, nobody), history(fixture("crossplay-players.log")) { it.online.count to it.online.players?.map(Player::name) })
    }

    @Test
    fun `a death and a respawn do not change who is online or since when`() {
        val log = run("Got handshake from client 1", "Server: New peer connected,sending global keys", "Got character ZDOID from Astrid : 7:5")
        val before = log.facts.online
        log.line("12/25/2026 18:50:33: Got character ZDOID from Astrid : 0:0", 1)
        log.line("12/25/2026 18:50:35: Got character ZDOID from Astrid : 7:110", 1)
        assertEquals(before, log.facts.online)
    }

    @Test
    fun `names the right one when several come and go at once`() {
        val peer = "Server: New peer connected,sending global keys"
        val log = run(
            "Got handshake from client 1", "Got handshake from client 2", "Got handshake from client 3", peer, peer, peer,
            "Got character ZDOID from Leif : 30:1", "Got character ZDOID from Astrid : 10:1", "Got character ZDOID from Runa : 20:1",
        )
        assertEquals(3, log.facts.online.count)
        log.line("12/25/2026 18:50:33: Destroying abandoned non persistent zdo 10:4 owner 10", 1)
        log.line("12/25/2026 18:50:33: Closing socket 1", 1)
        assertEquals(2 to listOf("Leif", "Runa"), log.facts.online.let { it.count to it.players!!.map(Player::name) })
    }

    @Test
    fun `counts without names when the log does not say who left`() {
        val peer = "Server: New peer connected,sending global keys"
        val log = run("Got handshake from client 1", peer, "Got handshake from client 2", peer, "Got character ZDOID from Leif : 30:1", "Got character ZDOID from Runa : 20:1", "Closing socket 1")
        assertEquals(PlayersOnline(1, null), log.facts.online)
        log.line("12/25/2026 18:50:33: Closing socket 2", 1)
        assertEquals(PlayersOnline(0, emptyList()), log.facts.online)
    }

    @Test
    fun `someone refused while another waits is not counted`() {
        val log = run("Got handshake from client 1", "Got handshake from client 2", "Server: New peer connected,sending global keys")
        assertEquals(1, log.facts.online.count)
        log.line("12/25/2026 18:50:33: Closing socket 1", 1)
        assertEquals(1, log.facts.online.count)
    }

    @Test
    fun `counts crossplay players whose connection is lost`() {
        val peer = "Server: New peer connected,sending global keys"
        val lost = "12/25/2026 18:59:34: Player connection lost server \"X\" that has join code 1, now 2 player(s)"
        val log = run("Got handshake from client playfab/A", peer, "Got handshake from client playfab/B", peer)
        log.line(lost, 1)
        assertEquals(1, log.facts.online.count)
        log.line("12/25/2026 19:00:00: Got handshake from client playfab/A", 1)
        log.line("12/25/2026 19:00:01: $peer", 1)
        assertEquals(2, log.facts.online.count)
        log.line(lost, 1)
        log.line(lost, 1)
        assertEquals(0, log.facts.online.count)
    }

    @Test
    fun `names and mods cannot fake other lines`() {
        val log = run("Got handshake from client 1", "Server: New peer connected,sending global keys", "Got character ZDOID from x : 0:0 Opened Steam server : 9:1")
        assertEquals("x : 0:0 Opened Steam server", log.facts.online.players!!.single().name)
        assertFalse(log.facts.ready)
        log.line("Game server connected", 1)
        log.line("[Info   : SomeMod] 12/25/2026 18:50:33: Opened Steam server", 1)
        log.line("99/99/2026 18:50:33: Opened Steam server", 1)
        assertFalse(log.facts.worldReady || log.facts.networkReady)
    }

    @Test
    fun `a new run forgets the old one`() {
        val log = run("Game server connected", "Opened Steam server", "Got handshake from client 1", "Server: New peer connected,sending global keys")
        log.line("[UnityMemory] Configuration Parameters - Can be set up in boot.config", 5)
        assertEquals(LogFacts(runSeenAt = 5), log.facts)
        // The marker is really the first line of every captured run.
        for (name in listOf("vanilla-new-world.log", "bepinex.log", "crossplay.log")) assertTrue(fixture(name).first().startsWith("[UnityMemory] Configuration Parameters"), name)
    }

    @Test
    fun `notices the missing crossplay library`() {
        val log = run()
        log.line("DllNotFoundException: libParty.so assembly:<unknown assembly> type:<unknown type> member:(null)", 1)
        assertTrue(log.facts.crossplayLibraryMissing)
    }

    @Test
    fun `cleans a line but keeps its colours`() {
        fun clean(text: String) = ConsoleText.clean(text.encodeToByteArray())
        assertEquals("[Message:   BepInEx] x", clean("\uFEFF[Message:   BepInEx] x\r\n"))
        assertEquals("\u001B[31mred\u001B[0m", clean("\u001B[2J\u001B[31mred\u001B[0m\u001B]0;title\u0007\u0008\u0000"))
        assertEquals("100%", clean(" 10%\r 50%\r100%\r"))
        assertEquals("a\tb", clean("a\tb"))
        assertEquals("<img src=x>", clean("<img src=x>"))
        assertEquals("\uFFFD", ConsoleText.clean(byteArrayOf(0xC3.toByte())))
        assertTrue(clean("x".repeat(20_000)).length < 16_400)
        for (cut in listOf("\u001B", "\u001B[", "\u001B[31", "\u001B]0;never ends")) assertFalse(clean("a$cut").any { it == '\u0007' || it == '\u0000' }, cut)
    }

    @Test
    fun `finds warnings and errors in the captured format`() {
        assertEquals(LogLevel.INFO, ConsoleText.level("[Info   :   BepInEx] fine"))
        assertEquals(LogLevel.WARNING, ConsoleText.level("[Warning:   BepInEx] hm"))
        assertEquals(LogLevel.ERROR, ConsoleText.level("[Error  :   BepInEx] bad"))
        assertEquals(LogLevel.ERROR, ConsoleText.level("DllNotFoundException: libParty.so"))
        assertEquals(LogLevel.INFO, ConsoleText.level("12/25/2026 18:46:42: Error is only a word"))
        val all = fixture("vanilla-players.log").joinToString("\n")
        assertEquals(all, Path.of(System.getProperty("catopanel.fixtures"), "logs", "vanilla-players.log").readText().trimEnd())
        assertNull(ServerLog(ZoneOffset.UTC).line("no time here", 1))
    }
}

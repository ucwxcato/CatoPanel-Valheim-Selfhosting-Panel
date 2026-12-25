package dev.catopanel.core.launch

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Rules that must hold for any settings, tried on many random ones. The seed is fixed so failures repeat. */
class LaunchPropertyTest {
    private fun forAll(check: (ServerSettings) -> Unit) {
        val random = Random(20261225)
        repeat(3000) { check(random.settings()) }
    }

    private fun Random.settings(): ServerSettings {
        val rules = if (nextInt(5) == 0) WorldRules.Unmanaged else WorldRules.Managed(
            Preset.entries.random(this),
            Modifier.entries.shuffled(this).take(nextInt(6)).associateWith { it.values.random(this) },
            WorldKey.entries.shuffled(this).take(nextInt(7)).toSet(),
        )
        return ServerSettings(
            name = HOSTILE.random(this) + nextInt(100),
            world = "World ${nextInt(1000)}",
            // Always distinct from every other value, so finding it in redacted text means a leak.
            password = Secret("s3cr3t-${nextInt(1_000_000)}" + HOSTILE.random(this)),
            port = nextInt(1024, 65535),
            public = nextBoolean(),
            crossplay = nextBoolean(),
            instanceId = if (nextBoolean()) "i${nextInt(100)}" else null,
            saveIntervalSeconds = nextInt(60, 86401),
            backups = nextInt(0, 101),
            worldRules = rules,
            runner = Runner.entries.random(this),
        )
    }

    @Test
    fun `the same input gives the same bytes, whatever order rules were chosen in`() = forAll { settings ->
        val rules = settings.worldRules
        val reordered = if (rules !is WorldRules.Managed) settings else settings.copy(
            worldRules = rules.copy(
                modifiers = rules.modifiers.entries.reversed().associate { it.toPair() },
                keys = rules.keys.reversed().toSet(),
            ),
        )
        val spec = ready(settings).spec
        assertArrayEquals(LaunchFile.encode(spec), LaunchFile.encode(ready(reordered).spec))
        assertEquals(spec.sha256, ready(reordered).spec.sha256)
        assertEquals(SettingsJson.encode(settings), SettingsJson.encode(reordered))
    }

    @Test
    fun `rules go reset, preset, modifiers, keys, and nothing is sent when unmanaged`() = forAll { settings ->
        val argv = ready(settings).spec.argv
        val order = listOf("-resetmodifiers", "-preset", "-modifier", "-setkey")
        val flags = argv.filter { it in order }
        if (settings.worldRules is WorldRules.Managed) {
            assertEquals(listOf("-resetmodifiers", "-preset"), flags.take(2))
            assertEquals(1, flags.count { it == "-resetmodifiers" })
            assertEquals(1, flags.count { it == "-preset" })
            assertEquals(flags.sortedBy { order.indexOf(it) }, flags)
        } else {
            assertTrue(flags.isEmpty())
        }
    }

    @Test
    fun `text values arrive unchanged as one argument each`() = forAll { settings ->
        val argv = ready(settings).spec.argv
        assertEquals(settings.name, argv[argv.indexOf("-name") + 1])
        assertEquals(settings.password.reveal(), argv[argv.indexOf("-password") + 1])
        assertEquals(1, argv.count { it == "-password" })
    }

    @Test
    fun `the launch file and the stored settings survive a round trip`() = forAll { settings ->
        val spec = ready(settings).spec
        assertEquals(spec, LaunchFile.decode(LaunchFile.encode(spec)))
        assertEquals(Outcome.Ok(settings), SettingsJson.decode(SettingsJson.encode(settings), settings.password))
    }

    @Test
    fun `the password never appears outside the launch file`() {
        var previous: ServerSettings? = null
        forAll { settings ->
            val result = ready(settings)
            val review = reviewSettings(previous, settings, INSTALL, restartNeeded = true)
            val visible = listOf(
                result, result.spec, result.spec.redactedCommand(), result.spec.redactedArgv, settings, SettingsJson.encode(settings),
                review, LaunchCompiler.compile(settings.copy(port = 1, world = "/"), INSTALL),
            ).joinToString("\n")
            assertFalse("s3cr3t" in visible, visible)
            previous = settings
        }
    }

    @Test
    fun `a launch file cut off anywhere is refused`() {
        val bytes = LaunchFile.encode(ready(VANILLA).spec)
        for (length in 0 until bytes.size) assertNull(LaunchFile.decode(bytes.copyOf(length)), "Accepted $length of ${bytes.size} bytes")
    }

    @Test
    fun `other damage to a launch file is refused`() {
        val good = LaunchFile.encode(ready(VANILLA).spec).decodeToString()
        val bad = mapOf(
            "record after the end" to good + "A:-setkey\u0000",
            "unknown record" to good.replace("A:-port", "B:-port"),
            "other program" to good.replace("./valheim_server.x86_64", "/bin/sh"),
            "bad variable name" to good.replace("E:SteamAppId", "E:-u"),
        )
        bad.forEach { (what, text) ->
            assertNotEquals(good, text)
            assertNull(LaunchFile.decode(text.encodeToByteArray()), what)
        }
        assertNull(LaunchFile.decode(byteArrayOf(0x41, 0x3a, 0xff.toByte(), 0) + good.encodeToByteArray()), "invalid UTF-8")
    }
}

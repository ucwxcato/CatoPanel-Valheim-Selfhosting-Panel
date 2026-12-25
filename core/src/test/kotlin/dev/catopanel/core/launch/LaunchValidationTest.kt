package dev.catopanel.core.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LaunchValidationTest {
    @Test
    fun `text the game cannot receive safely is refused in every text field`() {
        val unsafe = mapOf(
            "invalid_characters" to listOf("a\u0000bcde", "ab\ncdef", "ab\rcdef", "abcdef\n", "\tabcdef", "ab\u001b[2Jcd", "ab\u0085cd", "ab\u2028cd", "ab\u202Ecd", "abcd\uD800"),
            "leading_dash" to listOf("-setkey", "--name", "-abcdef"),
        )
        for ((code, texts) in unsafe) for (text in texts) {
            assertEquals(mapOf("name" to code), errors(VANILLA.copy(name = text)))
            assertEquals(mapOf("world" to code), errors(VANILLA.copy(world = text)))
            assertEquals(mapOf("password" to code), errors(VANILLA.copy(password = Secret(text))))
            assertEquals(mapOf("instanceId" to code), errors(VANILLA.copy(instanceId = text)))
        }
        assertEquals("leading_dash", errors(VANILLA.copy(name = "  -name"))["name"])
    }

    @Test
    fun `names`() {
        for (name in listOf("", "   ", "x".repeat(65))) assertEquals(mapOf("name" to "length"), errors(VANILLA.copy(name = name)))
        for (name in listOf("x", "x".repeat(64), "👨".repeat(64))) assertEquals(emptyMap<String, String>(), errors(VANILLA.copy(name = name)))
        assertEquals("Hall", ready(VANILLA.copy(name = "  Hall ")).spec.argv[2])
        for (world in listOf("", " a", "a ", "../x", "a/b", "é", "x".repeat(33), "a.b")) {
            assertEquals(mapOf("world" to "invalid_world"), errors(VANILLA.copy(world = world)), world)
        }
    }

    @Test
    fun `passwords`() {
        for (short in listOf("", "1234", "x".repeat(65))) {
            assertEquals(mapOf("password" to "length"), errors(VANILLA.copy(password = Secret(short))))
        }
        val visible = listOf(
            VANILLA.copy(name = "The Hearth", password = Secret("hearth")),
            VANILLA.copy(world = "Midgard", password = Secret("Midgard")),
            VANILLA.copy(instanceId = "hidden-1", password = Secret("hidden")),
        )
        for (settings in visible) assertEquals(mapOf("password" to "in_visible_text"), errors(settings))
    }

    @Test
    fun `ports`() {
        for (port in listOf(-1, 0, 1023, 65535)) assertEquals(mapOf("port" to "out_of_range"), errors(VANILLA.copy(port = port)))
        for (port in listOf(1024, 65534)) assertEquals(emptyMap<String, String>(), errors(VANILLA.copy(port = port)))
        val other = INSTALL.copy(portsInUse = setOf(2456, 2457))
        for (port in listOf(2455, 2456, 2457)) assertEquals(mapOf("port" to "port_in_use"), errors(VANILLA.copy(port = port), other))
        assertEquals(emptyMap<String, String>(), errors(VANILLA.copy(port = 2458), other))
    }

    @Test
    fun `save and backup numbers`() {
        assertEquals(setOf("saveIntervalSeconds"), errors(VANILLA.copy(saveIntervalSeconds = 59)).keys)
        assertEquals(setOf("saveIntervalSeconds"), errors(VANILLA.copy(saveIntervalSeconds = 86401)).keys)
        assertEquals(emptyList<SettingsIssue>(), ready(VANILLA.copy(saveIntervalSeconds = 3600)).warnings)
        assertEquals("long_save_interval", ready(VANILLA.copy(saveIntervalSeconds = 3601)).warnings.single().code)
        val bad = VANILLA.copy(backups = -1, backupShortSeconds = 0, backupLongSeconds = -5)
        assertEquals(setOf("backups", "backupShortSeconds", "backupLongSeconds"), errors(bad).keys)
    }

    @Test
    fun `BepInEx is the default, and needs a pack we recognise`() {
        val settings = ServerSettings("Hall", "Midgard", Secret("correct horse 7"))
        assertEquals(Runner.BEPINEX, settings.runner)
        assertEquals("bepinex_missing", errors(settings, INSTALL.copy(bepInEx = BepInExState.NOT_INSTALLED))["runner"])
        assertEquals("bepinex_unrecognised", errors(settings, INSTALL.copy(bepInEx = BepInExState.UNRECOGNISED))["runner"])
        assertEquals("1", ready(settings).spec.env["DOORSTOP_ENABLED"])
        val vanilla = ready(VANILLA, INSTALL.copy(bepInEx = BepInExState.UNRECOGNISED)).spec
        assertTrue(vanilla.env.keys.none { it.startsWith("DOORSTOP") || it == "LD_PRELOAD" })
    }

    @Test
    fun `crossplay warns only about mods that are loaded and that players need`() {
        val install = INSTALL.copy(clientMods = listOf("Team-Ships"))
        val modded = VANILLA.copy(runner = Runner.BEPINEX, crossplay = true)
        assertEquals("crossplay_client_mods", ready(modded, install).warnings.single().code)
        assertTrue(ready(modded).warnings.isEmpty())
        assertTrue(ready(modded.copy(crossplay = false), install).warnings.isEmpty())
        assertTrue(ready(modded.copy(runner = Runner.VANILLA), install).warnings.isEmpty())
    }

    @Test
    fun `a modifier refuses another modifier's value`() {
        val rules = WorldRules.Managed(modifiers = mapOf(Modifier.RAIDS to ModifierValue.VERY_HARD))
        assertEquals(mapOf("worldRules.modifiers.raids" to "unknown_name"), errors(VANILLA.copy(worldRules = rules)))
    }

    @Test
    fun `unknown rule names are refused with the closest real one`() {
        fun message(preset: String = "normal", modifiers: Map<String, String> = emptyMap(), keys: List<String> = emptyList()) =
            (parseWorldRules(preset, modifiers, keys) as Outcome.Invalid).errors.single().message
        assertEquals("Unknown world key \"firehazards\". Did you mean \"fire\"?", message(keys = listOf("firehazards")))
        assertTrue("\"fire\"" in message(keys = listOf("Fire")))
        assertTrue("\"noportals\"" in message(keys = listOf("NoPortals")))
        assertTrue("\"hardcore\"" in message(preset = "hardcor"))
        assertTrue("\"deathpenalty\"" in message(modifiers = mapOf("death_penalty" to "hard")))
        assertEquals("Unknown value \"normal\". Use one of: none, muchless, less, more, muchmore.", message(modifiers = mapOf("raids" to "normal")))
        assertTrue("Use one of" in message(keys = listOf("zzzzzz")))
        assertEquals(3, (parseWorldRules("x", mapOf("y" to "z"), listOf("w")) as Outcome.Invalid).errors.size)
        val long = message(keys = listOf("k\n".repeat(5000)))
        assertTrue(long.length < 200 && '\n' !in long)
    }
}

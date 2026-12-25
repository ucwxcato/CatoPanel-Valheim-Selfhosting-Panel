package dev.catopanel.core.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Expected output, kept in contracts/fixtures/launch. A `.txt` file is a launch file with each NUL
 * written as a newline; deploy/bin/test-cato-launch.sh feeds the same files to the real launcher.
 */
class LaunchGoldenTest {
    private val dir = Path.of(System.getProperty("catopanel.launchFixtures"))

    private fun check(file: String, actual: String) {
        val path = dir.resolve(file)
        if (System.getProperty("catopanel.updateGoldens") == "true") Files.writeString(path, actual)
        assertTrue(Files.exists(path), "Missing $file. Run ./gradlew :core:test -PupdateGoldens and review it")
        assertEquals(Files.readString(path), actual, file)
    }

    private fun lines(settings: ServerSettings) = LaunchFile.encode(ready(settings).spec).decodeToString().replace('\u0000', '\n')

    @Test
    fun `whole launch files`() {
        val everything = WorldRules.Managed(Preset.HARD, Modifier.entries.associateWith { it.values.last() }, WorldKey.entries.toSet())
        val cases = mapOf(
            "vanilla" to VANILLA,
            "bepinex" to VANILLA.copy(runner = Runner.BEPINEX),
            "crossplay" to VANILLA.copy(crossplay = true, public = false),
            "all-options" to VANILLA.copy(
                port = 2466, public = false, crossplay = true, instanceId = "hall-2", saveIntervalSeconds = 600,
                backups = 8, backupShortSeconds = 3600, backupLongSeconds = 86400, worldRules = everything, runner = Runner.BEPINEX,
            ),
        ) + HOSTILE.mapIndexed { i, text ->
            "hostile-%02d".format(i + 1) to VANILLA.copy(name = "<$text>", password = Secret("$text<pw>"))
        }
        cases.forEach { (name, settings) -> check("$name.txt", lines(settings)) }
        val onDisk = Files.list(dir).use { files -> files.map { it.fileName.toString() }.filter { it.endsWith(".txt") }.toList() }
        assertEquals(cases.keys.map { "$it.txt" }.sorted(), onDisk.sorted(), "A fixture has no test, or the other way round")
    }

    @Test
    fun `every preset, modifier value and key`() {
        val cases = buildList {
            add("unmanaged" to WorldRules.Unmanaged)
            for (preset in Preset.entries) add("preset ${preset.arg}" to WorldRules.Managed(preset))
            for (modifier in Modifier.entries) for (value in modifier.values) {
                add("${modifier.arg} ${value.arg}" to WorldRules.Managed(modifiers = mapOf(modifier to value)))
            }
            for (key in WorldKey.entries) add("key ${key.arg}" to WorldRules.Managed(keys = setOf(key)))
        }
        check("world-rules.tsv", cases.joinToString("") { (name, rules) ->
            val argv = ready(VANILLA.copy(worldRules = rules)).spec.argv
            "$name\t${argv.drop(argv.indexOf("-backuplong") + 2).joinToString(" ")}\n"
        })
    }

    @Test
    fun `offers exactly the values in Iron Gate's guide, and marks the two extra keys`() {
        assertEquals("normal casual easy hard hardcore immersive hammer", Preset.entries.joinToString(" ") { it.arg })
        assertEquals(
            mapOf(
                "combat" to "veryeasy easy hard veryhard",
                "deathpenalty" to "casual veryeasy easy hard hardcore",
                "resources" to "muchless less more muchmore most",
                "raids" to "none muchless less more muchmore",
                "portals" to "casual hard veryhard",
            ),
            Modifier.entries.associate { modifier -> modifier.arg to modifier.values.joinToString(" ") { it.arg } },
        )
        assertEquals("nobuildcost playerevents passivemobs nomap", WorldKey.entries.filter { it.documented }.joinToString(" ") { it.arg })
        assertEquals("fire noportals", WorldKey.entries.filter { !it.documented }.joinToString(" ") { it.arg })
    }
}

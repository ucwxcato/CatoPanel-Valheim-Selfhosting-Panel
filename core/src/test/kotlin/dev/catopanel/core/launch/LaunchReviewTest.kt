package dev.catopanel.core.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LaunchReviewTest {
    private val managed = WorldRules.Managed(Preset.HARD, mapOf(Modifier.RAIDS to ModifierValue.NONE), setOf(WorldKey.NO_MAP))
    private fun review(old: ServerSettings?, new: ServerSettings, install: InstallFacts = INSTALL, restart: Boolean = false) =
        reviewSettings(old, new, install, restart)

    @Test
    fun `lists each changed setting and nothing else`() {
        assertEquals(SettingsReview(emptyList(), emptySet()), review(VANILLA, VANILLA))
        assertEquals(
            listOf(
                FieldChange("port", "2456", "2460"),
                FieldChange("worldRules", "unmanaged", "managed"),
                FieldChange("worldRules.preset", null, "hard"),
                FieldChange("worldRules.modifiers.raids", null, "none"),
                FieldChange("worldRules.keys.nomap", null, "on"),
            ),
            review(VANILLA, VANILLA.copy(port = 2460, worldRules = managed)).changes,
        )
        assertEquals(FieldChange("worldRules.keys.nomap", "on", null), review(VANILLA.copy(worldRules = managed), VANILLA).changes.last())
    }

    @Test
    fun `says that the password changed without showing either one`() {
        val change = review(VANILLA, VANILLA.copy(password = Secret("another one"))).changes.single()
        assertEquals(FieldChange("password", Secret.MASK, Secret.MASK), change)
    }

    @Test
    fun `impacts`() {
        val cases = mapOf(
            VANILLA.copy(name = "Other") to emptySet(),
            VANILLA.copy(port = 2460) to setOf(Impact.CONNECTIVITY),
            VANILLA.copy(password = Secret("another one")) to setOf(Impact.CONNECTIVITY),
            VANILLA.copy(crossplay = true) to setOf(Impact.CONNECTIVITY),
            VANILLA.copy(public = false) to setOf(Impact.CONNECTIVITY),
            VANILLA.copy(world = "Other") to setOf(Impact.WORLD),
            VANILLA.copy(worldRules = managed) to setOf(Impact.WORLD),
        )
        cases.forEach { (new, expected) -> assertEquals(expected, review(VANILLA, new).impacts, "$new") }
        assertEquals(setOf(Impact.WORLD), review(VANILLA.copy(worldRules = managed), VANILLA).impacts, "leaving managed")
        assertEquals(setOf(Impact.RESTART), review(VANILLA, VANILLA, restart = true).impacts)
        assertTrue(Impact.WORLD.typeServerName && Impact.WORLD_CONVERSION.typeServerName)
    }

    @Test
    fun `an old world always warns about conversion`() {
        val install = INSTALL.copy(worlds = mapOf("Midgard" to WorldFormat.LEGACY))
        assertEquals(setOf(Impact.WORLD_CONVERSION), review(VANILLA, VANILLA, install).impacts)
        assertEquals(setOf(Impact.WORLD), review(VANILLA, VANILLA.copy(world = "Fresh"), install).impacts)
    }

    @Test
    fun `the first apply warns only when it would replace an existing world's rules`() {
        val existing = INSTALL.copy(worlds = mapOf("Midgard" to WorldFormat.CURRENT))
        assertEquals(emptySet<Impact>(), review(null, VANILLA).impacts)
        assertEquals(emptySet<Impact>(), review(null, VANILLA.copy(worldRules = managed)).impacts)
        assertEquals(emptySet<Impact>(), review(null, VANILLA, existing).impacts)
        assertEquals(setOf(Impact.WORLD), review(null, VANILLA.copy(worldRules = managed), existing).impacts)
    }

    @Test
    fun `the shown command is quoted so its parts cannot be confused`() {
        val command = ready(VANILLA).spec.redactedCommand()
        assertTrue("./valheim_server.x86_64 -name 'Cato'\\''s Hall' -port 2456 -world Midgard -password ******** -savedir" in command, command)
    }

    @Test
    fun `the shown command splits into parts that keep each flag with its values`() {
        val spec = ready(VANILLA.copy(worldRules = managed)).spec
        val parts = spec.redactedParts()
        assertEquals(spec.redactedCommand(), parts.joinToString(" "))
        assertTrue(parts.containsAll(listOf("SteamAppId=892970", "./valheim_server.x86_64", "-name 'Cato'\\''s Hall'", "-password ********", "-modifier raids none", "-resetmodifiers")), "$parts")
    }

    @Test
    fun `finds worlds of both kinds and skips the game's own backups`() {
        val found = worldsIn(
            mapOf(
                "Midgard" to true, "Old.fwl" to false, "Old.db" to false, "Half.db" to false, "Both" to true, "Both.fwl" to false, "Both.db" to false,
                "Old.fwl.old" to false, "notes.txt" to false, "Old_backup_auto-20261224.fwl" to false, "Midgard_backup_auto-1" to true,
            ),
        )
        assertEquals(mapOf("Midgard" to WorldFormat.CURRENT, "Old" to WorldFormat.LEGACY, "Half" to WorldFormat.LEGACY, "Both" to WorldFormat.CURRENT), found)
    }

    @Test
    fun `stored settings that do not match exactly are refused`() {
        val json = SettingsJson.encode(VANILLA.copy(worldRules = managed))
        fun code(text: String): String {
            assertTrue(text != json)
            return (SettingsJson.decode(text, VANILLA.password) as Outcome.Invalid).errors.first().code
        }
        assertEquals("unknown_version", code(json.replace("\"schemaVersion\":1", "\"schemaVersion\":2")))
        assertEquals("unknown_version", code("{}"))
        assertEquals("unknown_name", code(json.replace("nomap", "nomaps")))
        assertEquals("unknown_name", code(json.replace("VANILLA", "FORGE")))
        assertEquals("unreadable", code(json.replace("\"port\":2456,", "")))
        assertEquals("unreadable", code(json.replace("\"port\"", "\"extra\":1,\"port\"")))
        assertEquals("unreadable", code("not json"))
        assertEquals("unreadable", code("[]"))
    }
}

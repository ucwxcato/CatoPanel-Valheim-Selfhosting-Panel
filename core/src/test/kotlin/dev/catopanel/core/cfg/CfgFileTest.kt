package dev.catopanel.core.cfg

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

class CfgFileTest {
    /** The file in BepInExPack_Valheim 5.4.2360, unchanged. It mixes both line endings. */
    private val real = Files.readAllBytes(Path.of(System.getProperty("catopanel.fixtures"), "configs", "BepInEx.cfg")).decodeToString()

    @Test
    fun `reads the pack's own file`() {
        assertTrue("\r\n" in real && Regex("[^\r]\n").containsMatchIn(real), "the fixture lost its line endings")
        val cfg = CfgFile.parse(real)
        assertEquals(real, cfg.text)
        val all = cfg.entries.associateBy { "${it.section}/${it.key}" }
        assertEquals(real.lines().count { "=" in it && !it.startsWith("#") }, all.size)
        assertEquals(
            CfgEntry(
                "Logging.Console", "LogLevels", "Fatal, Error, Warning, Message, Info", "Which log levels to show in the console output.", "LogLevel",
                "Fatal, Error, Warning, Message, Info", listOf("None", "Fatal", "Error", "Warning", "Message", "Info", "Debug", "All"), true, null, null,
            ),
            all["Logging.Console/LogLevels"],
        )
        assertEquals(listOf("true", "Boolean", "false"), all.getValue("Logging.Console/Enabled").run { listOf(value, type, default) })
        assertEquals(listOf("true", null, ""), all.getValue("Logging.Console/ForceBepInExTTYDriver").run { listOf(value, type, description) })
        assertTrue(all.getValue("Preloader/ApplyRuntimePatches").description.startsWith("Enables or disables runtime patches.\nThis should"))
    }

    @Test
    fun `changes only the value`() {
        val changed = CfgFile.parse(real).set("Logging.Disk", "Enabled", "false")!!.text
        val differing = real.split("\n").zip(changed.split("\n")).filter { it.first != it.second }
        assertEquals(listOf("Enabled = true\r" to "Enabled = false\r"), differing)
        assertEquals(real, CfgFile.parse(changed).set("Logging.Disk", "Enabled", "true")!!.text)
        assertNull(CfgFile.parse(real).set("Logging", "Enabled", "false"))
    }

    @Test
    fun `keeps odd spacing, empty values and values with signs`() {
        fun set(line: String, value: String) = CfgFile.parse(line).set("", "a", value)!!.text
        assertEquals("  a=  2  \n", set("  a=  1  \n", "2"))
        assertEquals("a = 2", set("a = ", "2"))
        assertEquals("a= 2", set("a=", "2"))
        assertEquals("a = ", set("a = b=c", ""))
        assertEquals("b=c # not a comment", CfgFile.parse("a = b=c # not a comment").entries.single().value)
    }

    @Test
    fun `the last of two equal keys counts, as in BepInEx`() {
        val cfg = CfgFile.parse("[s]\na = 1\na = 2\n[t]\na = 3\n")
        assertEquals(listOf("2", "3"), cfg.entries.map { it.value })
        assertEquals("[s]\na = 1\na = 9\n[t]\na = 3\n", cfg.set("s", "a", "9")!!.text)
    }

    @Test
    fun `checks a value against its description`() {
        fun entry(type: String, note: String = "#") = CfgFile.parse("# Setting type: $type\n$note\na = 1").entries.single()
        val range = "# Acceptable value range: From 0.5 to 10"
        assertNull(entry("Single", range).problemWith("0.5"))
        assertEquals("Use a number from 0.5 to 10.", entry("Single", range).problemWith("11"))
        assertEquals("Use a number, with a point for decimals.", entry("Single").problemWith("1,5"))
        assertEquals("Use a whole number.", entry("Int32").problemWith("1.5"))
        assertEquals("Use true or false.", entry("Boolean").problemWith("yes"))
        assertEquals("Use one of: Auto, None.", entry("Kind", "# Acceptable values: Auto, None").problemWith("auto"))
        assertEquals("Use a single line.", entry("String").problemWith("a\nb"))
        assertNull(entry("String").problemWith("anything, at = all"))
    }

    @Test
    fun `any text comes back as it was, and a change is read back`() {
        val random = Random(11)
        val pieces = listOf("\r\n", "\n", "\r", " ", "=", "[", "]", "#", "## d", "a", "b", "\uFEFF", "é", "\t", "# Setting type: Int32", "[s]\n", "a = 1\n")
        repeat(10_000) {
            val text = (0..random.nextInt(14)).joinToString("") { pieces.random(random) }
            val cfg = CfgFile.parse(text)
            assertEquals(text, cfg.text)
            for (entry in cfg.entries) {
                val changed = cfg.set(entry.section, entry.key, "new=[value]#")!!
                val expected = cfg.entries.map { if (it.section == entry.section && it.key == entry.key) it.copy(value = "new=[value]#") else it }
                assertEquals(expected, CfgFile.parse(changed.text).entries, text)
            }
        }
    }
}

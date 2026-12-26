package dev.catopanel.core.cfg

import dev.catopanel.core.files.BOM
import dev.catopanel.core.files.TextLine
import dev.catopanel.core.files.joinLines
import dev.catopanel.core.files.splitLines

/** What the comments above a setting say about it. BepInEx writes them; hand-made settings have none. */
data class CfgEntry(
    val section: String,
    val key: String,
    val value: String,
    val description: String,
    val type: String?,
    val default: String?,
    val options: List<String>,
    /** Several of [options] at once, separated by commas. */
    val several: Boolean,
    val min: String?,
    val max: String?,
)

/**
 * A BepInEx config file, read the way BepInEx reads it: `#` lines are comments, everything after the first `=`
 * is the value, and a key that is repeated in its section counts the last time.
 * Setting a value changes that value's characters and nothing else.
 */
class CfgFile private constructor(private val bom: String, private val lines: List<TextLine>) {
    private class Place(val line: Int, val entry: CfgEntry)

    private val places: Map<Pair<String, String>, Place> = LinkedHashMap<Pair<String, String>, Place>().apply {
        var section = ""
        val notes = mutableListOf<String>()
        lines.forEachIndexed { index, line ->
            val text = line.text.trim()
            when {
                text.startsWith("#") -> notes += text
                text.startsWith("[") && text.endsWith("]") -> {
                    section = text.substring(1, text.length - 1)
                    notes.clear()
                }
                '=' in text -> {
                    val key = text.substringBefore('=').trim()
                    put(section to key, Place(index, entry(section, key, text.substringAfter('=').trim(), notes)))
                    notes.clear()
                }
                else -> notes.clear()
            }
        }
    }

    val entries: List<CfgEntry> get() = places.values.map { it.entry }
    val text: String get() = bom + joinLines(lines)

    /** Null if there is no such setting. */
    fun set(section: String, key: String, value: String): CfgFile? {
        val place = places[section to key] ?: return null
        val new = value.trim()
        require(new.none { it == '\n' || it == '\r' })
        if (new == place.entry.value) return this
        val line = lines[place.line]
        val head = line.text.substringBefore('=') + "="
        val tail = line.text.substring(head.length)
        val old = tail.trim()
        val changed = if (old.isEmpty()) head + tail.ifEmpty { " " } + new else tail.indexOf(old).let { head + tail.substring(0, it) + new + tail.substring(it + old.length) }
        return CfgFile(bom, lines.toMutableList().also { it[place.line] = line.copy(text = changed) })
    }

    companion object {
        private const val OPTIONS = "# Acceptable values: "
        private const val SEVERAL = "# Multiple values can be set at the same time"
        private val RANGE = Regex("# Acceptable value range: From (\\S+) to (\\S+)")

        fun parse(text: String): CfgFile {
            val bom = if (text.startsWith(BOM)) BOM.toString() else ""
            return CfgFile(bom, splitLines(text.removePrefix(bom)))
        }

        private fun entry(section: String, key: String, value: String, notes: List<String>): CfgEntry {
            fun after(start: String) = notes.lastOrNull { it.startsWith(start) }?.removePrefix(start)?.trim()
            val range = notes.firstNotNullOfOrNull { RANGE.matchEntire(it) }?.destructured
            return CfgEntry(
                section, key, value,
                notes.filter { it.startsWith("##") }.joinToString("\n") { it.removePrefix("##").trim() }.trim(),
                after("# Setting type:"), after("# Default value:"),
                after(OPTIONS.trim())?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
                notes.any { it.startsWith(SEVERAL) },
                range?.component1(), range?.component2(),
            )
        }
    }
}

private val WHOLE = setOf("Byte", "SByte", "Int16", "UInt16", "Int32", "UInt32", "Int64", "UInt64")
private val FRACTION = setOf("Single", "Double", "Decimal")

/** Why [value] does not fit what the comments say, or null. BepInEx would quietly use the default instead. */
fun CfgEntry.problemWith(value: String): String? {
    val new = value.trim()
    if (new.any { it.isISOControl() }) return "Use a single line."
    if (type == "Boolean") return if (new.lowercase() in setOf("true", "false")) null else "Use true or false."
    if (options.isNotEmpty()) {
        val given = if (several) new.split(',').map { it.trim() } else listOf(new)
        return if (given.all { it in options }) null else "Use ${if (several) "any" else "one"} of: ${options.joinToString()}."
    }
    if (type !in WHOLE && type !in FRACTION) return null
    val number = new.toBigDecimalOrNull() ?: return "Use a number, with a point for decimals."
    if (type in WHOLE && number.stripTrailingZeros().scale() > 0) return "Use a whole number."
    val low = min?.toBigDecimalOrNull()
    val high = max?.toBigDecimalOrNull()
    return if (low != null && number < low || high != null && number > high) "Use a number from $min to $max." else null
}

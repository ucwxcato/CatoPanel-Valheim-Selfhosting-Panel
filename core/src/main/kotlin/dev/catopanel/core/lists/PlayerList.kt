package dev.catopanel.core.lists

import dev.catopanel.core.files.BOM
import dev.catopanel.core.files.TextLine
import dev.catopanel.core.files.joinLines
import dev.catopanel.core.files.splitLines
import dev.catopanel.core.files.usualEnding

enum class ListKind(val fileName: String) {
    ADMIN("adminlist.txt"),
    PERMITTED("permittedlist.txt"),
    BANNED("bannedlist.txt"),
}

enum class IdProblem(val blocks: Boolean) {
    EMPTY(true),

    /** A comment, or more than one line. */
    NOT_ONE_ENTRY(true),
    WRONG_CASE(true),
    BAD_NUMBER(true),

    /** Works, but only without a prefix in the file. The game writes this form itself. */
    BARE_STEAM(false),
    UNKNOWN_PLATFORM(false),

    /** Such as a name. The game writes one when `ban` finds nobody, and it then blocks nobody. */
    NOT_AN_ID(false),
}

data class IdCheck(val id: String, val problem: IdProblem? = null, val suggestion: String? = null)

private val PREFIXES = listOf("Steam", "Xbox", "V")
private val STEAM_NUMBER = Regex("[0-9]{17}")
private val PREFIXED = Regex("([A-Za-z0-9]+)_(\\S+)")

/** Looks at an ID as someone typed it. The game compares entries exactly, so spaces around it are dropped. */
fun checkId(typed: String): IdCheck {
    val id = typed.trim { it.isWhitespace() || it == BOM }
    if (id.isEmpty()) return IdCheck(id, IdProblem.EMPTY)
    if (id.startsWith("//") || id.any { it.isISOControl() } || id.length > MAX_ID) return IdCheck(id.take(MAX_ID), IdProblem.NOT_ONE_ENTRY)
    if (STEAM_NUMBER.matches(id)) return IdCheck(id, IdProblem.BARE_STEAM, "Steam_$id")
    val (prefix, value) = PREFIXED.matchEntire(id)?.destructured ?: return IdCheck(id, IdProblem.NOT_AN_ID)
    val known = PREFIXES.firstOrNull { it.equals(prefix, ignoreCase = true) } ?: return IdCheck(id, IdProblem.UNKNOWN_PLATFORM)
    val valid = when (known) {
        "Steam" -> STEAM_NUMBER.matches(value)
        "Xbox" -> value.all { it in '0'..'9' }
        else -> true
    }
    return when {
        !valid -> IdCheck(id, IdProblem.BAD_NUMBER)
        known != prefix -> IdCheck(id, IdProblem.WRONG_CASE, "${known}_$value")
        else -> IdCheck(id)
    }
}

private const val MAX_ID = 128

/** The same for both forms of one Steam player. */
fun playerKey(id: String): String = if (STEAM_NUMBER.matches(id)) "Steam_$id" else id

/**
 * @property spaced the file has spaces around the ID, so the game never matches it
 * @property duplicate the same player is already further up
 */
data class ListEntry(val id: String, val problem: IdProblem?, val spaced: Boolean, val duplicate: Boolean)

/** One of the game's list files. Everything that is not touched stays as it is, byte for byte. */
class PlayerList private constructor(private val bom: String, private val lines: List<TextLine>) {
    val entries: List<ListEntry> = buildList {
        val seen = HashSet<String>()
        for (line in lines) {
            val id = idOf(line) ?: continue
            add(ListEntry(id, checkId(id).problem, line.text != id, !seen.add(playerKey(id))))
        }
    }
    val players: Set<String> get() = entries.mapTo(LinkedHashSet()) { playerKey(it.id) }

    val text: String get() = bom + joinLines(lines)

    /** Adds one at the end. Unchanged if the player is there already. */
    fun add(typed: String): PlayerList {
        val id = checkId(typed).also { require(it.problem?.blocks != true) }.id
        // An entry with spaces around it does not count, since the game does not see it either.
        if (entries.any { !it.spaced && playerKey(it.id) == playerKey(id) }) return this
        val ending = usualEnding(lines)
        val ended = lines.mapIndexed { index, line -> if (index == lines.lastIndex && line.ending.isEmpty()) line.copy(ending = ending) else line }
        return PlayerList(bom, ended + TextLine(id, ending))
    }

    /** Takes out every form of this player, so that nobody stays banned under the other one. */
    fun remove(id: String): PlayerList = PlayerList(bom, lines.filterNot { line -> idOf(line)?.let { playerKey(it) == playerKey(id) } == true })

    companion object {
        fun parse(text: String): PlayerList {
            val bom = if (text.startsWith(BOM)) BOM.toString() else ""
            return PlayerList(bom, splitLines(text.removePrefix(bom)))
        }

        private fun idOf(line: TextLine): String? = line.text.trim().takeUnless { it.isEmpty() || it.startsWith("//") }
    }
}

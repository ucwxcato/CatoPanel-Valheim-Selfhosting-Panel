package dev.catopanel.core.lists

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import kotlin.random.Random

private const val A = "76561190000000001"
private const val B = "76561190000000002"

class PlayerListTest {
    @Test
    fun `knows good IDs from bad ones`() {
        val expected = mapOf(
            "Steam_$A" to null, "Xbox_2533274790000000" to null, "V_abc-DEF1" to null,
            A to IdProblem.BARE_STEAM, "PSN_someone" to IdProblem.UNKNOWN_PLATFORM,
            "steam_$A" to IdProblem.WRONG_CASE, "v_abc" to IdProblem.WRONG_CASE,
            "Steam_123" to IdProblem.BAD_NUMBER, "Xbox_12x" to IdProblem.BAD_NUMBER,
            "astrid" to IdProblem.NOT_AN_ID, "Astrid the Bold" to IdProblem.NOT_AN_ID,
            "  " to IdProblem.EMPTY, "// Steam_$A" to IdProblem.NOT_ONE_ENTRY, "Steam_$A\nSteam_$B" to IdProblem.NOT_ONE_ENTRY,
        )
        assertEquals(expected, expected.mapValues { checkId(it.key).problem })
        assertEquals("Steam_$A", checkId(" Steam_$A\t").id)
        assertEquals(listOf("Steam_$A", "Steam_$A"), listOf(A, "steam_$A").map { checkId(it).suggestion })
    }

    @Test
    fun `changing one player changes one line`() {
        val text = "\uFEFF// List banned players ID  ONE per line\r\n\r\nSteam_$A\r\nwhat is this?\n  V_x  \nlast"
        val list = PlayerList.parse(text)
        assertEquals(listOf("Steam_$A", "what is this?", "V_x", "last"), list.entries.map { it.id })
        assertEquals(listOf("V_x"), list.entries.filter { it.spaced }.map { it.id })
        assertEquals("$text\r\nSteam_$B\r\n", list.add("Steam_$B").text) // Most lines end this way.
        assertEquals(text.replace("Steam_$A\r\n", ""), list.remove("Steam_$A").text)
        assertEquals(text, list.add("last").text)
        assertEquals("Steam_$A\n", PlayerList.parse("").add("Steam_$A").text)
    }

    @Test
    fun `both forms of a Steam ID are one player`() {
        val list = PlayerList.parse("$A\nV_x\nSteam_$A\n")
        assertEquals(listOf(false, false, true), list.entries.map { it.duplicate })
        assertEquals("V_x\n", list.remove("Steam_$A").text)
        assertEquals("V_x\n", list.remove(A).text)
        assertEquals(setOf("Steam_$A", "V_x"), list.players)
        assertEquals("$A\n", PlayerList.parse("$A\n").add("Steam_$A").text)
    }

    @Test
    fun `an entry the game cannot match does not stop the player from being added`() {
        assertEquals("Steam_$A \nSteam_$A\n", PlayerList.parse("Steam_$A \n").add("Steam_$A").text)
    }

    @Test
    fun `an ID cannot bring in more lines`() {
        for (bad in listOf("Steam_$A\n$B", "V_x\r", "//x", "")) if (checkId(bad).problem?.blocks == true) assertThrows(IllegalArgumentException::class.java) { PlayerList.parse("").add(bad) }
        assertFalse('\r' in PlayerList.parse("").add("V_x\r").text)
    }

    @Test
    fun `any text comes back as it was`() {
        val random = Random(7)
        val pieces = listOf("\r\n", "\n", "\r", " ", "\t", "//", "Steam_$A", A, "V_", "\uFEFF", "é", "\u0085", "\u2028", "x")
        repeat(5_000) {
            val text = (0..random.nextInt(12)).joinToString("") { pieces.random(random) }
            val list = PlayerList.parse(text)
            assertEquals(text, list.text)
            val added = list.add("Steam_$B")
            assertEquals(list.entries.map { it.id } + "Steam_$B", added.entries.map { it.id }, text)
            assertFalse("Steam_$A" in list.remove(A).players)
        }
    }
}

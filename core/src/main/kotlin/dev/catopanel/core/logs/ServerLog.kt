package dev.catopanel.core.logs

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId

data class Player(val name: String, val since: Long)

/** [players] is null when it is unclear who left. The count is still right then. */
data class PlayersOnline(val count: Int, val players: List<Player>?)

/** What the console of the current run has shown so far. */
data class LogFacts(
    /** When the current run's first line was read. Null before any run was seen. */
    val runSeenAt: Long? = null,
    val worldReady: Boolean = false,
    val networkReady: Boolean = false,
    val gameVersion: String? = null,
    val joinCode: String? = null,
    val bepInExVersion: String? = null,
    /** Crossplay cannot work without a system library that is missing. */
    val crossplayLibraryMissing: Boolean = false,
    /** The game did not understand a value it was started with. It only says so here and goes on without it. */
    val settingRefused: Boolean = false,
    val lastSaveAt: Long? = null,
    val shuttingDown: Boolean = false,
    val online: PlayersOnline = PlayersOnline(0, emptyList()),
) {
    /** Either line alone can come 20 seconds early on a new world. */
    val ready: Boolean get() = worldReady && networkReady
}

/**
 * Reads the game's own log lines. Every pattern comes from `contracts/fixtures/logs`.
 * Mods and player names can print anything, so a match may only change what is shown, never what is done.
 */
class ServerLog(private val zone: ZoneId) {
    private class Connection(val id: String) { var admitted = false }

    private val connections = ArrayList<Connection>()
    private val sessions = LinkedHashMap<Long, Player>()

    /** Admissions that could belong to more than one waiting connection. */
    private var floating = 0

    /** PlayFab connections that ended without saying which one. */
    private var lost = 0

    var facts = LogFacts()
        private set

    /** Returns the time printed in the line, if any. */
    fun line(raw: String, readAt: Long): Long? {
        val text = ConsoleText.withoutColour(raw)
        if (text.startsWith(RUN_START)) {
            connections.clear()
            sessions.clear()
            floating = 0
            lost = 0
            facts = LogFacts(runSeenAt = readAt)
            return null
        }
        if (CROSSPLAY_LIBRARY in text && "DllNotFoundException" in text) facts = facts.copy(crossplayLibraryMissing = true)
        PACK.find(text)?.let { facts = facts.copy(bepInExVersion = it.groupValues[1]) }

        val stamped = STAMP.matchEntire(text) ?: return null
        val at = time(stamped) ?: return null
        game(stamped.groupValues[7], at)
        return at
    }

    private fun game(text: String, at: Long) {
        when {
            text == "Game server connected" -> facts = facts.copy(worldReady = true)
            text == "Opened Steam server" || text == "Opened PlayFab server" -> facts = facts.copy(networkReady = true)
            text == "Shutting down" -> {
                connections.clear()
                sessions.clear()
                floating = 0
                lost = 0
                facts = facts.copy(shuttingDown = true, joinCode = null)
                players()
            }
            text.startsWith("Could not parse ") -> facts = facts.copy(settingRefused = true)
            text.startsWith("World save (5/5) done") -> facts = facts.copy(lastSaveAt = at)
            text == "Server: New peer connected,sending global keys" -> admitted()
            text.startsWith("Player connection lost server ") -> playFabLost()
            else -> named(text, at)
        }
    }

    private fun named(text: String, at: Long) {
        VERSION.find(text)?.let { facts = facts.copy(gameVersion = it.groupValues[1]) }
        JOIN_CODE.find(text)?.let { facts = facts.copy(joinCode = it.groupValues[1]) }
        HANDSHAKE.matchEntire(text)?.let { match ->
            val id = match.groupValues[1]
            if (connections.removeAll { it.id == id } && lost > 0) lost--
            connections += Connection(id)
            players()
        }
        CLOSED.matchEntire(text)?.let { match ->
            connections.removeAll { it.id == match.groupValues[1] }
            players()
        }
        CHARACTER.matchEntire(text)?.let { match ->
            val session = match.groupValues[2].toLongOrNull() ?: return
            // 0:0 is a death. The same session again is a respawn.
            if (session != 0L && session !in sessions) {
                sessions[session] = Player(match.groupValues[1], at)
                players()
            }
        }
        OWNER_GONE.matchEntire(text)?.let { match ->
            if (sessions.remove(match.groupValues[1].toLongOrNull() ?: return) != null) players()
        }
    }

    private fun admitted() {
        val waiting = connections.filter { !it.admitted }
        if (waiting.size == 1) waiting.single().admitted = true else floating++
        players()
    }

    private fun playFabLost() {
        val open = connections.filter { it.id.startsWith("playfab/") }
        if (open.size - lost == 1) {
            connections.removeAll(open.toSet())
            lost = 0
        } else if (open.size > lost) lost++
        players()
    }

    private fun players() {
        val waiting = connections.filter { !it.admitted }
        // As many admissions as waiting connections: then it is clear that all of them are in.
        if (floating >= waiting.size) {
            waiting.forEach { it.admitted = true }
            floating = 0
        }
        val count = (connections.count { it.admitted } + floating - lost).coerceAtLeast(0)
        if (count == 0) sessions.clear()
        if (sessions.size > count) {
            // Someone came back under the same name, and the log never said that their old session ended.
            val newest = sessions.entries.groupBy { it.value.name }.values.map { it.last().key }.toSet()
            if (newest.size == count) sessions.keys.retainAll(newest)
        }
        facts = facts.copy(online = PlayersOnline(count, sessions.values.toList().takeIf { it.size <= count }))
    }

    private fun time(stamp: MatchResult): Long? {
        val (month, day, year, hour, minute, second) = stamp.groupValues.subList(1, 7).map(String::toInt)
        return try {
            LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            null
        }
    }

    private operator fun <T> List<T>.component6() = this[5]

    private companion object {
        const val RUN_START = "[UnityMemory] Configuration Parameters"
        const val CROSSPLAY_LIBRARY = "libParty"
        val STAMP = Regex("""(\d\d)/(\d\d)/(\d{4}) (\d\d):(\d\d):(\d\d): (.*)""")
        val PACK = Regex("""^\[Message: +BepInEx] User is running BepInExPack Valheim version (\d+(?:\.\d+)*)$""")
        val VERSION = Regex("""^Valheim version: \S*?(\d+\.\d+\.\d+)""")
        val JOIN_CODE = Regex("""^Session ".*" (?:registered )?with join code (\d+)""")
        val HANDSHAKE = Regex("""Got handshake from client (\S+)""")
        val CLOSED = Regex(""" *Closing socket (\S+)""")
        val CHARACTER = Regex("""Got character ZDOID from (.*) : (-?\d+):\d+""")
        val OWNER_GONE = Regex("""Destroying abandoned non persistent zdo -?\d+:\d+ owner (-?\d+)""")
    }
}

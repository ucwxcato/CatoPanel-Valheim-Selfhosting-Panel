package dev.catopanel.daemon.servers

import dev.catopanel.core.logs.ConsoleText
import dev.catopanel.core.logs.LogLevel
import dev.catopanel.host.logs.LogFile
import dev.catopanel.host.logs.LogPosition
import dev.catopanel.host.logs.RawLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime

@Serializable
data class ConsoleLine(val cursor: String, val at: Long, val source: String, val level: LogLevel, val text: String)

/** [note] counts the panel's own messages after a line of the file. They have no place in the file themselves. */
data class Cursor(val position: LogPosition, val note: Int = 0) : Comparable<Cursor> {
    override fun compareTo(other: Cursor) = compareValuesBy(this, other, { it.position }, { it.note })
    override fun toString() = if (note == 0) "$position" else "$position.$note"

    companion object {
        private val FORM = Regex("""(\d{1,18}):(\d{1,18})(?:\.(\d{1,9}))?""")
        fun parse(text: String): Cursor? = FORM.matchEntire(text)?.destructured?.let { (generation, offset, note) ->
            Cursor(LogPosition(generation.toLong(), offset.toLong()), note.toIntOrNull() ?: 0)
        }
    }
}

/** [gap]: lines are missing before the first one. */
class Slice(val lines: List<ConsoleLine>, val gap: Boolean)

/**
 * The last lines of one log. Every viewer reads from this one buffer at their own pace, so a slow browser costs
 * no memory and holds nobody up: it finds out that it missed lines.
 */
class ConsoleLog(private val path: Path, private val source: String, rotateAt: Long, keep: Int, private val onLine: (String, Long) -> Long?) {
    private class Entry(val cursor: Cursor, val line: ConsoleLine)

    private val file = LogFile(path, rotateAt, keep)
    private val entries = ArrayDeque<Entry>()
    private var size = 0
    private var dropped: Cursor? = null
    private var last = Cursor(file.position)
    private val counter = MutableStateFlow(0L)

    /** Changes whenever there is something new to read. */
    val changes: StateFlow<Long> get() = counter
    val position: LogPosition @Synchronized get() = file.position

    @Synchronized fun prepare() = file.prepare()

    /** Reads what an earlier run of the panel left. The line's own time is the best guess for when it was written. */
    @Synchronized
    fun load(now: Long) {
        var at = if (path.exists()) path.getLastModifiedTime().toMillis() else now
        fun old(line: RawLine) {
            val text = ConsoleText.clean(line.bytes)
            at = onLine(text, now) ?: at
            add(Cursor(line.position), at, source, text)
        }
        file.previous(::old)
        while (true) file.read().ifEmpty { break }.forEach(::old)
        counter.value++
    }

    @Synchronized
    fun poll(now: Long) {
        var any = false
        // Limited, so one server that floods its log cannot keep the others waiting.
        for (round in 1..8) {
            val lines = file.read()
            if (lines.isEmpty()) break
            lines.forEach { add(it, now) }
            any = true
        }
        if (file.isFull) {
            file.rotate().forEach { add(it, now) }
            note("The log file was full, so a new one was started.", now)
        }
        if (any) counter.value++
    }

    /** Adds a message of the panel itself. */
    @Synchronized
    fun note(text: String, now: Long) {
        add(last.copy(note = last.note + 1), now, "panel", text)
        counter.value++
    }

    private fun add(line: RawLine, now: Long) {
        val text = ConsoleText.clean(line.bytes)
        val _ = onLine(text, now)
        add(Cursor(line.position), now, source, text)
    }

    private fun add(cursor: Cursor, at: Long, source: String, text: String) {
        last = cursor
        entries += Entry(cursor, ConsoleLine(cursor.toString(), at, source, ConsoleText.level(text), text))
        size += text.length
        while (entries.size > MAX_LINES || size > MAX_CHARS) {
            val old = entries.removeFirst()
            size -= old.line.text.length
            dropped = old.cursor
        }
    }

    /** The lines after [cursor], or from the start of the buffer. */
    @Synchronized
    fun after(cursor: Cursor?, max: Int = Int.MAX_VALUE): Slice {
        if (cursor == null) return Slice(entries.take(max).map { it.line }, false)
        // A cursor from the future belongs to a log that is gone.
        val unknown = cursor.position > file.position
        val missed = unknown || dropped.let { it != null && cursor < it }
        val from = if (missed) 0 else entries.binarySearch { it.cursor.compareTo(cursor) }.let { if (it >= 0) it + 1 else -it - 1 }
        return Slice(entries.subList(from, minOf(entries.size.toLong(), from + max.toLong()).toInt()).map { it.line }, missed)
    }

    /** Lines that start at [position] or later. */
    @Synchronized
    fun from(position: LogPosition): List<String> = entries.filter { it.cursor.position >= position }.map { it.line.text }

    companion object {
        const val MAX_LINES = 2_000
        private const val MAX_CHARS = 4 * 1024 * 1024
    }
}

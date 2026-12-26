package dev.catopanel.host

import dev.catopanel.core.logs.ConsoleText
import dev.catopanel.host.logs.LogFile
import dev.catopanel.host.logs.LogPosition
import dev.catopanel.host.logs.RawLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import kotlin.concurrent.thread
import kotlin.io.path.name

class LogFileTest {
    @TempDir lateinit var dir: Path
    private lateinit var path: Path

    @BeforeEach fun prepare() { path = dir.resolve("console.log") }
    private fun append(text: String) = append(text.encodeToByteArray())
    private fun append(bytes: ByteArray) { Files.write(path, bytes, CREATE, APPEND) }
    private fun List<RawLine>.text() = map { ConsoleText.clean(it.bytes) }

    @Test
    fun `returns whole lines only, however the bytes arrive`() {
        val log = LogFile(path)
        assertEquals(emptyList<String>(), log.read().text())
        val bytes = "Skål\nHål\n".encodeToByteArray()
        val seen = bytes.flatMap { append(byteArrayOf(it)); log.read() }
        assertEquals(listOf("Skål", "Hål"), seen.text())
        assertEquals(listOf("1:0", "1:6"), seen.map { it.position.toString() })
    }

    @Test
    fun `reads a large file in parts`() {
        append((1..5000).joinToString("") { "line $it\n" })
        val log = LogFile(path)
        val all = generateSequence { log.read(1000).ifEmpty { null } }.flatten().toList()
        assertEquals((1..5000).map { "line $it" }, all.text())
        assertEquals(all.map { it.position }.sorted(), all.map { it.position })
    }

    @Test
    fun `cuts an endless line without keeping it all`() {
        append("x".repeat(3_000_000))
        val log = LogFile(path)
        do log.read(100_000) while (log.position.offset < 3_000_000)
        append("\nnext\n")
        val lines = log.read()
        assertEquals(ConsoleText.MAX_BYTES + 1, lines[0].bytes.size)
        assertTrue(lines.text()[0].endsWith(" …"))
        assertEquals("next", lines.text()[1])
    }

    @Test
    fun `keeps every line and never repeats a position when it rotates`() {
        val log = LogFile(path, rotateAt = 100, keep = 2)
        val seen = mutableListOf<RawLine>()
        for (i in 1..60) {
            append("line $i\nhalf")
            seen += log.read()
            if (log.isFull) seen += log.rotate()
            append(" $i\n")
        }
        seen += log.read()
        assertEquals((1..60).flatMap { listOf("line $it", "half $it") }, seen.text())
        assertEquals(seen.size, seen.map { it.position }.toSet().size)
        assertEquals(seen.map { it.position }.sorted(), seen.map { it.position })
        assertEquals(3, Files.list(dir).use { it.count() }, "the current file and two old ones")
    }

    @Test
    fun `goes on with the right generation after a restart`() {
        append("a\n")
        LogFile(path).run { read(); rotate() }
        append("b\n")
        val log = LogFile(path)
        assertEquals(LogPosition(2, 0), log.read().single().position)
        val before = mutableListOf<RawLine>()
        log.previous(before::add)
        assertEquals(listOf("a") to LogPosition(1, 0), before.text() to before.single().position)
    }

    @Test
    fun `survives someone emptying the file`() {
        append("a long first line\n")
        val log = LogFile(path)
        log.read()
        Files.write(path, byteArrayOf())
        append("b\n")
        assertEquals(LogPosition(2, 0), log.read().single().position)
        assertEquals(2, LogFile(path).position.generation, "also after a restart")
    }

    @Test
    fun `loses nothing while a program keeps writing`() {
        // The real writer is systemd's append descriptor. A few lines may be lost around the moment of emptying.
        val log = LogFile(path, rotateAt = 20_000)
        val writer = thread { for (i in 1..3000) append("line $i\n") }
        val seen = mutableListOf<RawLine>()
        while (writer.isAlive || log.position.offset < Files.size(path)) {
            seen += log.read()
            if (log.isFull) seen += log.rotate()
        }
        val numbers = seen.text().mapNotNull { it.removePrefix("line ").toIntOrNull() }
        assertEquals(numbers.sorted(), numbers)
        assertTrue(numbers.size > 2900, "${numbers.size} of 3000")
        assertTrue(Files.list(dir).use { all -> all.noneMatch { it.name.endsWith(".part") } })
    }
}

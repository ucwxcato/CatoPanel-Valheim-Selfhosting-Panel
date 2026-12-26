package dev.catopanel.host.logs

import dev.catopanel.core.logs.ConsoleText
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.name

/** Where a line starts. Rotating the file starts a new generation. */
data class LogPosition(val generation: Long, val offset: Long) : Comparable<LogPosition> {
    override fun compareTo(other: LogPosition) = compareValuesBy(this, other, { it.generation }, { it.offset })
    override fun toString() = "$generation:$offset"
}

class RawLine(val position: LogPosition, val bytes: ByteArray)

/**
 * A log that systemd appends to and the panel reads and rotates. Full files are kept as `<name>.<generation>`,
 * so the names alone say which generation the current one is, also after the panel restarts. Not thread-safe.
 */
class LogFile(private val file: Path, private val rotateAt: Long = 50L * 1024 * 1024, private val keep: Int = 5) {
    private var generation = (rotations().keys.maxOrNull() ?: 0) + 1
    private var offset = 0L
    private val partial = ByteArrayOutputStream()
    private var partialFrom = LogPosition(generation, 0)

    val position get() = LogPosition(generation, offset)

    /** Creates the file first, because systemd would create it as root and the panel could not rotate it. */
    fun prepare() {
        Files.createDirectories(file.parent)
        if (!file.exists()) Files.createFile(file)
    }

    private fun rotations(): Map<Long, Path> {
        if (!file.parent.exists()) return emptyMap()
        val prefix = "${file.name}."
        return Files.newDirectoryStream(file.parent).use { all ->
            all.mapNotNull { path -> path.name.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toLongOrNull()?.let { it to path } }.toMap()
        }
    }

    /** The next complete lines, at most about [maxBytes] of them. Empty when there is nothing new. */
    fun read(maxBytes: Int = 1024 * 1024): List<RawLine> {
        if (!file.exists()) return emptyList()
        val size = file.fileSize()
        if (size < offset) {
            // Someone else emptied it. An empty rotation keeps positions from being used twice.
            Files.createFile(rotated(generation))
            next()
        }
        if (size == offset) return emptyList()
        return FileChannel.open(file, READ).use { read(it, maxBytes) }
    }

    private fun read(channel: FileChannel, maxBytes: Int): List<RawLine> {
        val buffer = ByteBuffer.allocate(maxBytes)
        while (buffer.hasRemaining()) if (channel.read(buffer, offset + buffer.position()) <= 0) break
        val bytes = buffer.array()
        val end = buffer.position()
        val lines = ArrayList<RawLine>()
        var from = 0
        for (i in 0 until end) if (bytes[i] == '\n'.code.toByte()) {
            hold(bytes, from, i)
            lines += RawLine(partialFrom, partial.toByteArray())
            partial.reset()
            from = i + 1
            partialFrom = LogPosition(generation, offset + from)
        }
        hold(bytes, from, end)
        offset += end
        return lines
    }

    /** One byte over the limit is enough to show that the line was cut. */
    private fun hold(bytes: ByteArray, from: Int, to: Int) =
        partial.write(bytes, from, minOf(to - from, ConsoleText.MAX_BYTES + 1 - partial.size()).coerceAtLeast(0))

    val isFull get() = file.exists() && file.fileSize() >= rotateAt

    /** Copies the file away and empties it, because the game keeps it open. Returns lines written meanwhile. */
    fun rotate(): List<RawLine> {
        val part = file.resolveSibling("${file.name}.part")
        val lines = ArrayList<RawLine>()
        FileChannel.open(file, READ, WRITE).use { source ->
            FileChannel.open(part, CREATE, TRUNCATE_EXISTING, WRITE).use { target ->
                var copied = 0L
                while (copied < source.size()) {
                    val moved = source.transferTo(copied, source.size() - copied, target)
                    if (moved <= 0) throw IOException("The log could not be copied.")
                    copied += moved
                    while (offset < copied) lines += read(source, minOf(copied - offset, 1024 * 1024).toInt())
                }
                // Lines that arrive between the check above and here are lost. That is what a rotation marker tells.
                source.truncate(0)
                target.force(true)
            }
        }
        Files.move(part, rotated(generation), ATOMIC_MOVE)
        next()
        val old = rotations().toSortedMap()
        old.keys.take((old.size - keep).coerceAtLeast(0)).forEach { Files.deleteIfExists(old.getValue(it)) }
        return lines
    }

    /** All lines of the newest finished rotation, for a run that began there. */
    fun previous(handle: (RawLine) -> Unit) {
        val path = rotations()[generation - 1] ?: return
        val old = LogFile(path, Long.MAX_VALUE, keep).also { it.generation = generation - 1; it.partialFrom = LogPosition(generation - 1, 0) }
        while (true) old.read().ifEmpty { return }.forEach(handle)
    }

    private fun rotated(number: Long) = file.resolveSibling("${file.name}.$number")

    private fun next() {
        generation++
        offset = 0
        if (partial.size() == 0) partialFrom = LogPosition(generation, 0)
    }
}

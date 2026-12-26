package dev.catopanel.host.mods

import dev.catopanel.core.mods.ArchiveCheck
import dev.catopanel.core.mods.ArchiveEntry
import dev.catopanel.core.mods.ArchiveLimits
import dev.catopanel.core.mods.EntryKind
import dev.catopanel.core.mods.checkArchive
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest

data class PlacedFile(val path: String, val sha256: String, val size: Long)

/** An archive that passed every check in [checkArchive]. Nothing has been extracted yet. */
class ZipArchive private constructor(private val zip: ZipFile, private val entries: List<ZipArchiveEntry>, private val index: Map<String, Int>, private val limits: ArchiveLimits) : AutoCloseable {
    val files: Set<String> get() = index.keys

    fun read(name: String, maxBytes: Int): ByteArray = guarded {
        zip.getInputStream(entry(name)).use { it.readNBytes(maxBytes + 1) }.also { if (it.size > maxBytes) throw ModProblem("\"$name\" is too large.") }
    }

    /** Writes the files under their new names into [folder], which must be empty and out of the game's reach. */
    fun extract(targets: Map<String, String>, folder: Path): List<PlacedFile> = guarded {
        var left = limits.expandedBytes
        targets.map { (name, target) ->
            val file = folder.resolve(target).normalize()
            check(file.startsWith(folder) && file != folder)
            Files.createDirectories(file.parent)
            val hash = MessageDigest.getInstance("SHA-256")
            // Its stated size may be a lie, so stop one byte after it.
            val stated = entry(name).size
            val written = DigestInputStream(zip.getInputStream(entry(name)), hash).use { content ->
                Files.newOutputStream(file).use { out -> copy(content, out, stated + 1) }
            }
            left -= written
            if (written != stated || left < 0) throw ModProblem("The archive is damaged: \"$name\" is not as large as it says.")
            PlacedFile(target, hash.digest().hex(), written)
        }
    }

    private fun copy(from: java.io.InputStream, to: java.io.OutputStream, limit: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (total < limit) {
            val read = from.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
            if (read < 0) break
            to.write(buffer, 0, read)
            total += read
        }
        return total
    }

    private fun entry(name: String) = entries[index.getValue(name)]

    override fun close() = zip.close()

    companion object {
        fun open(file: Path, limits: ArchiveLimits = ArchiveLimits()): ZipArchive = guarded {
            if (Files.size(file) > limits.archiveBytes) throw ModProblem("The archive is larger than ${limits.archiveBytes / (1024 * 1024)} MB.")
            val zip = ZipFile.builder().setPath(file).get()
            try {
                val entries = zip.entries.toList()
                val described = entries.map { entry ->
                    val unixType = entry.unixMode and 0xF000
                    val kind = when {
                        entry.isDirectory -> EntryKind.DIRECTORY
                        // 0 means that no type is stated. 0x8000 is an ordinary file.
                        entry.isUnixSymlink || unixType !in setOf(0, 0x8000) || !zip.canReadEntryData(entry) -> EntryKind.OTHER
                        else -> EntryKind.FILE
                    }
                    ArchiveEntry(entry.name, kind, entry.size, entry.compressedSize)
                }
                when (val checked = checkArchive(described, limits)) {
                    is ArchiveCheck.Rejected -> throw ModProblem("The archive was refused. ${checked.reason}")
                    is ArchiveCheck.Ok -> ZipArchive(zip, entries, checked.files, limits)
                }
            } catch (e: Throwable) {
                zip.close()
                throw e
            }
        }

        private fun <T> guarded(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            throw ModProblem("The archive is damaged.").apply { initCause(e) }
        }
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

fun sha256(file: Path): String = Files.newInputStream(file).use { input ->
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        hash.update(buffer, 0, read)
    }
    hash.digest().hex()
}

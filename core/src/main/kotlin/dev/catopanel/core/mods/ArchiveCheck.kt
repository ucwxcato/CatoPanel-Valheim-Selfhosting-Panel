package dev.catopanel.core.mods

enum class EntryKind { FILE, DIRECTORY, OTHER }

/** One entry as the archive describes it. Sizes are claims: count the real bytes when extracting. */
data class ArchiveEntry(val name: String, val kind: EntryKind, val size: Long, val compressedSize: Long)

object ModLimits {
    /** Mods with many new models are this large: balrond_Absolute_Overhaul was 445 MB on 2026-12-26. */
    const val ARCHIVE_BYTES = 600L * 1024 * 1024
}

data class ArchiveLimits(
    val archiveBytes: Long = ModLimits.ARCHIVE_BYTES,
    val expandedBytes: Long = 1024L * 1024 * 1024,
    val entries: Int = 5_000,
    val ratio: Int = 100,
    /** Small files may compress better than [ratio] without being an attack. */
    val ratioFrom: Long = 1024 * 1024,
)

sealed interface ArchiveCheck {
    /** Files only, by their safe relative path, in archive order. The value is the entry's index. */
    data class Ok(val files: Map<String, Int>) : ArchiveCheck
    data class Rejected(val reason: String) : ArchiveCheck
}

private val DRIVE = Regex("^[A-Za-z]:")

/** Looks at every entry before any of them is extracted. One bad entry rejects the whole archive. */
fun checkArchive(entries: List<ArchiveEntry>, limits: ArchiveLimits = ArchiveLimits()): ArchiveCheck {
    fun reject(reason: String) = ArchiveCheck.Rejected(reason)
    if (entries.size > limits.entries) return reject("The archive has more than ${limits.entries} entries.")

    val files = LinkedHashMap<String, Int>()
    val folders = HashSet<String>()
    val seen = HashSet<String>()
    var total = 0L
    entries.forEachIndexed { index, entry ->
        val name = entry.name.replace('\\', '/')
        val path = name.removeSuffix("/")
        val shown = path.filterNot { it.isISOControl() }.take(120)
        if (entry.kind == EntryKind.OTHER) return reject("\"$shown\" is a link or special file.")
        if (path.isEmpty() || path.startsWith("/") || DRIVE.containsMatchIn(path)) return reject("\"$shown\" has an absolute path.")
        val parts = path.split('/')
        if (parts.any { it == ".." || it == "." || it.isEmpty() }) return reject("\"$shown\" points outside the archive.")
        if (path.any { it.isISOControl() } || parts.any { it.encodeToByteArray().size > 255 } || path.length > 1024) return reject("\"$shown\" has an unusable name.")

        val key = path.lowercase()
        if (entry.kind == EntryKind.DIRECTORY || name.endsWith("/")) {
            folders += key
        } else {
            // Two names that differ only in case are one file on some systems and two on others.
            if (!seen.add(key)) return reject("\"$shown\" is in the archive twice.")
            files[path] = index
            if (entry.size < 0) return reject("\"$shown\" does not state its size.")
            total += entry.size
            if (total > limits.expandedBytes) return reject("The archive is too large when unpacked.")
            if (entry.size > limits.ratioFrom && entry.size > entry.compressedSize.coerceAtLeast(1) * limits.ratio) {
                return reject("\"$shown\" is compressed suspiciously well.")
            }
        }
        for (depth in 1 until parts.size) folders += parts.take(depth).joinToString("/").lowercase()
    }
    seen.firstOrNull { it in folders }?.let { return reject("\"${it.take(120)}\" is both a file and a folder.") }
    if (files.isEmpty()) return reject("The archive is empty.")
    return ArchiveCheck.Ok(files)
}

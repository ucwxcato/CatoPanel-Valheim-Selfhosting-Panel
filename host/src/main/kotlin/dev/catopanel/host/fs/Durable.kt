package dev.catopanel.host.fs

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

/** Replaces a file in a folder only the panel can write to. Either the old or the new content is there, never half. */
fun replaceFile(file: Path, content: ByteArray, permissions: String) {
    val temp = file.resolveSibling(".${file.fileName}.${UUID.randomUUID()}")
    val attributes = if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions))) else emptyArray()
    try {
        FileChannel.open(temp, setOf(CREATE_NEW, WRITE), *attributes).use { channel ->
            val buffer = ByteBuffer.wrap(content)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        if (posix) FileChannel.open(file.parent, READ).use { it.force(true) }
    } finally {
        Files.deleteIfExists(temp)
    }
}

/** Only for folders the game cannot reach. */
fun deleteTree(folder: Path) {
    if (!Files.exists(folder)) return
    Files.walk(folder).use { all -> all.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
}

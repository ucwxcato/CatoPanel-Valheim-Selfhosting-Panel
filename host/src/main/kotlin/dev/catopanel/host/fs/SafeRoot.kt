package dev.catopanel.host.fs

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID

/**
 * Opens one folder at a time, each inside the folder opened before, and never through a link. Checking a path
 * first and using it afterwards would leave a moment in which a mod can swap a folder for a link.
 *
 * [staging] is where new files and folders are made, out of the game's reach, before they are renamed into place.
 */
class SafeRoot(private val servers: Path, private val id: String, private val staging: Path) : ServerFiles {
    private fun open(folder: Path): SecureDirectoryStream<Path> {
        val stream = Files.newDirectoryStream(folder)
        return stream as? SecureDirectoryStream<Path> ?: run {
            stream.close()
            throw FileRefused("This system cannot open folders safely.")
        }
    }

    /** Runs [block] in the folder. Null if a folder on the way is missing and [create] is off. */
    private fun <T> inFolder(parts: List<String>, create: Boolean = false, block: (SecureDirectoryStream<Path>) -> T): T? {
        var folder = open(servers)
        try {
            for (part in listOf(id) + parts) {
                val name = Path.of(part)
                val next = try {
                    folder.newDirectoryStream(name, NOFOLLOW_LINKS)
                } catch (_: NoSuchFileException) {
                    if (!create) return null
                    newFolder(folder, name)
                    folder.newDirectoryStream(name, NOFOLLOW_LINKS)
                } catch (_: FileSystemException) {
                    throw FileRefused("\"$part\" is not an ordinary folder.")
                }
                folder.close()
                folder = next
            }
            return block(folder)
        } finally {
            folder.close()
        }
    }

    /** Java cannot create a folder inside an opened one, but it can move one there. */
    private fun newFolder(parent: SecureDirectoryStream<Path>, name: Path) {
        val fresh = Files.createDirectory(staging.resolve("folder-${UUID.randomUUID()}"))
        open(staging).use { it.move(fresh.fileName, parent, name) }
    }

    private fun attributes(folder: SecureDirectoryStream<Path>, name: String): PosixFileAttributes? = try {
        folder.getFileAttributeView(Path.of(name), PosixFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
    } catch (_: NoSuchFileException) {
        null
    }

    private fun ordinary(folder: SecureDirectoryStream<Path>, name: String): PosixFileAttributes? =
        attributes(folder, name)?.also { if (!it.isRegularFile && !it.isDirectory) throw FileRefused("\"$name\" is a link or special file.") }

    override fun info(path: String): FileInfo? {
        val parts = ServerFiles.parts(path)
        return inFolder(parts.dropLast(1)) { folder ->
            ordinary(folder, parts.last())?.let {
                FileInfo(it.isDirectory, it.size(), it.lastModifiedTime().toMillis(), PosixFilePermission.OWNER_EXECUTE in it.permissions())
            }
        }
    }

    override fun names(folder: String): List<String> =
        inFolder(ServerFiles.parts(folder)) { stream -> stream.map { it.fileName.toString() }.sorted() }.orEmpty()

    override fun read(path: String, maxBytes: Int): ByteArray? {
        val parts = ServerFiles.parts(path)
        val name = parts.last()
        return inFolder(parts.dropLast(1)) { folder ->
            // Before opening: opening a pipe would wait forever.
            val before = ordinary(folder, name) ?: return@inFolder null
            if (before.isDirectory) throw FileRefused("\"$name\" is a folder.")
            if (before.size() > maxBytes) throw FileRefused("\"$name\" is too large.")
            onlyName(parts, before.fileKey())
            val content = folder.newByteChannel(Path.of(name), setOf(READ, NOFOLLOW_LINKS)).use { channel ->
                val buffer = ByteBuffer.allocate(64 * 1024)
                val out = ByteArrayOutputStream()
                while (channel.read(buffer) >= 0) {
                    buffer.flip()
                    out.write(buffer.array(), 0, buffer.limit())
                    if (out.size() > maxBytes) throw FileRefused("\"$name\" is too large.")
                    buffer.clear()
                }
                out.toByteArray()
            }
            if (attributes(folder, name)?.fileKey() != before.fileKey()) throw FileRefused("\"$name\" was replaced while it was read.")
            content
        }
    }

    /** A second name for a file can bring in one from elsewhere. Java shows the number of names only by path, so compare the file too. */
    private fun onlyName(parts: List<String>, fileKey: Any?) {
        val path = parts.fold(servers.resolve(id)) { at, part -> at.resolve(part) }
        val seen = Files.readAttributes(path, "unix:nlink,fileKey", NOFOLLOW_LINKS)
        if (seen["fileKey"] != fileKey || seen["nlink"] != 1) throw FileRefused("\"${parts.last()}\" is linked from another place.")
    }

    override fun makeFolder(path: String) {
        inFolder(ServerFiles.parts(path), create = true) { }
    }

    override fun moveIn(prepared: Path, path: String) {
        val parts = ServerFiles.parts(path)
        FileChannel.open(prepared, READ).use { it.force(true) }
        inFolder(parts.dropLast(1), create = true) { folder ->
            open(prepared.parent).use { it.move(prepared.fileName, folder, Path.of(parts.last())) }
            sync(folder)
        }
    }

    /** Makes the rename itself survive a power cut. */
    private fun sync(folder: SecureDirectoryStream<Path>) =
        folder.newByteChannel(Path.of("."), setOf(READ)).use { (it as? FileChannel)?.force(true) }

    override fun delete(path: String) {
        val parts = ServerFiles.parts(path)
        inFolder(parts.dropLast(1)) { delete(it, parts.last()) }
    }

    override fun deleteAll() = open(servers).use { delete(it, id) }

    private fun delete(folder: SecureDirectoryStream<Path>, name: String) {
        val entry = Path.of(name)
        if (attributes(folder, name)?.isDirectory == true) {
            folder.newDirectoryStream(entry, NOFOLLOW_LINKS).use { inner ->
                for (child in inner.map { it.fileName.toString() }) delete(inner, child)
            }
            folder.deleteDirectory(entry)
        } else try {
            folder.deleteFile(entry)
        } catch (_: NoSuchFileException) {
            // Someone else was faster.
        }
    }
}

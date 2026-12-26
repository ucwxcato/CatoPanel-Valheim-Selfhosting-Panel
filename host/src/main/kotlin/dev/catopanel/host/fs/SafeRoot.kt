package dev.catopanel.host.fs

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystemException
import java.nio.channels.SeekableByteChannel
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat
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
            ordinary(folder, parts.last())?.let(::describe)
        }
    }

    private fun describe(it: PosixFileAttributes) =
        FileInfo(it.isDirectory, if (it.isDirectory) 0 else it.size(), it.lastModifiedTime().toMillis(), PosixFilePermission.OWNER_EXECUTE in it.permissions())

    override fun list(folder: String): List<Listed>? = inFolder(ServerFiles.parts(folder)) { stream ->
        stream.map { it.fileName.toString() }.sorted().mapNotNull { name ->
            // Gone in the meantime, or something that is only listed.
            attributes(stream, name)?.let { found -> Listed(name, found.takeIf { it.isRegularFile || it.isDirectory }?.let(::describe)) }
        }
    }

    override fun names(folder: String): List<String> =
        inFolder(ServerFiles.parts(folder)) { stream -> stream.map { it.fileName.toString() }.sorted() }.orEmpty()

    override fun read(path: String, maxBytes: Int): ByteArray? = ByteArrayOutputStream().takeIf { copyTo(path, it, maxBytes.toLong()) }?.toByteArray()

    override fun copyTo(path: String, out: OutputStream): Boolean = copyTo(path, out, Long.MAX_VALUE)

    private fun copyTo(path: String, out: OutputStream, maxBytes: Long): Boolean {
        val parts = ServerFiles.parts(path)
        return inFolder(parts.dropLast(1)) { copy(it, parts, out, maxBytes) } ?: false
    }

    override fun open(path: String): SeekableByteChannel? {
        val parts = ServerFiles.parts(path)
        return inFolder(parts.dropLast(1)) { open(it, parts, ordinary(it, parts.last()) ?: return@inFolder null) }
    }

    private fun open(folder: SecureDirectoryStream<Path>, parts: List<String>, before: PosixFileAttributes): SeekableByteChannel {
        val name = parts.last()
        // Before opening: opening a pipe would wait forever.
        if (before.isDirectory) throw FileRefused("\"$name\" is a folder.")
        onlyName(parts, before.fileKey())
        val channel = folder.newByteChannel(Path.of(name), setOf(READ, NOFOLLOW_LINKS))
        try {
            // Between the look and the opening it may have been replaced by a second name of a file elsewhere.
            if (attributes(folder, name)?.fileKey() != before.fileKey()) throw FileRefused("\"$name\" was replaced while it was read.")
            return channel
        } catch (e: Exception) {
            channel.close()
            throw e
        }
    }

    private fun copy(folder: SecureDirectoryStream<Path>, parts: List<String>, out: OutputStream, maxBytes: Long): Boolean {
        val name = parts.last()
        val before = ordinary(folder, name) ?: return false
        if (before.size() > maxBytes) throw FileRefused("\"$name\" is too large.")
        open(folder, parts, before).use { channel ->
            val buffer = ByteBuffer.allocate(64 * 1024)
            var total = 0L
            while (channel.read(buffer) >= 0) {
                buffer.flip()
                total += buffer.limit()
                if (total > maxBytes) throw FileRefused("\"$name\" is too large.")
                out.write(buffer.array(), 0, buffer.limit())
                buffer.clear()
            }
        }
        if (attributes(folder, name)?.fileKey() != before.fileKey()) throw FileRefused("\"$name\" was replaced while it was read.")
        return true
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

    override fun moveIn(prepared: Path, path: String, expect: Expect) {
        val parts = ServerFiles.parts(path)
        val name = parts.last()
        inFolder(parts.dropLast(1), create = true) { folder ->
            val old = attributes(folder, name)
            if (old?.isDirectory == true) throw FileRefused("\"$name\" is a folder.")
            if (old != null && old.isRegularFile) {
                Files.setPosixFilePermissions(prepared, old.permissions())
                // The game rereads a list only if its time is newer.
                if (old.lastModifiedTime() >= Files.getLastModifiedTime(prepared)) Files.setLastModifiedTime(prepared, FileTime.fromMillis(old.lastModifiedTime().toMillis() + 1000))
            }
            FileChannel.open(prepared, READ).use { it.force(true) }
            // As late as possible. Java has no way to compare and rename in one step.
            when (expect) {
                Expect.Anything -> {}
                Expect.Nothing -> if (attributes(folder, name) != null) throw ChangedOnDisk()
                is Expect.Content -> if (hash(folder, parts) != expect.sha256) throw ChangedOnDisk()
            }
            open(prepared.parent).use { it.move(prepared.fileName, folder, Path.of(name)) }
            sync(folder)
        }
    }

    private fun hash(folder: SecureDirectoryStream<Path>, parts: List<String>): String? {
        val hash = MessageDigest.getInstance("SHA-256")
        return if (copy(folder, parts, DigestOutputStream(OutputStream.nullOutputStream(), hash), Long.MAX_VALUE)) HexFormat.of().formatHex(hash.digest()) else null
    }

    override fun move(from: String, to: String) {
        val source = ServerFiles.parts(from)
        val target = ServerFiles.parts(to)
        if (target.size > source.size && target.take(source.size) == source) throw FileRefused("A folder cannot be moved into itself.")
        val found = inFolder(source.dropLast(1)) { fromFolder ->
            ordinary(fromFolder, source.last()) ?: return@inFolder null
            inFolder(target.dropLast(1)) { toFolder ->
                if (attributes(toFolder, target.last()) != null) throw ChangedOnDisk()
                fromFolder.move(Path.of(source.last()), toFolder, Path.of(target.last()))
                sync(toFolder)
                sync(fromFolder)
            }
        }
        if (found == null) throw FileRefused("The file or folder is not there any more.")
    }

    /** Makes the rename itself survive a power cut. */
    private fun sync(folder: SecureDirectoryStream<Path>) =
        folder.newByteChannel(Path.of("."), setOf(READ)).use { (it as? FileChannel)?.force(true) }

    override fun delete(path: String) {
        val parts = ServerFiles.parts(path)
        inFolder(parts.dropLast(1)) { delete(it, parts.last()) }
    }

    override fun deleteEmptyFolder(path: String) {
        val parts = ServerFiles.parts(path)
        try {
            inFolder(parts.dropLast(1)) { it.deleteDirectory(Path.of(parts.last())) }
        } catch (_: DirectoryNotEmptyException) {
            throw FileRefused("This folder is not empty.")
        } catch (_: NoSuchFileException) {
            throw FileRefused("The folder is not there any more.")
        }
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

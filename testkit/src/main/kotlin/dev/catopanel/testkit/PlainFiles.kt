package dev.catopanel.testkit

import dev.catopanel.host.fs.ChangedOnDisk
import dev.catopanel.host.fs.Expect
import dev.catopanel.host.fs.FileInfo
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.fs.Listed
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.fs.deleteTree
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readBytes

/** Ordinary file access for tests on Windows, where SafeRoot refuses to work. Not safe against a hostile mod. */
class PlainFiles(servers: Path, id: String) : ServerFiles {
    private val root = servers.resolve(id)
    private fun at(path: String) = ServerFiles.parts(path).fold(root) { at, part -> at.resolve(part) }

    override fun info(path: String): FileInfo? = at(path).takeIf { it.exists() }
        // Windows has no executable bit, so every file counts as one.
        ?.let { FileInfo(it.isDirectory(), if (it.isDirectory()) 0 else it.fileSize(), it.getLastModifiedTime().toMillis(), true) }

    override fun names(folder: String): List<String> =
        at(folder).takeIf { it.exists() }?.let { path -> Files.list(path).use { all -> all.map { it.name }.sorted().toList() } }.orEmpty()

    override fun list(folder: String): List<Listed>? =
        if (!at(folder).isDirectory()) null
        else names(folder).map { name -> Listed(name, info("$folder/$name").takeUnless { Files.isSymbolicLink(at("$folder/$name")) }) }

    override fun read(path: String, maxBytes: Int): ByteArray? = file(path)?.readBytes()?.also { if (it.size > maxBytes) throw FileRefused("This file is too large.") }
    override fun copyTo(path: String, out: OutputStream): Boolean = file(path)?.let { Files.copy(it, out) } != null
    override fun open(path: String): SeekableByteChannel? = file(path)?.let { Files.newByteChannel(it) }
    private fun file(path: String) = at(path).takeIf { it.exists() }?.also { if (it.isDirectory()) throw FileRefused("This is a folder.") }
    override fun makeFolder(path: String) { Files.createDirectories(at(path)) }
    override fun move(from: String, to: String) {
        if (to.startsWith("$from/")) throw FileRefused("A folder cannot be moved into itself.")
        if (!at(from).exists() || !at(to).parent.exists()) throw FileRefused("The file or folder is not there any more.")
        if (at(to).exists()) throw ChangedOnDisk()
        Files.move(at(from), at(to))
    }
    override fun moveIn(prepared: Path, path: String, expect: Expect) {
        if (at(path).isDirectory()) throw FileRefused("This is a folder.")
        when (expect) {
            Expect.Anything -> {}
            Expect.Nothing -> if (at(path).exists()) throw ChangedOnDisk()
            is Expect.Content -> if (file(path)?.readBytes()?.let(ServerFiles::sha256) != expect.sha256) throw ChangedOnDisk()
        }
        Files.createDirectories(at(path).parent)
        Files.move(prepared, at(path), REPLACE_EXISTING)
    }
    override fun delete(path: String) = deleteTree(at(path))
    override fun deleteEmptyFolder(path: String) {
        if (names(path).isNotEmpty()) throw FileRefused("This folder is not empty.")
        Files.delete(at(path))
    }
    override fun deleteAll() = deleteTree(root)
}

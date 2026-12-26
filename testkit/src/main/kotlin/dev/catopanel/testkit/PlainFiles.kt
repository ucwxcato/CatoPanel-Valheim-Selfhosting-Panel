package dev.catopanel.testkit

import dev.catopanel.host.fs.FileInfo
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.fs.deleteTree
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

    override fun read(path: String, maxBytes: Int): ByteArray? = at(path).takeIf { it.exists() }?.readBytes()
    override fun makeFolder(path: String) { Files.createDirectories(at(path)) }
    override fun moveIn(prepared: Path, path: String) {
        Files.createDirectories(at(path).parent)
        Files.move(prepared, at(path), REPLACE_EXISTING)
    }
    override fun delete(path: String) = deleteTree(at(path))
    override fun deleteAll() = deleteTree(root)
}

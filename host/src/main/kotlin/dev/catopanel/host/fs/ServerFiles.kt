package dev.catopanel.host.fs

import java.nio.file.Path

data class FileInfo(val folder: Boolean, val size: Long, val modifiedAt: Long, val executable: Boolean)

/** The path is not acceptable, or something on disk is not what it should be. The message can be shown to users. */
class FileRefused(message: String) : Exception(message)

/**
 * The files of one server. The game and its mods can change all of them at any time, also into links,
 * so nothing else in the panel may open a path in there. Paths are relative and use `/`.
 */
interface ServerFiles {
    /** Null if there is nothing. Links and special files are refused. */
    fun info(path: String): FileInfo?
    fun names(folder: String): List<String>
    fun read(path: String, maxBytes: Int): ByteArray?
    fun makeFolder(path: String)

    /** Moves a file the panel prepared outside the server's folder into place, replacing what is there. */
    fun moveIn(prepared: Path, path: String)

    /** Also deletes folders with all they hold. Never follows a link. */
    fun delete(path: String)

    /** Deletes the server's whole folder. */
    fun deleteAll()

    companion object {
        fun parts(path: String): List<String> {
            val parts = path.split('/')
            val bad = path.length > 1024 || '\\' in path || path.any { it.isISOControl() } ||
                parts.any { it.isEmpty() || it == "." || it == ".." || it.encodeToByteArray().size > 255 }
            if (bad) throw FileRefused("This path is not allowed.")
            return parts
        }
    }
}

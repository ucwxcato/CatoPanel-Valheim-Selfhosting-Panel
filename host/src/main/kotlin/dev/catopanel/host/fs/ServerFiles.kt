package dev.catopanel.host.fs

import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import java.nio.file.Path
import java.security.MessageDigest

data class FileInfo(val folder: Boolean, val size: Long, val modifiedAt: Long, val executable: Boolean)

/** The path is not acceptable, or something on disk is not what it should be. The message can be shown to users. */
class FileRefused(message: String) : Exception(message)

/** The file is not the one the change was made for. */
class ChangedOnDisk : Exception()

/** What must be there for a file to be replaced. */
sealed interface Expect {
    data object Anything : Expect
    data object Nothing : Expect
    data class Content(val sha256: String) : Expect
}

/** [info] is null for links, pipes and other things the panel does not touch. */
data class Listed(val name: String, val info: FileInfo?)

/**
 * The files of one server. The game and its mods can change all of them at any time, also into links,
 * so nothing else in the panel may open a path in there. Paths are relative and use `/`.
 */
interface ServerFiles {
    /** Null if there is nothing. Links and special files are refused. */
    fun info(path: String): FileInfo?
    fun names(folder: String): List<String>

    /** Everything in the folder, or null if there is no such folder. */
    fun list(folder: String): List<Listed>?
    fun read(path: String, maxBytes: Int): ByteArray?

    /** Writes the whole file to [out], however large. False if there is none. */
    fun copyTo(path: String, out: OutputStream): Boolean

    /** Opens a file for reading at any position. Null if there is none. */
    fun open(path: String): SeekableByteChannel?
    fun makeFolder(path: String)

    /** Moves a file the panel prepared outside the server's folder into place, replacing what is there. */
    fun moveIn(prepared: Path, path: String, expect: Expect = Expect.Anything)

    /** Renames a file or folder within the server. Never replaces anything. */
    fun move(from: String, to: String)

    /** Also deletes folders with all they hold. Never follows a link. */
    fun delete(path: String)

    /** Refuses a folder with something in it. */
    fun deleteEmptyFolder(path: String)

    /** Deletes the server's whole folder. */
    fun deleteAll()

    companion object {
        fun sha256(content: ByteArray): String = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))

        fun parts(path: String): List<String> {
            val parts = path.split('/')
            val bad = path.length > 1024 || '\\' in path || path.any { it.isISOControl() } ||
                parts.any { it.isEmpty() || it == "." || it == ".." || it.encodeToByteArray().size > 255 }
            if (bad) throw FileRefused("This path is not allowed.")
            return parts
        }
    }
}

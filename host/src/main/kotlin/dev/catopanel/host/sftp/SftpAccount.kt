package dev.catopanel.host.sftp

import java.nio.channels.SeekableByteChannel

/** Decides who may sign in. Called from the network threads. */
fun interface SftpGate {
    /** Null refuses. [connection] is different for every connection, to group what happens in it. */
    fun signIn(ip: String, connection: String, username: String, password: String): SftpAccount?
}

/** @property folder null for a link or a special file, which can only be seen and deleted. */
data class SftpEntry(val name: String, val folder: Boolean?, val size: Long, val modifiedAt: Long)

/** An answer for the person at the other end, so [message] must be fit to show. */
class SftpProblem(val kind: Kind, override val message: String) : Exception(message) {
    enum class Kind { MISSING, DENIED, FAILED }
}

/**
 * Someone who is signed in, for one server. Paths are relative to its folder and use `/`; the folder itself is "".
 * Permissions are asked for again in every call. All calls block, and refuse with [SftpProblem].
 */
interface SftpAccount {
    /** Connections are counted per owner. */
    val owner: String

    /** Asked every few seconds. False ends the connection, whatever it is doing. */
    fun allowed(): Boolean
    fun info(path: String): SftpEntry?
    fun list(path: String): List<SftpEntry>
    fun read(path: String): SeekableByteChannel
    fun write(path: String, how: Writing): SftpUpload
    fun makeFolder(path: String)

    /** Only an empty one, as every SFTP client expects. */
    fun deleteFolder(path: String)
    fun deleteFile(path: String)
    fun move(from: String, to: String)
}

/**
 * @property keep start with what the file holds now, for resuming and appending
 * @property create make the file if there is none
 * @property onlyNew refuse if there is one already
 */
data class Writing(val keep: Boolean, val create: Boolean, val onlyNew: Boolean)

/** A file on its way in. The real one stays as it is until [finish]. */
interface SftpUpload {
    val content: SeekableByteChannel

    /** Before more is written. Refuses when the file or the disk gets too full. */
    fun growing(to: Long)

    /** Checks the content and puts it in place. */
    fun finish()

    /** The connection ended before the client said it was done. */
    fun abandon()
}

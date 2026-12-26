package dev.catopanel.host.sftp

import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * SFTP version 3, which every client speaks (draft-ietf-secsh-filexfer-02). It has no extensions and no links, and
 * says yes to changes of owner, mode and time without making them, because clients send those after an upload.
 */
class SftpProtocol(private val account: SftpAccount, input: InputStream, output: OutputStream) {
    private val input = DataInputStream(input.buffered(64 * 1024))
    private val output = output.buffered(64 * 1024)
    private val handles = HashMap<Int, Handle>()
    private var lastHandle = 0

    private sealed interface Handle
    private class Reading(val file: SeekableByteChannel) : Handle
    private class Receiving(val upload: SftpUpload, val append: Boolean) : Handle
    private class Listing(val left: Iterator<SftpEntry>) : Handle

    /** Returns when the client has gone. Everything that was not finished is given up. */
    fun run() {
        try {
            val first = next() ?: return
            if (first.readUnsignedByte() != INIT) return
            send(VERSION) { writeInt(3) }
            while (true) {
                val packet = next() ?: return
                val type = packet.readUnsignedByte()
                val id = packet.readInt()
                try {
                    answer(type, id, packet)
                } catch (e: SftpProblem) {
                    status(id, when (e.kind) {
                        SftpProblem.Kind.MISSING -> NO_SUCH_FILE
                        SftpProblem.Kind.DENIED -> PERMISSION_DENIED
                        SftpProblem.Kind.FAILED -> FAILURE
                    }, e.message)
                } catch (_: EOFException) {
                    status(id, BAD_MESSAGE, "This request is incomplete.")
                }
            }
        } finally {
            for (handle in handles.values) giveUp(handle)
        }
    }

    private fun giveUp(handle: Handle) = try {
        when (handle) {
            is Reading -> handle.file.close()
            is Receiving -> handle.upload.abandon()
            is Listing -> {}
        }
    } catch (e: Exception) {
        log.warn("An unfinished SFTP upload could not be cleaned up", e)
    }

    /** Null at the end of the connection. */
    private fun next(): DataInputStream? {
        // Answers are collected while more requests are waiting, which clients send in bulk.
        if (input.available() <= 0) output.flush()
        val size = try { input.readInt() } catch (_: EOFException) { return null }
        if (size !in 1..MAX_PACKET) throw IOException("An SFTP packet of $size bytes")
        return DataInputStream(input.readNBytes(size).also { if (it.size < size) return null }.inputStream())
    }

    private fun answer(type: Int, id: Int, packet: DataInputStream) {
        when (type) {
            OPEN -> open(id, packet)
            CLOSE -> {
                val handle = handles.remove(handleId(packet)) ?: throw unknownHandle()
                when (handle) {
                    is Reading -> handle.file.close()
                    is Receiving -> handle.upload.finish()
                    is Listing -> {}
                }
                ok(id)
            }
            READ -> read(id, packet)
            WRITE -> write(id, packet)
            LSTAT, STAT -> {
                val path = packet.path()
                attributes(id, account.info(path) ?: throw missing())
            }
            FSTAT -> attributes(id, when (val handle = handle(packet)) {
                is Reading -> SftpEntry("", false, handle.file.size(), 0)
                is Receiving -> SftpEntry("", false, handle.upload.content.size(), System.currentTimeMillis())
                is Listing -> SftpEntry("", true, 0, 0)
            })
            SETSTAT -> {
                packet.path()
                // A new size is a change of content, not of a label.
                if (packet.readInt() and ATTR_SIZE != 0) throw SftpProblem(SftpProblem.Kind.FAILED, "Files can only be replaced, not cut.")
                ok(id)
            }
            FSETSTAT -> {
                val handle = handle(packet)
                if (packet.readInt() and ATTR_SIZE != 0) {
                    val size = packet.readLong()
                    val upload = (handle as? Receiving)?.upload ?: throw unknownHandle()
                    if (size < 0 || size > upload.content.size()) throw SftpProblem(SftpProblem.Kind.FAILED, "A file cannot be made longer this way.")
                    upload.content.truncate(size)
                }
                ok(id)
            }
            OPENDIR -> newHandle(id) { Listing(account.list(packet.path()).iterator()) }
            READDIR -> list(id, packet)
            REMOVE -> { account.deleteFile(packet.path()); ok(id) }
            MKDIR -> { account.makeFolder(packet.path()); ok(id) }
            RMDIR -> { account.deleteFolder(packet.path()); ok(id) }
            RENAME -> { account.move(packet.path(), packet.path()); ok(id) }
            REALPATH -> {
                val path = "/" + packet.path()
                send(NAME) { writeInt(id); writeInt(1); text(path); text(path); writeInt(0) }
            }
            else -> status(id, OP_UNSUPPORTED, "This server does not offer that.")
        }
    }

    private fun open(id: Int, packet: DataInputStream) {
        val path = packet.path()
        val flags = packet.readInt()
        newHandle(id) {
            if (flags and FLAG_WRITE == 0) Reading(account.read(path))
            else {
                val keep = flags and FLAG_TRUNCATE == 0
                Receiving(account.write(path, Writing(keep, flags and FLAG_CREATE != 0, flags and FLAG_EXCLUSIVE != 0)), flags and FLAG_APPEND != 0)
            }
        }
    }

    private fun newHandle(id: Int, make: () -> Handle) {
        if (handles.size >= MAX_HANDLES) throw SftpProblem(SftpProblem.Kind.FAILED, "Too many files are open at once.")
        val handle = make()
        handles[++lastHandle] = handle
        send(HANDLE) { writeInt(id); writeInt(4); writeInt(lastHandle) }
    }

    private fun read(id: Int, packet: DataInputStream) {
        val file = when (val handle = handle(packet)) {
            is Reading -> handle.file
            is Receiving -> handle.upload.content
            is Listing -> throw unknownHandle()
        }
        val offset = packet.readLong()
        // Less than asked for means the end of the file to some clients, so the buffer is filled.
        val buffer = ByteBuffer.allocate(packet.readInt().coerceIn(1, MAX_READ))
        if (offset < 0) throw SftpProblem(SftpProblem.Kind.FAILED, "There is nothing at that position.")
        file.position(offset)
        while (buffer.hasRemaining() && file.read(buffer) >= 0) { /* more */ }
        if (buffer.position() == 0) return status(id, EOF, "End of file")
        send(DATA) { writeInt(id); writeInt(buffer.position()); write(buffer.array(), 0, buffer.position()) }
    }

    private fun write(id: Int, packet: DataInputStream) {
        val handle = handle(packet) as? Receiving ?: throw unknownHandle()
        val asked = packet.readLong()
        val size = packet.readInt()
        if (size < 0 || size > packet.available()) throw EOFException()
        val content = handle.upload.content
        val offset = if (handle.append) content.size() else asked
        if (offset < 0 || offset > Long.MAX_VALUE - size) throw SftpProblem(SftpProblem.Kind.FAILED, "That position is not possible.")
        handle.upload.growing(offset + size)
        content.position(offset)
        val bytes = ByteBuffer.wrap(packet.readNBytes(size))
        while (bytes.hasRemaining()) content.write(bytes)
        ok(id)
    }

    private fun list(id: Int, packet: DataInputStream) {
        val left = (handle(packet) as? Listing ?: throw unknownHandle()).left
        if (!left.hasNext()) return status(id, EOF, "End of folder")
        val some = buildList { while (left.hasNext() && size < 100) add(left.next()) }
        send(NAME) {
            writeInt(id)
            writeInt(some.size)
            for (entry in some) {
                text(entry.name)
                text(longName(entry))
                attributes(entry)
            }
        }
    }

    // ---- packets ----

    private fun handleId(packet: DataInputStream): Int = if (packet.readInt() == 4) packet.readInt() else throw unknownHandle()
    private fun handle(packet: DataInputStream): Handle = handles[handleId(packet)] ?: throw unknownHandle()
    private fun unknownHandle() = SftpProblem(SftpProblem.Kind.FAILED, "This file is not open.")
    private fun missing() = SftpProblem(SftpProblem.Kind.MISSING, "There is nothing here.")

    /** Without the leading `/`, and without `.` and `..`, which never lead above the server's folder. */
    private fun DataInputStream.path(): String {
        val size = readInt()
        if (size < 0 || size > available()) throw EOFException()
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readNBytes(size))).toString()
        } catch (_: CharacterCodingException) {
            throw missing()
        }
        val parts = ArrayList<String>()
        for (part in text.split('/')) when (part) {
            "", "." -> {}
            ".." -> parts.removeLastOrNull()
            else -> parts += part
        }
        return parts.joinToString("/")
    }

    private fun ok(id: Int) = status(id, OK, "")

    private fun status(id: Int, code: Int, message: String) = send(STATUS) { writeInt(id); writeInt(code); text(message); text("en") }

    private fun attributes(id: Int, entry: SftpEntry) = send(ATTRS) { writeInt(id); attributes(entry) }

    private fun DataOutputStream.attributes(entry: SftpEntry) {
        writeInt(ATTR_SIZE or ATTR_MODE or ATTR_TIMES)
        writeLong(entry.size)
        writeInt(mode(entry))
        // 32 bits, so good until 2106.
        repeat(2) { writeInt((entry.modifiedAt / 1000).toInt()) }
    }

    private fun mode(entry: SftpEntry) = when (entry.folder) { true -> 0x4000 or 0x1F8; false -> 0x8000 or 0x1B0; null -> 0xA000 or 0x1B0 }

    /** What `ls -l` prints. Some clients show this and nothing else. */
    private fun longName(entry: SftpEntry): String {
        val mode = when (entry.folder) { true -> "drwxrwx---"; false -> "-rw-rw----"; null -> "lrw-rw----" }
        return String.format(Locale.ROOT, "%s 1 valheim valheim %12d %s %s", mode, entry.size, DAY.format(Instant.ofEpochMilli(entry.modifiedAt).atOffset(ZoneOffset.UTC)), entry.name)
    }

    private fun DataOutputStream.text(text: String) = text.encodeToByteArray().let { writeInt(it.size); write(it) }

    private fun send(type: Int, fill: DataOutputStream.() -> Unit) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeByte(type); it.fill() }
        DataOutputStream(output).writeInt(bytes.size())
        bytes.writeTo(output)
    }

    private companion object {
        val log = LoggerFactory.getLogger(SftpProtocol::class.java)
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM dd yyyy", Locale.ROOT)
        const val MAX_READ = 256 * 1024
        const val MAX_PACKET = MAX_READ + 4096
        const val MAX_HANDLES = 64

        const val INIT = 1
        const val VERSION = 2
        const val OPEN = 3
        const val CLOSE = 4
        const val READ = 5
        const val WRITE = 6
        const val LSTAT = 7
        const val FSTAT = 8
        const val SETSTAT = 9
        const val FSETSTAT = 10
        const val OPENDIR = 11
        const val READDIR = 12
        const val REMOVE = 13
        const val MKDIR = 14
        const val RMDIR = 15
        const val REALPATH = 16
        const val STAT = 17
        const val RENAME = 18
        const val STATUS = 101
        const val HANDLE = 102
        const val DATA = 103
        const val NAME = 104
        const val ATTRS = 105

        const val OK = 0
        const val EOF = 1
        const val NO_SUCH_FILE = 2
        const val PERMISSION_DENIED = 3
        const val FAILURE = 4
        const val BAD_MESSAGE = 5
        const val OP_UNSUPPORTED = 8

        const val FLAG_WRITE = 2
        const val FLAG_APPEND = 4
        const val FLAG_CREATE = 8
        const val FLAG_TRUNCATE = 16
        const val FLAG_EXCLUSIVE = 32
        const val ATTR_SIZE = 1
        const val ATTR_MODE = 4
        const val ATTR_TIMES = 8
    }
}

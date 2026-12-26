package dev.catopanel.host

import dev.catopanel.host.sftp.SftpAccount
import dev.catopanel.host.sftp.SftpEntry
import dev.catopanel.host.sftp.SftpProtocol
import dev.catopanel.host.sftp.SftpUpload
import dev.catopanel.host.sftp.Writing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import kotlin.random.Random

/** What a program that wants to do harm sends, which ordinary clients never do. */
class SftpProtocolTest {
    @TempDir lateinit var dir: Path
    private val asked = mutableListOf<String>()
    private var open = 0

    private val account = object : SftpAccount {
        override val owner = "someone"
        override fun allowed() = true
        override fun info(path: String): SftpEntry? { asked += path; return null }
        override fun list(path: String) = emptyList<SftpEntry>()
        override fun read(path: String): SeekableByteChannel = channel()
        override fun write(path: String, how: Writing): SftpUpload = object : SftpUpload {
            init { open++ }
            override val content = channel()
            override fun growing(to: Long) { check(to in 0..1_000_000_000_000) }
            override fun finish() { open--; content.close() }
            override fun abandon() { open--; content.close() }
        }
        override fun makeFolder(path: String) { asked += path }
        override fun deleteFolder(path: String) { asked += path }
        override fun deleteFile(path: String) { asked += path }
        override fun move(from: String, to: String) { asked += listOf(from, to) }
    }
    private fun channel(): FileChannel = FileChannel.open(dir.resolve("file"), READ, WRITE, CREATE)

    private fun packet(type: Int, fill: DataOutputStream.() -> Unit): ByteArray {
        val body = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeByte(type); fill() } }.toByteArray()
        return ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(body.size); write(body) } }.toByteArray()
    }
    private fun DataOutputStream.text(text: String) = text.toByteArray().let { writeInt(it.size); write(it) }
    private val hello = packet(1) { writeInt(3) }

    /** The code of every answer that is a status, and -type for the others. */
    private fun answers(vararg packets: ByteArray): List<Int> {
        val out = ByteArrayOutputStream()
        SftpProtocol(account, packets.fold(hello) { all, next -> all + next }.inputStream(), out).run()
        val read = DataInputStream(out.toByteArray().inputStream())
        return buildList {
            while (read.available() > 0) {
                val answer = DataInputStream(read.readNBytes(read.readInt()).inputStream())
                val type = answer.readUnsignedByte()
                answer.readInt()
                add(if (type == 101) answer.readInt() else -type)
            }
        }.drop(1)
    }

    @Test
    fun `paths never lead above the folder`() {
        for (path in listOf("../../etc", "/a/../../b", "./x/.", "//y//", "..")) answers(packet(17) { writeInt(1); text(path) })
        assertEquals(listOf("etc", "b", "x", "y", ""), asked)
        assertEquals(listOf(2), answers(packet(17) { writeInt(1); writeInt(2); writeByte(0xFF); writeByte(0xFE) }))
    }

    @Test
    fun `incomplete and impossible requests are answered, and the next one still works`() {
        val upload = packet(3) { writeInt(1); text("a"); writeInt(2 or 8); writeInt(0) }
        fun write(offset: Long, size: Int) = packet(6) { writeInt(2); writeInt(4); writeInt(1); writeLong(offset); writeInt(size); writeByte(0) }
        val fine = packet(16) { writeInt(9); text(".") }
        assertEquals(
            listOf(-102, 5, 5, 4, 4, 0, 4, 5, 5, 4, 8, 8, -104),
            answers(
                upload, write(0, 50), write(0, -1), write(-1, 1), write(Long.MAX_VALUE, 1), write(0, 1),
                packet(4) { writeInt(3); writeInt(4); writeInt(77) }, // Not open
                packet(17) { writeInt(4); writeInt(Int.MAX_VALUE) }, packet(17) { writeInt(4); writeInt(-1) },
                packet(9) { writeInt(5); text("a"); writeInt(1); writeLong(0) }, // Cutting a file by its name
                packet(20) { writeInt(6); text("a"); text("/etc") }, // A link
                packet(200) { writeInt(7); text("posix-rename@openssh.com") },
                fine,
            ),
        )
        assertEquals(0, open)
    }

    @Test
    fun `a size that cannot be ends the connection, and uploads are given up`() {
        val upload = packet(3) { writeInt(1); text("a"); writeInt(2 or 8); writeInt(0) }
        for (size in listOf(-1, 0, Int.MAX_VALUE)) {
            assertThrows(IOException::class.java) { answers(upload, ByteArrayOutputStream().also { DataOutputStream(it).writeInt(size) }.toByteArray()) }
            assertEquals(0, open)
        }
        assertTrue(answers(*Array(100) { upload }).count { it == 4 } > 0)
        assertEquals(0, open)
    }

    /** FileZilla gives up after 20 s without an answer, also while it is still sending. */
    @Test
    fun `every piece of a steady upload is answered at once`() {
        val piece = ByteArray(32 * 1024)
        val packets = listOf(hello, packet(3) { writeInt(1); text("a"); writeInt(2 or 8); writeInt(0) }) +
            List(50) { packet(6) { writeInt(2); writeInt(4); writeInt(1); writeLong(it * 32L * 1024); writeInt(piece.size); write(piece) } }
        val out = ByteArrayOutputStream()
        fun answered() = DataInputStream(out.toByteArray().inputStream()).run { generateSequence { if (available() > 0) readNBytes(readInt()) else null }.count() }
        val seen = mutableListOf<Int>()
        // There is always more waiting, and each read gives one packet.
        val steady = object : InputStream() {
            private var next = 0
            private var left = InputStream.nullInputStream()
            override fun available() = 1
            override fun read(): Int = error("not used")
            override fun read(bytes: ByteArray, offset: Int, size: Int): Int {
                if (left.available() == 0) {
                    seen += answered()
                    left = packets.getOrNull(next++)?.inputStream() ?: return -1
                }
                return left.read(bytes, offset, size)
            }
        }
        SftpProtocol(account, steady, out).run()
        assertEquals((0..packets.size).toList(), seen.take(packets.size + 1))
    }

    @Test
    fun `noise never breaks more than its own connection`() {
        val random = Random(7)
        repeat(3_000) {
            val noise = Array(4) { packet(random.nextInt(1, 21)) { writeInt(1); write(random.nextBytes(random.nextInt(0, 40))) } }
            try { answers(*noise) } catch (_: IOException) { /* the connection ends */ }
            assertEquals(0, open)
        }
    }
}

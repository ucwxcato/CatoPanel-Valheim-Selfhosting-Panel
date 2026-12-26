package dev.catopanel.host

import dev.catopanel.core.lifecycle.UnitActivity
import dev.catopanel.core.lifecycle.UnitStatus
import dev.catopanel.host.fs.ChangedOnDisk
import dev.catopanel.host.fs.Expect
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.fs.deleteTree
import dev.catopanel.host.fs.SafeRoot
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.fs.replaceFile
import dev.catopanel.host.stats.LinuxResources
import dev.catopanel.host.stats.ServerUsage
import dev.catopanel.host.supervisor.ServerUnit
import dev.catopanel.host.supervisor.SystemdSupervisor
import dev.catopanel.host.supervisor.UnitKind
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val ID = "abc123def456"

class HostTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `reads what systemctl shows`() {
        val shown = SystemdSupervisor.parseShow(
            """
            Id=catopanel-server@abc123def456.service
            LoadState=loaded
            ActiveState=active
            SubState=running
            MainPID=4242
            ExecMainStartTimestamp=@1798224402
            NRestarts=2
            Result=success
            ExecMainStatus=0
            Job=77
            ControlGroup=/system.slice/system-catopanel\x2dserver.slice/catopanel-server@abc123def456.service

            Id=catopanel-server@crashed00000.service
            LoadState=loaded
            ActiveState=activating
            SubState=auto-restart
            MainPID=0
            ExecMainStartTimestamp=
            NRestarts=1
            Result=signal
            ExecMainStatus=11
            ControlGroup=

            Id=catopanel-server@missing00000.service
            LoadState=not-found
            ActiveState=inactive
            """.trimIndent(),
        )
        assertEquals(setOf("catopanel-server@abc123def456.service", "catopanel-server@crashed00000.service"), shown.keys)
        assertEquals(
            UnitStatus(UnitActivity.ACTIVE, false, 4242, 1_798_224_402_000, 2, "success", 0, "/system.slice/system-catopanel\\x2dserver.slice/catopanel-server@abc123def456.service", true),
            shown["catopanel-server@abc123def456.service"],
        )
        assertTrue(shown.getValue("catopanel-server@crashed00000.service").run { waitingToRestart && exitCode == 11 && controlGroup == null })
        assertThrows(IllegalArgumentException::class.java) { ServerUnit(UnitKind.SERVER, "../../ssh.serv") }
    }

    @Test
    fun `reads usage, and nothing instead of zero when it cannot`() {
        val group = dir.resolve("cgroup/system.slice/x").createDirectories()
        group.resolve("cpu.stat").writeText("usage_usec 123456\nuser_usec 100000\n")
        group.resolve("memory.stat").writeText("anon_thp 7\nanon 1388000000\nfile 5\n")
        group.resolve("memory.current").writeText("2138000000\n")
        val resources = LinuxResources(dir, dir.resolve("cgroup"), dir.resolve("proc"))
        assertEquals(ServerUsage(123456, 1388000000, 2138000000), resources.server("/system.slice/x"))
        assertNull(resources.server("/system.slice/gone"))
        assertNull(resources.host())
        dir.resolve("proc").createDirectory()
        dir.resolve("proc/loadavg").writeText("0.42 0.40 0.30 1/200 12345\n")
        dir.resolve("proc/meminfo").writeText("MemTotal:       1000 kB\nMemAvailable:    400 kB\n")
        assertEquals(listOf<Any>(0.42, 1024_000L, 409_600L), resources.host()!!.run { listOf(load, memoryTotal, memoryAvailable) })
    }

    @Test
    fun `replaces a file completely`() {
        val file = dir.resolve("x.launch")
        replaceFile(file, byteArrayOf(1), "rw-r-----")
        replaceFile(file, byteArrayOf(2, 3), "rw-r-----")
        assertArrayEquals(byteArrayOf(2, 3), Files.readAllBytes(file))
        assertEquals(1, Files.list(dir).use { it.count() })
    }

    @Test
    fun `refuses paths that could leave the folder`() {
        for (path in listOf("", "/etc/passwd", "..", "a/../b", "./a", "a//b", "a/", "a\\b", "a\u0000", "a\nb", "x".repeat(300))) {
            assertThrows(FileRefused::class.java, { ServerFiles.parts(path) }, path)
        }
        assertEquals(listOf("game", "BepInEx"), ServerFiles.parts("game/BepInEx"))
    }

    // ---- SafeRoot needs Linux ----

    private val outside get() = dir.resolve("outside")
    private fun safeRoot(): SafeRoot {
        dir.resolve("servers/$ID/game").createDirectories()
        outside.createDirectories().resolve("secret").writeText("secret")
        return SafeRoot(dir.resolve("servers"), ID, dir.resolve("staging").createDirectories())
    }
    private fun prepared(text: String) = Files.createTempFile(dir.resolve("staging"), "p", "").also { it.writeText(text) }
    private fun refused(block: () -> Unit) { assertThrows(FileRefused::class.java, block) }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `reads, places and deletes ordinary files`() {
        val files = safeRoot()
        files.moveIn(prepared("hello"), "game/a/b/c.txt")
        assertEquals("hello", files.read("game/a/b/c.txt", 10)!!.decodeToString())
        files.moveIn(prepared("new"), "game/a/b/c.txt")
        assertEquals("new", files.read("game/a/b/c.txt", 10)!!.decodeToString())
        assertEquals(listOf("c.txt"), files.names("game/a/b"))
        assertNull(files.read("game/none", 10))
        assertNull(files.info("nowhere/at/all"))
        refused { files.read("game/a/b/c.txt", 2) }
        assertEquals("new", java.io.ByteArrayOutputStream().also { assertTrue(files.copyTo("game/a/b/c.txt", it)) }.toString())
        files.delete("game/a")
        files.delete("game/a")
        assertNull(files.info("game/a"))
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `replaces a file only if it is the expected one, and keeps its mode`() {
        val files = safeRoot()
        val file = dir.resolve("servers/$ID/game/a.cfg")
        files.moveIn(prepared("one"), "game/a.cfg", Expect.Nothing)
        assertThrows(ChangedOnDisk::class.java) { files.moveIn(prepared("two"), "game/a.cfg", Expect.Nothing) }
        val one = Expect.Content(ServerFiles.sha256("one".toByteArray()))
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-r--"))
        val future = System.currentTimeMillis() / 1000 * 1000 + 60_000
        Files.setLastModifiedTime(file, FileTime.fromMillis(future))
        files.moveIn(prepared("two"), "game/a.cfg", one)
        assertEquals("rw-rw-r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertTrue(files.info("game/a.cfg")!!.modifiedAt > future, "the game looks only at newer files")
        assertThrows(ChangedOnDisk::class.java) { files.moveIn(prepared("three"), "game/a.cfg", one) }
        assertThrows(ChangedOnDisk::class.java) { files.moveIn(prepared("three"), "game/none.cfg", one) }
        assertEquals("two", file.readText())
        refused { files.moveIn(prepared("x"), "game") }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `lists and renames`() {
        val files = safeRoot()
        files.moveIn(prepared("hello"), "game/b/file")
        files.makeFolder("game/a")
        Files.createSymbolicLink(dir.resolve("servers/$ID/game/link"), outside)
        assertEquals(listOf("a" to true, "b" to true, "link" to null), files.list("game")!!.map { it.name to it.info?.folder })
        assertNull(files.list("game/none"))
        files.move("game/b", "game/a/c")
        assertEquals("hello", files.read("game/a/c/file", 10)!!.decodeToString())
        refused { files.move("game/a", "game/a/c/d") }
        refused { files.move("game/none", "game/x") }
        files.open("game/a/c/file")!!.use { it.position(1); assertEquals(4, it.read(java.nio.ByteBuffer.allocate(9))) }
        assertNull(files.open("game/none/file"))
        refused { files.deleteEmptyFolder("game/a") }
        files.makeFolder("game/empty")
        files.deleteEmptyFolder("game/empty")
        assertNull(files.info("game/empty"))
        refused { files.move("game/link", "game/x") }
        refused { files.move("game/a/c/file", "game/link/file") }
        refused { files.move("game/a/c/file", "game/none/file") }
        files.moveIn(prepared("other"), "game/other")
        assertThrows(ChangedOnDisk::class.java) { files.move("game/other", "game/a/c/file") }
        assertEquals(1, Files.list(outside).use { it.count() })
    }

    /** Cuts the panel off at any point of a write, as a crash or a full disk would. */
    @Test
    @EnabledOnOs(OS.LINUX)
    fun `a write that is cut off leaves the old or the new file, never a part`() {
        val files = safeRoot()
        files.moveIn(prepared("0".repeat(3_000_000)), "game/a.cfg")
        val file = dir.resolve("servers/$ID/game/a.cfg")
        val program = listOf(ProcessHandle.current().info().command().get(), "-cp", System.getProperty("java.class.path"), "dev.catopanel.host.EndlessWriterKt", dir.toString())
        repeat(15) { round ->
            val writer = ProcessBuilder(program).redirectErrorStream(true).start()
            writer.inputStream.read() // It has begun.
            Thread.sleep(20L + 13 * round)
            writer.destroyForcibly().waitFor()
            val content = file.readText()
            assertEquals(3_000_000, content.length)
            assertEquals(1, content.toSet().size)
            assertEquals(listOf("a.cfg"), files.names("game"))
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `never follows a link, wherever it is`() {
        val files = safeRoot()
        val game = dir.resolve("servers/$ID/game")
        Files.createSymbolicLink(game.resolve("folder"), outside)
        Files.createSymbolicLink(game.resolve("file"), outside.resolve("secret"))
        Files.createLink(game.resolve("hard"), outside.resolve("secret"))
        ProcessBuilder("mkfifo", game.resolve("pipe").toString()).start().waitFor()
        refused { files.read("game/folder/secret", 100) }
        refused { files.read("game/file", 100) }
        refused { files.read("game/hard", 100) }
        refused { files.read("game/pipe", 100) }
        for (path in listOf("game/folder/secret", "game/file", "game/hard", "game/pipe", "game")) refused { files.open(path) }
        for (path in listOf("game/folder", "game/file", "game/folder/secret")) assertThrows(Exception::class.java) { files.deleteEmptyFolder(path) }
        assertTrue(outside.exists())
        refused { files.info("game/file") }
        refused { files.names("game/folder") }
        refused { files.moveIn(prepared("evil"), "game/folder/new") }
        refused { files.makeFolder("game/folder/new") }
        // Replacing or deleting the link itself is fine.
        files.moveIn(prepared("mine"), "game/file")
        files.moveIn(prepared("mine"), "game/hard")
        files.delete("game/folder")
        Files.createSymbolicLink(game.resolve("folder"), outside)
        files.deleteAll()
        assertFalse(game.exists())
        assertEquals("secret", outside.resolve("secret").readText())
        assertEquals(1, Files.list(outside).use { it.count() })
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `a server folder that is itself a link is refused`() {
        val files = safeRoot()
        files.deleteAll()
        Files.createSymbolicLink(dir.resolve("servers/$ID"), outside)
        refused { files.read("secret", 100) }
        refused { files.moveIn(prepared("evil"), "new") }
    }

    /** Swaps a folder for a link as fast as it can while the panel writes and reads there. */
    @Test
    @EnabledOnOs(OS.LINUX)
    fun `a mod that swaps folders for links mid-write gains nothing`() {
        val files = safeRoot()
        val target = dir.resolve("servers/$ID/game/plugins").createDirectory()
        val aside = dir.resolve("servers/$ID/game/aside")
        val done = AtomicBoolean()
        // The panel may make the folder again in between. That must not end the attack.
        fun insist(step: () -> Unit) {
            while (true) try {
                return step()
            } catch (_: java.nio.file.FileSystemException) {
                // The panel can also put a file in while this deletes.
                try { deleteTree(target) } catch (_: java.nio.file.FileSystemException) { continue }
            }
        }
        var swaps = 0
        val mod = thread {
            while (!done.get()) {
                swaps++
                Files.move(target, aside)
                insist { Files.createSymbolicLink(target, outside) }
                Files.delete(target)
                insist { Files.move(aside, target) }
            }
        }
        var refusals = 0
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < until) {
            try {
                val content = files.read("game/plugins/secret", 100)
                assertNull(content)
                // Deleted right away: a folder with something in it could not be swapped.
                files.moveIn(prepared("evil"), "game/plugins/x")
                files.delete("game/plugins/x")
            } catch (_: FileRefused) {
                refusals++
            } catch (_: java.nio.file.FileSystemException) {
                refusals++
            }
        }
        assertTrue(mod.isAlive, "the attack ended early")
        done.set(true)
        mod.join()
        assertTrue(swaps > 1000, "only $swaps swaps")
        assertTrue(refusals > 0, "the swap never hit")
        assertEquals(listOf("secret"), Files.list(outside).use { all -> all.map { it.fileName.toString() }.toList() })
        assertEquals("secret", outside.resolve("secret").readText())
    }
}

package dev.catopanel.host

import com.sun.net.httpserver.HttpServer
import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.mods.ArchiveLimits
import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.PackInstaller
import dev.catopanel.host.mods.PackageVersion
import dev.catopanel.host.mods.Thunderstore
import dev.catopanel.host.mods.ZipArchive
import dev.catopanel.testkit.FakePackages
import dev.catopanel.testkit.PlainFiles
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class PackageTest {
    @TempDir lateinit var dir: Path
    private lateinit var web: HttpServer
    private val base get() = "http://127.0.0.1:${web.address.port}"
    private val asked = mutableListOf<String>()

    @BeforeEach fun start() { web = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() } }
    @AfterEach fun stop() = web.stop(0)

    private fun answer(path: String, body: String, status: Int = 200, location: String? = null) = web.createContext(path) { call ->
        asked += call.requestURI.path
        location?.let { call.responseHeaders.add("Location", it) }
        call.sendResponseHeaders(status, body.length.toLong().takeIf { it > 0 } ?: -1)
        call.responseBody.use { it.write(body.encodeToByteArray()) }
    }

    private fun answerPackage(url: String = "$base/file", version: String = "5.4.2360") = answer(
        "/api/experimental/package/denikson/BepInExPack_Valheim/",
        """{"namespace":"denikson","latest":{"namespace":"denikson","name":"BepInExPack_Valheim","version_number":"$version","download_url":"$url","is_active":true}}""",
    )

    private fun problem(block: () -> Unit) = assertThrows(ModProblem::class.java, block).message!!

    @Test
    fun `finds the newest version, follows a redirect and remembers the answer`() {
        answerPackage()
        answer("/file", "", 302, "/real")
        answer("/real", "content")
        var now = 0L
        val store = Thunderstore(base, setOf(base)) { now }
        val version = store.newest("denikson", "BepInExPack_Valheim")
        store.newest("denikson", "BepInExPack_Valheim")
        assertEquals(PackageVersion("denikson", "BepInExPack_Valheim", "5.4.2360", "$base/file"), version)
        store.download(version, dir.resolve("a"), 100)
        assertEquals("content", dir.resolve("a").readText())
        assertEquals(3, asked.size)
        now += 11 * 60_000
        store.newest("denikson", "BepInExPack_Valheim")
        assertEquals(4, asked.size)
    }

    @Test
    fun `goes nowhere it does not trust`() {
        val store = Thunderstore(base, setOf(base))
        fun fetch(url: String) = problem { store.download(PackageVersion("a", "b", "1.0.0", url), dir.resolve("x"), 100) }
        val port = web.address.port
        for (url in listOf("http://localhost:$port/x", "https://127.0.0.1:$port/x", "http://127.0.0.1:1/x", "file:///etc/passwd", "http://user@127.0.0.1:$port/x")) {
            assertTrue("does not trust" in fetch(url), url)
        }
        answer("/away", "", 302, "http://169.254.169.254/latest/")
        assertTrue("does not trust" in fetch("$base/away"))
        answer("/loop", "", 302, "/loop")
        assertTrue("too often" in fetch("$base/loop"))
        assertTrue("does not trust" in problem { Thunderstore().download(PackageVersion("a", "b", "1.0.0", "http://thunderstore.io/x"), dir.resolve("x"), 1) }, "not without HTTPS")
    }

    @Test
    fun `explains what went wrong`() {
        val store = Thunderstore(base, setOf(base))
        fun fetch(path: String) = problem { store.download(PackageVersion("a", "b", "1.0.0", "$base$path"), dir.resolve("x"), 10) }
        answer("/big", "x".repeat(11))
        assertTrue("larger" in fetch("/big"))
        answer("/down", "", 503)
        assertTrue("503" in fetch("/down"))
        answer("/api/experimental/package/a/b/", "<html>")
        assertTrue("understood" in problem { store.newest("a", "b") })
        answer("/api/experimental/package/a/c/", """{"latest":{"namespace":"a","name":"other","version_number":"1.0.0","download_url":"x"}}""")
        assertTrue("understood" in problem { store.newest("a", "c") })
        web.stop(0)
        assertTrue("could not be reached" in problem { store.newest("a", "d") })
    }

    private fun zip(vararg entries: Pair<ZipArchiveEntry, ByteArray>) = dir.resolve("test.zip").also { FakePackages.zip(it, entries.toList()) }
    private fun entry(name: String, mode: Int = 0) = ZipArchiveEntry(name).apply { if (mode != 0) unixMode = mode }

    @Test
    fun `refuses hostile archives before extracting anything`() {
        val small = "x".encodeToByteArray()
        assertTrue("outside" in problem { ZipArchive.open(zip(entry("../../evil") to small)) })
        assertTrue("absolute" in problem { ZipArchive.open(zip(entry("/etc/cron.d/evil") to small)) })
        assertTrue("link" in problem { ZipArchive.open(zip(entry("plugins", 0xA1FF) to "/etc".encodeToByteArray())) })
        assertTrue("link" in problem { ZipArchive.open(zip(entry("pipe", 0x11FF) to small)) })
        assertTrue("twice" in problem { ZipArchive.open(zip(entry("a.dll") to small, entry("a.dll") to small)) })
        assertTrue("suspiciously" in problem { ZipArchive.open(zip(entry("bomb") to ByteArray(5_000_000))) })
        assertTrue("larger than" in problem { ZipArchive.open(zip(entry("a") to ByteArray(3)), ArchiveLimits(archiveBytes = 10)) })
        dir.resolve("text.zip").writeText("this is not a zip")
        assertTrue("damaged" in problem { ZipArchive.open(dir.resolve("text.zip")) })
    }

    @Test
    fun `does not believe the stated size`() {
        val path = zip(entry("a.txt") to ByteArray(500) { (it % 7).toByte() })
        val bytes = path.readBytes()
        // The size in the central directory: 24 bytes after its signature.
        val central = (0 until bytes.size - 4).first { bytes[it] == 0x50.toByte() && bytes[it + 1] == 0x4B.toByte() && bytes[it + 2] == 1.toByte() && bytes[it + 3] == 2.toByte() }
        bytes[central + 24] = 10
        bytes[central + 25] = 0
        path.writeBytes(bytes)
        ZipArchive.open(path).use { zip -> assertTrue("damaged" in problem { zip.extract(mapOf("a.txt" to "a.txt"), Files.createDirectory(dir.resolve("out"))) }) }
        assertTrue(Files.size(dir.resolve("out/a.txt")) <= 11)
    }

    private val packages = FakePackages()
    private fun files(): PlainFiles = PlainFiles(dir, "abc123def456")
    private val game get() = dir.resolve("abc123def456/game")

    @Test
    fun `installs the pack, keeps changed settings and removes files the new version dropped`() {
        val installer = PackInstaller(packages, dir.resolve("staging"))
        assertEquals(BepInExState.NOT_INSTALLED, PackInstaller.state(files()))
        val first = installer.installNewest(files(), emptySet())
        assertEquals(BepInExState.READY, PackInstaller.state(files()))
        assertEquals(4, first.files.size)
        assertTrue(!game.resolve("manifest.json").exists())

        game.resolve("BepInEx/config/BepInEx.cfg").writeText("mine")
        packages.version = "5.4.2400"
        packages.files = FakePackages.pack() + ("BepInExPack_Valheim/BepInEx/core/New.dll" to "new")
        val second = installer.installNewest(files(), first.files.map { it.path }.toSet() + "BepInEx/core/Old.dll" + "BepInEx/config/Old.cfg")
        assertEquals("5.4.2400", second.version)
        assertEquals("mine", game.resolve("BepInEx/config/BepInEx.cfg").readText())
        assertTrue(game.resolve("BepInEx/core/New.dll").exists())
        assertEquals(emptyList<Path>(), Files.list(dir.resolve("staging")).use { it.toList() }, "nothing left behind")
    }

    @Test
    fun `leaves the server alone when the pack is not usable`() {
        val installer = PackInstaller(packages, dir.resolve("staging"))
        installer.installNewest(files(), emptySet())
        packages.files = FakePackages.pack(FakePackages.SCRIPT.replace("DOORSTOP_ENABLED", "DOORSTOP_ON"))
        assertTrue("does not know" in problem { installer.installNewest(files(), emptySet()) })
        packages.files = mapOf("plugins/a.dll" to "x")
        assertTrue("laid out" in problem { installer.installNewest(files(), emptySet()) })
        packages.problem = "Thunderstore could not be reached."
        assertTrue("reached" in problem { installer.installNewest(files(), emptySet()) })
        assertEquals(BepInExState.READY, PackInstaller.state(files()))
        assertEquals(emptyList<Path>(), Files.list(dir.resolve("staging")).use { it.toList() })
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CATO_LIVE_TESTS", matches = "1")
    fun `installs the real newest pack`() {
        val pack = PackInstaller(Thunderstore(), dir.resolve("staging")).installNewest(files(), emptySet())
        assertEquals(BepInExState.READY, PackInstaller.state(files()), pack.version)
    }
}

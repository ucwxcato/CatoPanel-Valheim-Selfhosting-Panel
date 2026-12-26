package dev.catopanel.host

import com.sun.net.httpserver.HttpServer
import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.mods.ArchiveLimits
import dev.catopanel.core.mods.ModRef
import dev.catopanel.core.mods.ModSite
import dev.catopanel.core.mods.ModVersion
import dev.catopanel.host.mods.Hexium
import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.OddVersion
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.mods.ModPlaces
import dev.catopanel.host.mods.Move
import dev.catopanel.host.mods.ModArchive
import dev.catopanel.host.mods.PackInstaller
import dev.catopanel.host.mods.Swap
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
        assertEquals(PackageVersion("denikson", "BepInExPack_Valheim", "5.4.2360", "$base/file", forValheim = false), version)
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
        assertTrue("no such mod" in problem { store.newest("a", "nothing") })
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

    /** Recorded from thunderstore.io on 2026-12-26. */
    @Test
    fun `reads what Thunderstore really answers`() {
        fun recorded(name: String) = Path.of(System.getProperty("catopanel.fixtures"), "thunderstore", name).readText()
        // The server above counts characters, and the answers have others than ASCII.
        fun ascii(text: String) = text.filter { it.code < 128 }
        answer("/api/experimental/package/ValheimModding/Jotunn/", ascii(recorded("package.json")))
        answer("/api/experimental/package/ValheimModding/Jotunn/2.20.0/", ascii(recorded("version.json")))
        val store = Thunderstore(base, setOf(base))
        val newest = store.newest("ValheimModding", "Jotunn")
        assertEquals("2.30.3", newest.version)
        assertEquals(listOf("denikson-BepInExPack_Valheim-5.4.2333"), newest.requires.map { "$it" })
        assertTrue("Libraries" in newest.categories && newest.forValheim && !newest.deprecated)
        val old = store.version("ValheimModding", "Jotunn", "2.20.0")
        assertEquals(listOf("2.20.0", "https://thunderstore.io/package/download/ValheimModding/Jotunn/2.20.0/", "denikson-BepInExPack_Valheim-5.4.2202"), listOf(old.version, old.downloadUrl, "${old.requires.single()}"))
        assertTrue("Libraries" in old.categories)
        assertEquals(newest, store.version("ValheimModding", "Jotunn", "2.30.3"))
        assertEquals(2, asked.size)
    }

    /** Recorded from hexium.gg on 2026-12-26. */
    @Test
    fun `reads what Hexium really answers`() {
        fun recorded(name: String) = Path.of(System.getProperty("catopanel.fixtures"), "hexium", name).readText().filter { it.code < 128 }
        answer("/api/experimental/package/ValheimModding/Jotunn/", recorded("package.json"))
        answer("/api/experimental/package/ValheimModding/Jotunn/2.29.2/", recorded("version.json"))
        val site = Hexium(base, setOf(base))
        val newest = site.newest("ValheimModding", "Jotunn")
        assertEquals(PackageVersion(
            "ValheimModding", "Jotunn", "2.30.3", "https://cdn.hexium.gg/upload/140/2.30.3.zip", listOf(ModRef("denikson", "BepInExPack_Valheim", ModVersion(5, 4, 2360))),
            listOf("Open Source", "Valheim 1.0", "Client (& Server)"), site = ModSite.HEXIUM,
        ), newest)
        assertEquals("https://cdn.hexium.gg/upload/140/2.29.2.zip", site.version("ValheimModding", "Jotunn", "2.29.2").downloadUrl)
        for (url in listOf("https://thunderstore.io/x", "https://evil.hexium.gg/x", "http://cdn.hexium.gg/x")) {
            assertTrue("Hexium sent the panel to an address it does not trust" in problem { Hexium().download(PackageVersion("a", "b", "1.0.0", url), dir.resolve("x"), 1) }, url)
        }
    }

    @Test
    fun `says so when a version is one it cannot compare`() {
        answer("/api/experimental/package/a/b/", """{"latest":{"namespace":"a","name":"b","version_number":"0.1.0-beta.2","download_url":"x"}}""")
        answer("/api/experimental/package/a/c/", """{"latest":{"namespace":"a","name":"c","version_number":"1.0.0","download_url":"x","dependencies":["a-b-0.1.0-beta.2"]}}""")
        val site = Hexium(base, setOf(base))
        assertTrue(assertThrows(OddVersion::class.java) { site.newest("a", "b") }.message!!.startsWith("b 0.1.0-beta.2 has a version number"))
        assertTrue(assertThrows(OddVersion::class.java) { site.newest("a", "c") }.message!!.startsWith("c needs a-b-0.1.0-beta.2, which has"))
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

    /** As the panel does it, without the record it keeps for a crash. */
    private fun PackInstaller.installNewest(files: ServerFiles, previous: Set<String>) = prepareNewest(files, previous).also { Swap.apply(files, it.moves) }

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
    fun `reads an archive's own description, if it has one`() {
        fun inspect(vararg files: Pair<String, String>) = ModArchive.inspect(zip(*files.map { (name, text) -> entry(name) to text.encodeToByteArray() }.toTypedArray()))
        val good = inspect("manifest.json" to "\uFEFF{\"name\":\"Boats\",\"version_number\":\"1.2.3\",\"dependencies\":[\"A-Lib-1.0.0\",\"nonsense\"]}", "a.dll" to "x").manifest!!
        assertEquals(listOf("Boats", "1.2.3", "[A-Lib-1.0.0]"), listOf(good.name, "${good.version}", "${good.requires}"))
        assertEquals(null, inspect("a.dll" to "x").manifest)
        assertEquals(null, inspect("manifest.json" to "{not json", "a.dll" to "x").manifest)
        assertEquals(null, inspect("manifest.json" to "{\"name\":\"../../x\"}", "a.dll" to "x").manifest!!.name)
        assertTrue("BepInEx itself" in problem { inspect(*FakePackages.pack().toList().toTypedArray()) })
    }

    @Test
    fun `a swap that stops anywhere can be taken back`() {
        val files = files()
        fun put(path: String, text: String) = dir.resolve("abc123def456/$path").also { Files.createDirectories(it.parent) }.writeText(text)
        fun all() = Files.walk(dir.resolve("abc123def456")).use { found -> found.filter { Files.isRegularFile(it) }.map { "${dir.relativize(it)}=${it.readText()}".replace('\\', '/') }.sorted().toList() }
        put("game/BepInEx/plugins/A-Mod/a.dll", "old")
        put("game/BepInEx/plugins/A-Mod/mine.txt", "mine")
        put("${Swap.WORK}/new/A-Mod/plugins/a.dll", "new")
        put("${Swap.WORK}/new/A-Mod/config/a.cfg", "new")
        val before = all()
        val retired = ModPlaces.retire(files, "A-Mod", "plugins", true, mapOf("a.dll" to ServerFiles.sha256("old".encodeToByteArray())))
        assertEquals(1, retired.kept)
        val moves = retired.moves + Move("${Swap.WORK}/new/A-Mod/plugins", "game/BepInEx/plugins/A-Mod") + Move("${Swap.WORK}/new/A-Mod/config/a.cfg", "game/BepInEx/config/a.cfg")
        assertEquals(4, moves.size)
        for (done in 0..moves.size) {
            Swap.apply(files, moves.take(done))
            Swap.undo(files, moves)
            assertEquals(before, all(), "after $done")
            Swap.undo(files, moves)
            assertEquals(before, all(), "a second time")
        }
        Swap.apply(files, moves)
        assertEquals("new", game.resolve("BepInEx/plugins/A-Mod/a.dll").readText())
        assertEquals("mine", dir.resolve("abc123def456/mods-disabled/kept.files/A-Mod/plugins/mine.txt").readText())
        assertTrue(!game.resolve("BepInEx/plugins/A-Mod/mine.txt").exists())
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CATO_LIVE_TESTS", matches = "1")
    fun `ThunderstoreLive finds a real mod, its needs and an older version`() {
        val store = Thunderstore()
        val newest = store.newest("ValheimModding", "Jotunn")
        assertTrue(newest.requires.any { it.name == "BepInExPack_Valheim" } && newest.forValheim)
        val old = store.version("ValheimModding", "Jotunn", "2.20.0")
        store.download(old, dir.resolve("mod.zip"), 50_000_000)
        val archive = ModArchive.inspect(dir.resolve("mod.zip"))
        assertEquals("2.20.0", "${archive.manifest!!.version}")
        assertTrue("plugins/Jotunn.dll" in archive.layout.targets.values)
        assertTrue("no such mod" in problem { store.newest("ValheimModding", "NothingLikeThis") })
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CATO_LIVE_TESTS", matches = "1")
    fun `HexiumLive finds a real mod and an older version, also by an author with a hyphen`() {
        val site = Hexium()
        assertTrue(site.newest("ValheimModding", "Jotunn").forValheim)
        site.download(site.version("ValheimModding", "Jotunn", "2.29.2"), dir.resolve("mod.zip"), 50_000_000)
        val archive = ModArchive.inspect(dir.resolve("mod.zip"))
        assertEquals("2.29.2", "${archive.manifest!!.version}")
        assertTrue(archive.layout.targets.values.any { it.endsWith("Jotunn.dll") })
        assertEquals("JC-Modding", site.newest("JC-Modding", "AreaHarvester").namespace)
        assertTrue("Hexium has no such mod" in problem { site.newest("ValheimModding", "NothingLikeThis") })
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CATO_LIVE_TESTS", matches = "1")
    fun `installs the real newest pack`() {
        val pack = PackInstaller(Thunderstore(), dir.resolve("staging")).installNewest(files(), emptySet())
        assertEquals(BepInExState.READY, PackInstaller.state(files()), pack.version)
    }
}

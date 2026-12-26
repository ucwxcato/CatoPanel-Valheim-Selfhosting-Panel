package dev.catopanel.core.mods

import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.launch.InstallFacts
import dev.catopanel.core.launch.LaunchCompiler
import dev.catopanel.core.launch.CompileResult
import dev.catopanel.core.launch.Secret
import dev.catopanel.core.launch.ServerSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArchiveCheckTest {
    private fun file(name: String, size: Long = 10, packed: Long = 10) = ArchiveEntry(name, EntryKind.FILE, size, packed)

    @Test
    fun `accepts an ordinary archive, also with Windows separators`() {
        val ok = checkArchive(listOf(ArchiveEntry("plugins/", EntryKind.DIRECTORY, 0, 0), file("plugins\\a.dll"), file("manifest.json")))
        assertEquals(ArchiveCheck.Ok(mapOf("plugins/a.dll" to 1, "manifest.json" to 2)), ok)
    }

    @Test
    fun `rejects everything that could land outside or hide something`() {
        val bad = listOf(
            listOf(file("../x")), listOf(file("a/../../x")), listOf(file("..\\x")), listOf(file("a/..")), listOf(file("/etc/passwd")),
            listOf(file("\\\\host\\share")), listOf(file("C:\\x")), listOf(file("c:x")), listOf(file("./x")), listOf(file("a//b")),
            listOf(file("a\u0000.txt")), listOf(file("a\nb")), listOf(file("x".repeat(256))), listOf(file("")), listOf(file("/")),
            listOf(ArchiveEntry("link", EntryKind.OTHER, 1, 1)),
            listOf(file("a.dll"), file("A.DLL")), listOf(file("a"), file("a")), listOf(file("a"), file("a/b")), listOf(file("a/b"), file("A")),
            listOf(file("bomb", 200L shl 20, 1L shl 20)), listOf(file("lies", -1)),
            List(9) { file("big$it", 120L shl 20, 100L shl 20) }, List(5001) { file("f$it") }, emptyList(),
        )
        for (entries in bad) assertTrue(checkArchive(entries) is ArchiveCheck.Rejected, entries.take(2).toString())
    }

    private val script = """
        #!/bin/sh
        # export LD_PRELOAD=comment
        export DOORSTOP_ENABLED=1
        export DOORSTOP_TARGET_ASSEMBLY=./BepInEx/core/BepInEx.Preloader.dll
        export LD_LIBRARY_PATH="./doorstop_libs:${'$'}LD_LIBRARY_PATH"
        export LD_PRELOAD="libdoorstop_x64.so:${'$'}LD_PRELOAD"
        export LD_LIBRARY_PATH="./linux64:${'$'}LD_LIBRARY_PATH"
        export SteamAppId=892970
        exec ./valheim_server.x86_64 -name "My server" -password "secret"
    """.trimIndent()

    @Test
    fun `knows the pack's start script and refuses a changed one`() {
        assertEquals(BepInExState.READY, BepInExPack.recognise(script))
        assertEquals(BepInExState.READY, BepInExPack.recognise(script.replace("\n", "\r\n")))
        for ((from, to) in listOf("DOORSTOP_ENABLED" to "DOORSTOP_ENABLE", "./BepInEx/core" to "./BepInEx/new", "export SteamAppId=892970" to "", "892970" to "892970\nexport NEW=1")) {
            assertEquals(BepInExState.UNRECOGNISED, BepInExPack.recognise(script.replace(from, to)), to)
        }
    }

    @Test
    fun `the launch compiler sets what the script sets`() {
        val ready = LaunchCompiler.compile(ServerSettings("A server", "World", Secret("longships")), InstallFacts("abc123def456", bepInEx = BepInExState.READY)) as CompileResult.Ready
        val names = script.lines().filter { it.startsWith("export ") }.map { it.removePrefix("export ").substringBefore('=') }.toSet()
        assertEquals(names, ready.spec.env.keys)
    }

    @Test
    fun `finds the files inside the pack`() {
        val files = setOf("README.md", "BepInExPack_Valheim/BepInEx/core/BepInEx.Preloader.dll", "BepInExPack_Valheim/doorstop_libs/libdoorstop_x64.so", "BepInExPack_Valheim/start_server_bepinex.sh")
        assertEquals("BepInEx/core/BepInEx.Preloader.dll", BepInExPack.layout(files)!!["BepInExPack_Valheim/BepInEx/core/BepInEx.Preloader.dll"])
        assertEquals(3, BepInExPack.layout(files)!!.size)
        assertNull(BepInExPack.layout(files - "BepInExPack_Valheim/start_server_bepinex.sh"))
    }
}

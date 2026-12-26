package dev.catopanel.testkit

import dev.catopanel.core.mods.BepInExPack
import dev.catopanel.core.mods.ModRef
import dev.catopanel.core.mods.ModSite
import dev.catopanel.core.mods.ModVersion
import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.NoSuchPackage
import dev.catopanel.host.mods.PackageSource
import dev.catopanel.host.mods.PackageVersion
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Offers one small BepInEx pack, laid out like the real one, and whatever mods a test adds. */
class FakePackages(private val site: ModSite = ModSite.THUNDERSTORE) : PackageSource {
    @Volatile var version = "5.4.2360"

    /** What the next calls fail with, as if the site were down. */
    @Volatile var problem: String? = null
    @Volatile var files: Map<String, String> = pack()

    private class Offer(val version: PackageVersion, val files: Map<String, String>)
    private val offers = CopyOnWriteArrayList<Offer>()

    /** [ref] is `Author-Name-1.2.3`. Without files it is one DLL that differs from version to version. */
    fun offer(ref: String, vararg requires: String, categories: List<String> = listOf("Server-side"), files: Map<String, String>? = null, deprecated: Boolean = false) {
        val (namespace, name, version) = checkNotNull(ModRef.parse(ref)).let { listOf(it.namespace, it.name, "${it.version}") }
        val manifest = """{"name":"$name","version_number":"$version","dependencies":[${requires.joinToString(",") { "\"$it\"" }}]}"""
        offers += Offer(
            PackageVersion(namespace, name, version, "https://thunderstore.io/$ref", requires.map { checkNotNull(ModRef.parse(it)) }, categories, deprecated, site = site),
            (files ?: mapOf("$name.dll" to "MZ $ref")) + ("manifest.json" to manifest),
        )
    }

    override fun newest(namespace: String, name: String): PackageVersion {
        problem?.let { throw ModProblem(it) }
        if (name == BepInExPack.NAME) return PackageVersion(namespace, name, version, "https://thunderstore.io/fake")
        return offers.map { it.version }.filter { it.namespace == namespace && it.name == name }.maxByOrNull { checkNotNull(ModVersion.parse(it.version)) } ?: missing()
    }

    override fun version(namespace: String, name: String, version: String): PackageVersion {
        problem?.let { throw ModProblem(it) }
        return offers.map { it.version }.firstOrNull { it.namespace == namespace && it.name == name && it.version == version } ?: missing()
    }

    private fun missing(): Nothing = throw NoSuchPackage("${site.title} has no such mod or version. Check the name, capital letters too.")

    override fun download(version: PackageVersion, target: Path, maxBytes: Long) {
        problem?.let { throw ModProblem(it) }
        val content = offers.firstOrNull { it.version == version }?.files ?: files
        zip(target, content.map { (name, text) -> ZipArchiveEntry(name) to text.encodeToByteArray() })
    }

    companion object {
        const val SCRIPT = "export DOORSTOP_ENABLED=1\nexport DOORSTOP_TARGET_ASSEMBLY=./BepInEx/core/BepInEx.Preloader.dll\n" +
            "export LD_LIBRARY_PATH=\"./doorstop_libs:\$LD_LIBRARY_PATH\"\nexport LD_PRELOAD=\"libdoorstop_x64.so:\$LD_PRELOAD\"\n" +
            "export LD_LIBRARY_PATH=\"./linux64:\$LD_LIBRARY_PATH\"\nexport SteamAppId=892970\nexec ./valheim_server.x86_64\n"

        fun pack(script: String = SCRIPT) = mapOf(
            "manifest.json" to "{}",
            "BepInExPack_Valheim/start_server_bepinex.sh" to script,
            "BepInExPack_Valheim/BepInEx/core/BepInEx.Preloader.dll" to "not really a library",
            "BepInExPack_Valheim/BepInEx/config/BepInEx.cfg" to "[Logging]\n",
            "BepInExPack_Valheim/doorstop_libs/libdoorstop_x64.so" to "not really a library",
        )

        fun zip(target: Path, entries: List<Pair<ZipArchiveEntry, ByteArray>>) = ZipArchiveOutputStream(target).use { out ->
            for ((entry, content) in entries) {
                out.putArchiveEntry(entry)
                out.write(content)
                out.closeArchiveEntry()
            }
        }
    }
}

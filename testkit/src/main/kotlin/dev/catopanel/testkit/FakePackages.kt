package dev.catopanel.testkit

import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.PackageSource
import dev.catopanel.host.mods.PackageVersion
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.nio.file.Path

/** Offers one small BepInEx pack, laid out like the real one. */
class FakePackages : PackageSource {
    @Volatile var version = "5.4.2360"

    /** What the next calls fail with, as if Thunderstore were down. */
    @Volatile var problem: String? = null
    @Volatile var files: Map<String, String> = pack()

    override fun newest(namespace: String, name: String): PackageVersion {
        problem?.let { throw ModProblem(it) }
        return PackageVersion(namespace, name, version, "https://thunderstore.io/fake")
    }

    override fun download(version: PackageVersion, target: Path, maxBytes: Long) {
        problem?.let { throw ModProblem(it) }
        zip(target, files.map { (name, text) -> ZipArchiveEntry(name) to text.encodeToByteArray() })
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

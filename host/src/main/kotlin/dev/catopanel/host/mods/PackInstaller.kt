package dev.catopanel.host.mods

import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.mods.ArchiveLimits
import dev.catopanel.core.mods.BepInExPack
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.fs.deleteTree
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class InstalledPack(val version: String, val archiveSha256: String, val files: List<PlacedFile>)

/** Installs the BepInEx pack into a stopped server. Safe to repeat after it was interrupted at any point. */
class PackInstaller(private val source: PackageSource, private val staging: Path, private val limits: ArchiveLimits = ArchiveLimits()) {
    /** [previous] are the files an earlier version put there. Those the new one no longer has are removed. */
    fun installNewest(files: ServerFiles, previous: Set<String>): InstalledPack {
        val work = Files.createDirectories(staging.resolve("pack-${UUID.randomUUID()}"))
        try {
            val version = source.newest(BepInExPack.NAMESPACE, BepInExPack.NAME)
            val archive = work.resolve("pack.zip")
            source.download(version, archive, limits.archiveBytes)
            val unpacked = Files.createDirectory(work.resolve("files"))
            val placed = ZipArchive.open(archive, limits).use { zip ->
                val layout = BepInExPack.layout(zip.files) ?: throw ModProblem("BepInEx pack ${version.version} is not laid out as expected.")
                val script = zip.read(layout.entries.first { it.value == BepInExPack.SCRIPT }.key, 64 * 1024).decodeToString()
                if (BepInExPack.recognise(script) != BepInExState.READY) {
                    throw ModProblem("BepInEx pack ${version.version} starts in a way CatoPanel does not know yet.")
                }
                zip.extract(layout, unpacked)
            }
            // The script goes first and comes back last: without it the pack counts as not installed.
            files.delete("game/${BepInExPack.SCRIPT}")
            for (file in placed.sortedBy { it.path == BepInExPack.SCRIPT }) {
                val target = "game/${file.path}"
                if (BepInExPack.isConfig(file.path) && files.info(target) != null) continue
                files.moveIn(unpacked.resolve(file.path), target)
            }
            for (old in previous - placed.map { it.path }.toSet()) if (!BepInExPack.isConfig(old)) files.delete("game/$old")
            return InstalledPack(version.version, sha256(archive), placed)
        } finally {
            deleteTree(work)
        }
    }

    companion object {
        /** Looks at the disk, because a game update or a person may have changed it. */
        fun state(files: ServerFiles): BepInExState {
            val script = files.read("game/${BepInExPack.SCRIPT}", 64 * 1024) ?: return BepInExState.NOT_INSTALLED
            if (files.info("game/BepInEx/core/BepInEx.Preloader.dll") == null) return BepInExState.NOT_INSTALLED
            return BepInExPack.recognise(script.decodeToString())
        }
    }
}

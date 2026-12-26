package dev.catopanel.host.mods

import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.mods.ArchiveLimits
import dev.catopanel.core.mods.BepInExPack
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.fs.deleteTree
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** @property moves put it in place. Until they are applied, the server still has what it had. */
class PreparedPack(val version: String, val archiveSha256: String, val files: List<PlacedFile>, val moves: List<Move>)

/** Brings the BepInEx pack to a stopped server. */
class PackInstaller(private val source: PackageSource, private val staging: Path, private val limits: ArchiveLimits = ArchiveLimits()) {
    /** [previous] are the files that an earlier version put there. Those the new one no longer has are taken away. */
    fun prepareNewest(files: ServerFiles, previous: Set<String>): PreparedPack {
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
            files.delete(Swap.WORK)
            val coming = placed.map { it.path }.filterNot { BepInExPack.isConfig(it) && files.info("game/$it") != null }
            for (path in coming) files.moveIn(unpacked.resolve(path), "${Swap.WORK}/new/pack/$path")
            val going = (previous + coming).filter { !BepInExPack.isConfig(it) && files.info("game/$it") != null }
            // The script goes first and comes back last: without it the pack counts as not installed.
            val moves = going.sortedBy { it != BepInExPack.SCRIPT }.map { Move("game/$it", "${Swap.WORK}/old/pack/$it") } +
                coming.sortedBy { it == BepInExPack.SCRIPT }.map { Move("${Swap.WORK}/new/pack/$it", "game/$it") }
            return PreparedPack(version.version, sha256(archive), placed, moves)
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

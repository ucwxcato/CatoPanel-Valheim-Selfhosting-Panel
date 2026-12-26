package dev.catopanel.host.mods

import dev.catopanel.core.mods.BepInExPack
import dev.catopanel.core.mods.ModLayout
import dev.catopanel.core.mods.ModRef
import dev.catopanel.core.mods.ModVersion
import dev.catopanel.core.mods.modLayout
import dev.catopanel.host.fs.FileInfo
import dev.catopanel.host.fs.ServerFiles
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.nio.file.Path
import java.security.DigestOutputStream
import java.security.MessageDigest

/** What the author wrote into the archive. Null values are missing or make no sense. */
class ModManifest(val name: String?, val version: ModVersion?, val requires: List<ModRef>)

/** What an archive would bring. Nothing of it has been unpacked. */
class ModArchive(val sha256: String, val layout: ModLayout, val manifest: ModManifest?) {
    @Serializable private class Manifest(val name: String = "", @SerialName("version_number") val version: String = "", val dependencies: List<String> = emptyList())

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        fun inspect(archive: Path): ModArchive = ZipArchive.open(archive).use { zip ->
            if (BepInExPack.layout(zip.files) != null) throw ModProblem("This is BepInEx itself. The panel installs and updates it for you.")
            ModArchive(sha256(archive), modLayout(zip.files), if ("manifest.json" in zip.files) manifest(zip.read("manifest.json", 256 * 1024)) else null)
        }

        private fun manifest(bytes: ByteArray): ModManifest? = try {
            // Many are saved with a byte order mark.
            val read = JSON.decodeFromString<Manifest>(bytes.decodeToString().removePrefix("\uFEFF"))
            ModManifest(read.name.takeIf(ModRef::isName), ModVersion.parse(read.version), read.dependencies.mapNotNull(ModRef::parse).filter { it.version != null })
        } catch (_: SerializationException) {
            null
        }
    }
}

/** Where the files of one mod are. [AREAS] are folders of its own; its configs lie among everyone's. */
object ModPlaces {
    val AREAS = listOf("plugins", "patchers")
    const val CONFIG = "game/BepInEx/config"
    private const val KEPT = "mods-disabled/kept.files" // No mod can have this name: it has a dot

    fun folder(key: String, area: String, enabled: Boolean) = if (enabled) "game/BepInEx/$area/$key" else "mods-disabled/$key/$area"

    /**
     * Takes a mod's folder away. Files in it that are not [recorded], or not as they were, belong to somebody:
     * they are kept where the game does not load them.
     *
     * @param before moves that come first and are not made yet
     */
    fun retire(files: ServerFiles, key: String, area: String, enabled: Boolean, recorded: Map<String, String>, before: List<Move> = emptyList()): Retired {
        val folder = folder(key, area, enabled)
        if (files.info(folder) == null) return Retired(emptyList(), 0)
        val all = inside(files, folder)
        val foreign = all.keys.filter { path -> recorded[path]?.let { it != hash(files, "$folder/$path") } ?: true }
        val old = "${Swap.WORK}/old/${if (enabled) "on" else "off"}/$key/$area"
        if (foreign.isEmpty()) return Retired(listOf(Move(folder, old)), 0)
        val kept = generateSequence(1) { it + 1 }.map { if (it == 1) "$KEPT/$key" else "$KEPT/$key-$it" }
            .first { kept -> files.info("$kept/$area") == null && before.none { it.to.startsWith("$kept/$area") } }
        if (foreign.size == all.size) return Retired(listOf(Move(folder, "$kept/$area")), foreign.size)
        return Retired(listOf(Move(folder, old)) + foreign.map { Move("$old/$it", "$kept/$area/$it") }, foreign.size)
    }

    /** Ordinary files at any depth, by their path below [folder]. Links are not followed and not listed. */
    fun inside(files: ServerFiles, folder: String): Map<String, FileInfo> = buildMap {
        val waiting = ArrayDeque(listOf(""))
        while (waiting.isNotEmpty()) {
            val at = waiting.removeFirst()
            for ((name, info) in files.list((folder + "/" + at).removeSuffix("/")).orEmpty()) {
                if (info == null) continue
                if (size > MAX_FILES) throw ModProblem("There are too many files in $folder.")
                if (info.folder) waiting += "$at$name/" else put(at + name, info)
            }
        }
    }

    /** Null if there is no such file. */
    fun hash(files: ServerFiles, path: String): String? {
        val hash = MessageDigest.getInstance("SHA-256")
        return if (files.copyTo(path, DigestOutputStream(OutputStream.nullOutputStream(), hash))) hash.digest().hex() else null
    }

    private const val MAX_FILES = 20_000
}

class Retired(val moves: List<Move>, val kept: Int)

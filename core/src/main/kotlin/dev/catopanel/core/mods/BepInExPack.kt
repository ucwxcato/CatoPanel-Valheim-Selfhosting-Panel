package dev.catopanel.core.mods

import dev.catopanel.core.launch.BepInExState

/** Knows the one pack that CatoPanel installs by itself: how it is packed and how it wants to be started. */
object BepInExPack {
    const val NAMESPACE = "denikson"
    const val NAME = "BepInExPack_Valheim"
    const val SCRIPT = "start_server_bepinex.sh"
    private const val FOLDER = "$NAME/"
    private val REQUIRED = listOf("BepInEx/core/BepInEx.Preloader.dll", "doorstop_libs/libdoorstop_x64.so", SCRIPT)

    /**
     * What the pack's own start script exports, in order. LaunchCompiler sets the same variables.
     * A pack that wants anything else would start wrongly, so it is not used.
     */
    private val KNOWN = listOf(
        "DOORSTOP_ENABLED=1",
        "DOORSTOP_TARGET_ASSEMBLY=./BepInEx/core/BepInEx.Preloader.dll",
        "LD_LIBRARY_PATH=./doorstop_libs:\$LD_LIBRARY_PATH",
        "LD_PRELOAD=libdoorstop_x64.so:\$LD_PRELOAD",
        "LD_LIBRARY_PATH=./linux64:\$LD_LIBRARY_PATH",
        "SteamAppId=892970",
    )

    /** Maps files in the archive to their place in the game folder. Null if this is not the pack. */
    fun layout(files: Set<String>): Map<String, String>? {
        val inside = files.filter { it.startsWith(FOLDER) }.associateWith { it.removePrefix(FOLDER) }
        return inside.takeIf { it.values.containsAll(REQUIRED) }
    }

    /** Only reads the script. It is never run: it ends in a server name and password of its own. */
    fun recognise(script: String): BepInExState {
        val exports = script.lines().map { it.trim() }.filter { it.startsWith("export ") }
            .map { it.removePrefix("export ").trim().replace("\"", "") }
        return if (exports == KNOWN) BepInExState.READY else BepInExState.UNRECOGNISED
    }

    /** Settings the owner may have changed. An update keeps them. */
    fun isConfig(target: String) = target.startsWith("BepInEx/config/")
}

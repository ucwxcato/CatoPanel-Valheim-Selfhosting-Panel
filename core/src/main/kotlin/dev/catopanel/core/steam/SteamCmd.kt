package dev.catopanel.core.steam

import dev.catopanel.core.logs.ConsoleText

/** [phase] is SteamCMD's own wording, such as "downloading". */
data class SteamProgress(val phase: String, val percent: Double)

/** Reads one run of SteamCMD. Its exit code alone is not proof of anything. */
class SteamOutput {
    var progress: SteamProgress? = null
        private set
    var installed = false
        private set
    var errorCode: String? = null
        private set

    fun line(raw: String) {
        val text = ConsoleText.withoutColour(raw)
        PROGRESS.find(text)?.let { progress = SteamProgress(it.groupValues[1].trim(), it.groupValues[2].toDouble().coerceIn(0.0, 100.0)) }
        if (SUCCESS in text) installed = true
        FAILED.find(text)?.let { errorCode = it.groupValues[1] }
    }

    companion object {
        const val APP = "896660"
        private const val SUCCESS = "Success! App '$APP' fully installed."
        private val PROGRESS = Regex("""Update state \(0x[0-9a-f]+\) ([^,]+), progress: (\d+(?:\.\d+)?) \(""")
        private val FAILED = Regex("""Error! App '$APP' state is (0x[0-9A-Fa-f]+) after update job""")
    }
}

data class AppManifest(val complete: Boolean, val build: String?) {
    companion object {
        const val FILE = "steamapps/appmanifest_${SteamOutput.APP}.acf"

        fun parse(text: String): AppManifest {
            fun value(name: String) = Regex("""(?m)^\t"$name"\t+"(\d+)"\s*$""").find(text)?.groupValues?.get(1)
            // 4 is "fully installed" and nothing else. Any other bit means work is left.
            return AppManifest(value("StateFlags") == "4", value("buildid"))
        }
    }
}

/** [retry] is true when trying again by itself can help. [message] is shown to users. */
data class SteamFailure(val code: String, val message: String, val retry: Boolean)

/** Null when the game is completely installed. */
fun judgeInstall(exitCode: Int?, output: SteamOutput, manifest: AppManifest?, hasBinary: Boolean, freeBytes: Long): SteamFailure? {
    val free = "%.1f GB".format(java.util.Locale.ROOT, freeBytes / 1e9)
    return when {
        exitCode == 75 -> SteamFailure("LOCKED", "The server was running or another update was using its files.", false)
        output.errorCode == "0x202" -> SteamFailure("0x202", "Steam stopped with 0x202, which often means the disk is full. $free is free.", false)
        output.errorCode == "0x602" -> SteamFailure("0x602", "Steam stopped with 0x602, which often means it cannot write to the server folder. $free is free.", false)
        output.errorCode != null -> SteamFailure(output.errorCode!!, "Steam stopped with ${output.errorCode}. $free is free.", true)
        exitCode != 0 -> SteamFailure("EXIT", if (exitCode == null) "SteamCMD was interrupted." else "SteamCMD stopped with exit code $exitCode.", true)
        !output.installed -> SteamFailure("NO_SUCCESS", "SteamCMD ended without saying that the game is installed.", true)
        manifest?.complete != true -> SteamFailure("INCOMPLETE", "Steam's own record says that the install is not complete.", true)
        !hasBinary -> SteamFailure("NO_BINARY", "The server program is missing after the install.", true)
        else -> null
    }
}

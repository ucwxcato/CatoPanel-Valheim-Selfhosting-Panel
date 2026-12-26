package dev.catopanel.core.launch

import java.security.MessageDigest
import java.util.Collections
import java.util.SortedMap
import java.util.TreeMap

sealed interface CompileResult {
    data class Invalid(val errors: List<SettingsIssue>) : CompileResult
    data class Ready(val spec: LaunchSpec, val warnings: List<SettingsIssue>) : CompileResult
}

/** Exactly what the game is started with. Holds the password, so [toString] shows only the redacted form. */
class LaunchSpec(argv: List<String>, env: Map<String, String>) {
    val argv: List<String> = Collections.unmodifiableList(ArrayList(argv))
    val env: SortedMap<String, String> = Collections.unmodifiableSortedMap(TreeMap(env))

    /** Hash of the launch file. Keep it on the server: a short password could be guessed from it. */
    val sha256: String =
        MessageDigest.getInstance("SHA-256").digest(LaunchFile.encode(this)).joinToString("") { "%02x".format(it) }

    val redactedArgv: List<String>
        get() = argv.mapIndexed { i, arg -> if (i > 0 && argv[i - 1] == "-password") Secret.MASK else arg }

    /** One line for people to read, quoted as a shell would need it. Never run this. */
    fun redactedCommand(): String =
        (env.map { (name, value) -> "$name=${quote(value)}" } + redactedArgv.map(::quote)).joinToString(" ")

    /** The same in parts that belong together: each variable, the program, and each flag with its values. */
    fun redactedParts(): List<String> {
        val parts = env.mapTo(mutableListOf()) { (name, value) -> "$name=${quote(value)}" }
        // Validation keeps values from starting with a dash, so only flags do.
        for ((i, arg) in redactedArgv.withIndex()) if (i < 2 || arg.startsWith("-")) parts += quote(arg) else parts[parts.lastIndex] += " " + quote(arg)
        return parts
    }

    override fun toString() = "LaunchSpec(${redactedCommand()})"
    override fun equals(other: Any?) = other is LaunchSpec && other.argv == argv && other.env == env
    override fun hashCode() = 31 * argv.hashCode() + env.hashCode()

    private fun quote(text: String) =
        if (text == Secret.MASK || PLAIN.matches(text)) text else "'" + text.replace("'", "'\\''") + "'"

    private companion object {
        val PLAIN = Regex("[A-Za-z0-9_./:=-]+")
    }
}

/** The only place launch arguments are built. No I/O: the same input always gives the same bytes. */
object LaunchCompiler {
    const val BINARY = "./valheim_server.x86_64"

    fun compile(settings: ServerSettings, install: InstallFacts): CompileResult {
        val checked = validate(settings, install)
        if (checked.errors.isNotEmpty()) return CompileResult.Invalid(checked.errors)
        return CompileResult.Ready(LaunchSpec(arguments(settings, install), environment(settings.runner)), checked.warnings)
    }

    private fun arguments(s: ServerSettings, install: InstallFacts) = buildList {
        fun flag(name: String, value: Any) { add(name); add(value.toString()) }

        add(BINARY)
        flag("-name", s.name.trim())
        flag("-port", s.port)
        flag("-world", s.world)
        flag("-password", s.password.reveal())
        flag("-savedir", "${install.serversRoot}/${install.serverId}/save")
        flag("-public", if (s.public) 1 else 0)
        if (s.crossplay) {
            add("-crossplay")
            flag("-instanceid", s.instanceId ?: install.serverId)
        }
        flag("-saveinterval", s.saveIntervalSeconds)
        flag("-backups", s.backups)
        flag("-backupshort", s.backupShortSeconds)
        flag("-backuplong", s.backupLongSeconds)

        // The game applies these from left to right: a reset wipes earlier flags and a preset overwrites modifiers.
        val rules = s.worldRules as? WorldRules.Managed ?: return@buildList
        add("-resetmodifiers")
        flag("-preset", rules.preset.arg)
        for (modifier in Modifier.entries) {
            val value = rules.modifiers[modifier] ?: continue
            flag("-modifier", modifier.arg)
            add(value.arg)
        }
        for (key in WorldKey.entries) if (key in rules.keys) flag("-setkey", key.arg)
    }

    private fun environment(runner: Runner): Map<String, String> = when (runner) {
        Runner.VANILLA -> mapOf("LD_LIBRARY_PATH" to "./linux64", "SteamAppId" to "892970")
        Runner.BEPINEX -> mapOf(
            "DOORSTOP_ENABLED" to "1",
            "DOORSTOP_TARGET_ASSEMBLY" to "./BepInEx/core/BepInEx.Preloader.dll",
            "LD_LIBRARY_PATH" to "./doorstop_libs:./linux64",
            "LD_PRELOAD" to "libdoorstop_x64.so",
            "SteamAppId" to "892970",
        )
    }
}

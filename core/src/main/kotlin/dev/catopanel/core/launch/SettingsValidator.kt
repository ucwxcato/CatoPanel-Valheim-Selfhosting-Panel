package dev.catopanel.core.launch

internal class Validation(val errors: List<SettingsIssue>, val warnings: List<SettingsIssue>)

private val WORLD_NAME = Regex("[A-Za-z0-9_ -]{1,32}")
private val INSTANCE_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** Line breaks beyond ASCII, and characters that make text display in another order than it is stored. */
private val DECEPTIVE = setOf('\u2028', '\u2029') + ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

internal fun validate(settings: ServerSettings, install: InstallFacts): Validation {
    val errors = mutableListOf<SettingsIssue>()
    val warnings = mutableListOf<SettingsIssue>()
    fun error(field: String, code: String, message: String) { errors += SettingsIssue(field, code, message) }
    fun warn(field: String, code: String, message: String) { warnings += SettingsIssue(field, code, message) }

    /** False if the text cannot be passed to the game at all, which makes later rules pointless. */
    fun usable(field: String, label: String, text: String): Boolean {
        when {
            text.any { it.isISOControl() || it in DECEPTIVE } || !text.isValidUnicode() ->
                error(field, "invalid_characters", "$label contains a line break or a hidden character.")
            text.startsWith("-") -> error(field, "leading_dash", "$label cannot start with a dash.")
            else -> return true
        }
        return false
    }
    fun range(field: String, label: String, value: Int, allowed: IntRange) {
        if (value !in allowed) error(field, "out_of_range", "$label must be from ${allowed.first} to ${allowed.last}.")
    }

    val name = settings.name.trim()
    // Check the untrimmed text: trim() would hide a trailing newline.
    if (usable("name", "Server name", settings.name) && usable("name", "Server name", name)) {
        if (name.codePointCount(0, name.length) !in 1..64) error("name", "length", "Server name must have 1 to 64 characters.")
    }
    if (usable("world", "World name", settings.world)) {
        val world = settings.world
        if (!WORLD_NAME.matches(world) || world != world.trim()) {
            error("world", "invalid_world", "World name must have 1 to 32 letters, digits, spaces, _ or -, with no space at either end.")
        }
    }
    settings.instanceId?.let {
        if (usable("instanceId", "Instance ID", it) && !INSTANCE_ID.matches(it)) {
            error("instanceId", "invalid_instance", "Instance ID must have 1 to 64 letters, digits, _ or -.")
        }
    }

    val password = settings.password.reveal()
    if (usable("password", "Password", password)) {
        if (password.codePointCount(0, password.length) !in 5..64) {
            error("password", "length", "Password must have 5 to 64 characters.")
        } else {
            // The guide only forbids the server name. The others would show the password in the redacted command.
            val visible = listOf("server name" to name, "world name" to settings.world, "instance ID" to settings.instanceId.orEmpty())
            visible.firstOrNull { password.lowercase() in it.second.lowercase() }?.let {
                error("password", "in_visible_text", "Password cannot be part of the ${it.first}.")
            }
        }
    }

    range("port", "Port", settings.port, 1024..65534)
    listOf(settings.port, settings.port + 1).firstOrNull { it in install.portsInUse }?.let {
        error("port", "port_in_use", "Port $it belongs to another server. Each server needs its port and the next one.")
    }

    range("saveIntervalSeconds", "Save interval", settings.saveIntervalSeconds, 60..86400)
    if (settings.saveIntervalSeconds in 3601..86400) {
        warn("saveIntervalSeconds", "long_save_interval", "A crash can lose everything since the last save, more than an hour here.")
    }
    range("backups", "Number of backups", settings.backups, 0..100)
    range("backupShortSeconds", "First backup interval", settings.backupShortSeconds, 60..2_592_000)
    range("backupLongSeconds", "Later backup interval", settings.backupLongSeconds, 60..2_592_000)

    (settings.worldRules as? WorldRules.Managed)?.modifiers?.forEach { (modifier, value) ->
        if (value !in modifier.values) errors += unknownName("worldRules.modifiers.${modifier.arg}", "value", value.arg, modifier.values)
    }

    if (settings.runner == Runner.BEPINEX) when (install.bepInEx) {
        BepInExState.READY -> Unit
        BepInExState.NOT_INSTALLED -> error("runner", "bepinex_missing", "Install the BepInEx pack first.")
        BepInExState.UNRECOGNISED ->
            error("runner", "bepinex_unrecognised", "This BepInEx pack starts in a way CatoPanel does not know. Use Vanilla or another pack version.")
    }
    if (settings.crossplay && settings.runner == Runner.BEPINEX && install.clientMods.isNotEmpty()) {
        warn(
            "crossplay", "crossplay_client_mods",
            "Console players cannot install mods, and these may need them: ${install.clientMods.sorted().joinToString()}.",
        )
    }
    return Validation(errors, warnings)
}

/** A lone half of a surrogate pair cannot be written as UTF-8, so it would not survive the round trip. */
private fun String.isValidUnicode() = encodeToByteArray().decodeToString() == this

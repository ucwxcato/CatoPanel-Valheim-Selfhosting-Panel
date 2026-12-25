package dev.catopanel.core.launch

/** Null means the setting was not there. For the password both sides are masked. */
data class FieldChange(val field: String, val before: String?, val after: String?)

enum class Impact(val typeServerName: Boolean) {
    RESTART(false),
    CONNECTIVITY(false),
    WORLD(true),
    WORLD_CONVERSION(true),
}

data class SettingsReview(val changes: List<FieldChange>, val impacts: Set<Impact>)

/**
 * Compares the applied settings, or null before the first apply, with new ones.
 * [restartNeeded] is true when the server runs with another launch file than the new settings give.
 */
fun reviewSettings(old: ServerSettings?, new: ServerSettings, install: InstallFacts, restartNeeded: Boolean): SettingsReview {
    val before = old?.let(::fields).orEmpty()
    val after = fields(new)
    val changes = buildList {
        for (field in after.keys + before.keys) {
            if (before[field] != after[field]) add(FieldChange(field, before[field], after[field]))
        }
        if (old?.password != new.password) add(FieldChange("password", old?.let { Secret.MASK }, Secret.MASK))
    }
    val worldOnDisk = install.worlds[new.world]
    val impacts = buildSet {
        if (restartNeeded) add(Impact.RESTART)
        if (old != null) {
            if (old.port != new.port || old.password != new.password || old.crossplay != new.crossplay || old.public != new.public) {
                add(Impact.CONNECTIVITY)
            }
            if (old.world != new.world || old.worldRules != new.worldRules) add(Impact.WORLD)
        } else if (worldOnDisk != null && new.worldRules is WorldRules.Managed) {
            // The first apply for a world copied in from elsewhere replaces the rules saved in it.
            add(Impact.WORLD)
        }
        if (worldOnDisk == WorldFormat.LEGACY) add(Impact.WORLD_CONVERSION)
    }
    return SettingsReview(changes, impacts)
}

private fun fields(s: ServerSettings): Map<String, String> = buildMap {
    put("name", s.name)
    put("world", s.world)
    put("port", s.port.toString())
    put("public", s.public.toString())
    put("crossplay", s.crossplay.toString())
    s.instanceId?.let { put("instanceId", it) }
    put("saveIntervalSeconds", s.saveIntervalSeconds.toString())
    put("backups", s.backups.toString())
    put("backupShortSeconds", s.backupShortSeconds.toString())
    put("backupLongSeconds", s.backupLongSeconds.toString())
    put("runner", s.runner.name)
    when (val rules = s.worldRules) {
        WorldRules.Unmanaged -> put("worldRules", "unmanaged")
        is WorldRules.Managed -> {
            put("worldRules", "managed")
            put("worldRules.preset", rules.preset.arg)
            for ((modifier, value) in rules.modifiers.toSortedMap()) put("worldRules.modifiers.${modifier.arg}", value.arg)
            for (key in rules.keys.sorted()) put("worldRules.keys.${key.arg}", "on")
        }
    }
}

package dev.catopanel.core.launch

/** Reads rules sent as text. The game accepts any key without a warning, so unknown names are caught here. */
fun parseWorldRules(preset: String, modifiers: Map<String, String>, keys: Collection<String>): Outcome<WorldRules.Managed> {
    val errors = mutableListOf<SettingsIssue>()
    fun <T : GameName> find(field: String, kind: String, text: String, options: List<T>): T? =
        options.firstOrNull { it.arg == text } ?: null.also { errors += unknownName(field, kind, text, options) }

    val knownPreset = find("worldRules.preset", "preset", preset, Preset.entries)
    val knownModifiers = modifiers.mapNotNull { (name, value) ->
        find("worldRules.modifiers", "modifier", name, Modifier.entries)?.let { modifier ->
            find("worldRules.modifiers.${modifier.arg}", "value", value, modifier.values)?.let { modifier to it }
        }
    }.toMap()
    val knownKeys = keys.mapNotNull { find("worldRules.keys", "world key", it, WorldKey.entries) }.toSet()
    if (knownPreset == null || errors.isNotEmpty()) return Outcome.Invalid(errors)
    return Outcome.Ok(WorldRules.Managed(knownPreset, knownModifiers, knownKeys))
}

internal fun unknownName(field: String, kind: String, text: String, options: List<GameName>): SettingsIssue {
    val shown = text.filterNot { it.isISOControl() }.take(40)
    val names = options.map { it.arg }
    val hint = closest(text, names)?.let { "Did you mean \"$it\"?" } ?: "Use one of: ${names.joinToString()}."
    return SettingsIssue(field, "unknown_name", "Unknown $kind \"$shown\". $hint")
}

private fun closest(text: String, names: List<String>): String? {
    val typed = text.take(40).lowercase().filter { it.isLetterOrDigit() }
    if (typed.length < 3) return null
    names.firstOrNull { it == typed }?.let { return it }
    // "firehazards" means "fire", though it is many edits away.
    names.filter { typed.startsWith(it) || it.startsWith(typed) }.maxByOrNull { it.length }?.let { return it }
    return names.map { it to editDistance(typed, it) }.filter { it.second <= 2 }.minByOrNull { it.second }?.first
}

private fun editDistance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val next = IntArray(b.length + 1)
        next[0] = i
        for (j in 1..b.length) {
            next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        row = next
    }
    return row[b.length]
}

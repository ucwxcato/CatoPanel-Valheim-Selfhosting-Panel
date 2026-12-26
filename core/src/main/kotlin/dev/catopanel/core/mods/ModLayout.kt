package dev.catopanel.core.mods

/** @property targets archive file to its place: `plugins/…`, `patchers/…` or `config/…`; [skipped] stays out. Texts about the mod are in neither */
data class ModLayout(val targets: Map<String, String>, val skipped: List<String>)

/**
 * Where the files of a mod archive belong. Authors pack in many ways, and mod managers for the game look for the known
 * folder names at any depth, so this does too: `BetterArchery/plugins/a.dll` goes to plugins. Files outside of them
 * lie beside the mod's DLL, which often reads them from there.
 *
 * `plugins` and `patchers` stand for the mod's own folder in each of them. `config` is shared by all mods.
 */
fun modLayout(files: Set<String>): ModLayout {
    val targets = LinkedHashMap<String, String>()
    val skipped = ArrayList<String>()
    val taken = HashSet<String>()
    for (file in files) {
        if (isAbout(file)) continue
        val parts = file.split('/')
        val folders = parts.dropLast(1).map { it.lowercase() }
        val at = folders.indexOfFirst { it in KNOWN }
        val target = when {
            at >= 0 -> parts.drop(at + 1).joinToString("/", "${folders[at]}/")
            // Not a mod's business: BepInEx itself and the like.
            "bepinex" in folders || "core" == folders.firstOrNull() -> null
            else -> "plugins/${withoutWrapper(files, parts).joinToString("/")}"
        }
        if (target != null && taken.add(target.lowercase())) targets[file] = target else skipped += file
    }
    return ModLayout(targets, skipped)
}

private val KNOWN = setOf("plugins", "patchers", "config")

/** One folder around everything is only packaging. */
private fun withoutWrapper(files: Set<String>, parts: List<String>): List<String> {
    if (parts.size < 2) return parts
    val rest = files.filterNot(::isAbout)
    return if (rest.all { it.startsWith("${parts[0]}/") }) parts.drop(1) else parts
}

/** Text about the mod at the top of the archive, which Thunderstore asks for. */
private fun isAbout(file: String): Boolean {
    val name = file.lowercase()
    return '/' !in name && (name in setOf("manifest.json", "icon.png") || name.endsWith(".md") || name.substringBefore('.') in setOf("readme", "changelog", "license"))
}

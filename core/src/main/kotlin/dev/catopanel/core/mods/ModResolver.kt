package dev.catopanel.core.mods

/** A mod that a server has. [requires] are its dependencies with the least version each. */
data class HeldMod(val key: String, val version: ModVersion?, val enabled: Boolean, val requires: List<ModRef> = emptyList())

data class OfferedMod(val ref: ModRef, val requires: List<ModRef>)

enum class StepKind { INSTALL, UPDATE, ENABLE }

/** [ref] always has a version, except when an unversioned mod is only switched on. */
data class ModStep(val kind: StepKind, val ref: ModRef, val from: ModVersion?, val neededBy: String?)

data class Resolution(val steps: List<ModStep>, val problems: List<String>)

private const val PACK = "${BepInExPack.NAMESPACE}-${BepInExPack.NAME}"

/**
 * Works out what has to change so that [wanted] can work: everything it needs, and what that needs. If several mods
 * need the same one, the highest version that any of them asks for is taken. Nothing is ever made older.
 *
 * @param offer looks a version up; null if there is no such thing
 */
fun resolveMods(wanted: OfferedMod, held: Map<String, HeldMod>, offer: (ModRef) -> OfferedMod?): Resolution {
    val chosen = LinkedHashMap<String, OfferedMod>()
    val neededBy = HashMap<String, String?>()
    val problems = LinkedHashSet<String>()
    chosen[wanted.ref.key] = wanted
    neededBy[wanted.ref.key] = null
    val waiting = ArrayDeque(listOf(wanted))
    val switched = LinkedHashMap<String, HeldMod>()
    var asked = 0
    while (waiting.isNotEmpty()) {
        val mod = waiting.removeFirst()
        for (need in mod.requires) {
            val key = need.key
            val least = need.version ?: continue
            val have = held[key]
            if (key == PACK) {
                when {
                    have == null -> problems += "BepInEx is not installed on this server, so no mod is loaded."
                    have.version != null && have.version < least -> problems += "${mod.ref.name} was made for BepInEx $least or newer, and this server has ${have.version}. Update BepInEx."
                }
                continue
            }
            // Two mods that need each other end here.
            val before = chosen[key]
            if (before != null && (key == wanted.ref.key || checkNotNull(before.ref.version) >= least)) {
                if (checkNotNull(before.ref.version) < least) problems += "${mod.ref.name} needs ${need.name} $least or newer."
                continue
            }
            if (before == null && have != null && (have.version == null || have.version >= least)) {
                if (have.version == null) problems += "${mod.ref.name} needs ${need.name} $least. Which version you have is not known."
                if (switched.put(key, have) == null) {
                    neededBy.putIfAbsent(key, mod.ref.name)
                    // What it needs may have been removed or switched off since.
                    waiting += OfferedMod(ModRef(need.namespace, need.name, have.version), have.requires)
                }
                continue
            }
            if (++asked > MAX_LOOKUPS) return Resolution(emptyList(), listOf("This mod needs too many others."))
            val found = offer(need)
            if (found == null) {
                problems += "${mod.ref.name} needs ${need.name} $least, which could not be found on Thunderstore."
                continue
            }
            chosen[key] = found
            neededBy.putIfAbsent(key, mod.ref.name)
            waiting += found
        }
    }
    val steps = chosen.values.map { mod ->
        val have = held[mod.ref.key]
        ModStep(if (have == null) StepKind.INSTALL else StepKind.UPDATE, mod.ref, have?.version, neededBy[mod.ref.key])
    } + switched.values.filter { !it.enabled && it.key !in chosen }.map { have ->
        ModStep(StepKind.ENABLE, ModRef(have.key.substringBefore('-'), have.key.substringAfter('-'), have.version), have.version, neededBy[have.key])
    }
    // What others need comes first.
    return Resolution(steps.reversed(), problems.toList())
}

private const val MAX_LOOKUPS = 60

/** What keeps an enabled mod from working, for the list. */
fun modProblems(mod: HeldMod, held: Map<String, HeldMod>): List<String> = if (!mod.enabled) emptyList() else mod.requires.mapNotNull { need ->
    val have = held[need.key]
    val name = if (need.key == PACK) "BepInEx" else need.name
    when {
        have == null -> "Needs $name, which is not installed."
        !have.enabled -> "Needs $name, which is off."
        have.version != null && need.version != null && have.version < need.version -> "Needs $name ${need.version} or newer. This server has ${have.version}."
        else -> null
    }
}

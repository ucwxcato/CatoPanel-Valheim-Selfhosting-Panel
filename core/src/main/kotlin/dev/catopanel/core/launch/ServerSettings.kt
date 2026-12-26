package dev.catopanel.core.launch

/** A value that must not appear in logs, diffs or errors. Only [reveal] returns it. */
class Secret(private val value: String) {
    fun reveal(): String = value
    override fun equals(other: Any?) = other is Secret && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = MASK

    companion object {
        const val MASK = "********"
    }
}

data class ServerSettings(
    val name: String,
    val world: String,
    val password: Secret,
    val port: Int = 2456,
    val public: Boolean = true,
    val crossplay: Boolean = false,
    /** Null means the server ID, which is already unique. Only used with crossplay. */
    val instanceId: String? = null,
    val saveIntervalSeconds: Int = 1800,
    val backups: Int = 4,
    val backupShortSeconds: Int = 7200,
    val backupLongSeconds: Int = 43200,
    val worldRules: WorldRules = WorldRules.Unmanaged,
    /** New servers get the newest BepInEx pack unless the owner picks Vanilla. */
    val runner: Runner = Runner.BEPINEX,
)

enum class Runner { VANILLA, BEPINEX }

sealed interface WorldRules {
    /** Sends no rule flags, so the world keeps whatever rules it has saved. */
    data object Unmanaged : WorldRules

    data class Managed(
        val preset: Preset = Preset.NORMAL,
        val modifiers: Map<Modifier, ModifierValue> = emptyMap(),
        val keys: Set<WorldKey> = emptySet(),
    ) : WorldRules
}

/** A name the game accepts on its command line. The declaration order is the order flags are sent in. */
sealed interface GameName {
    val arg: String
}

enum class Preset(override val arg: String) : GameName {
    NORMAL("normal"),
    CASUAL("casual"),
    EASY("easy"),
    HARD("hard"),
    HARDCORE("hardcore"),
    IMMERSIVE("immersive"),
    HAMMER("hammer"),
}

enum class ModifierValue(override val arg: String) : GameName {
    NONE("none"),
    CASUAL("casual"),
    VERY_EASY("veryeasy"),
    EASY("easy"),
    HARD("hard"),
    VERY_HARD("veryhard"),
    HARDCORE("hardcore"),
    MUCH_LESS("muchless"),
    LESS("less"),
    MORE("more"),
    MUCH_MORE("muchmore"),
    MOST("most"),
}

enum class Modifier(override val arg: String, vararg values: ModifierValue) : GameName {
    COMBAT("combat", ModifierValue.VERY_EASY, ModifierValue.EASY, ModifierValue.HARD, ModifierValue.VERY_HARD),
    DEATH_PENALTY(
        "deathpenalty",
        ModifierValue.CASUAL, ModifierValue.VERY_EASY, ModifierValue.EASY, ModifierValue.HARD, ModifierValue.HARDCORE,
    ),
    RESOURCES(
        "resources",
        ModifierValue.MUCH_LESS, ModifierValue.LESS, ModifierValue.MORE, ModifierValue.MUCH_MORE, ModifierValue.MOST,
    ),
    RAIDS(
        "raids",
        ModifierValue.NONE, ModifierValue.MUCH_LESS, ModifierValue.LESS, ModifierValue.MORE, ModifierValue.MUCH_MORE,
    ),
    PORTALS("portals", ModifierValue.CASUAL, ModifierValue.HARD, ModifierValue.VERY_HARD),
    ;

    val values: List<ModifierValue> = values.toList()
}

/** Undocumented keys are missing from Iron Gate's manual, but the game's own presets use them. */
enum class WorldKey(override val arg: String, val documented: Boolean = true) : GameName {
    NO_BUILD_COST("nobuildcost"),
    PLAYER_EVENTS("playerevents"),
    PASSIVE_MOBS("passivemobs"),
    NO_MAP("nomap"),
    FIRE("fire", documented = false),
    NO_PORTALS("noportals", documented = false),
}

/** Facts about one server, collected by the host layer. The compiler itself reads nothing. */
data class InstallFacts(
    val serverId: String,
    val serversRoot: String = "/srv/catopanel/servers",
    val bepInEx: BepInExState = BepInExState.NOT_INSTALLED,
    /** Ports held by other servers, including each one's second port. */
    val portsInUse: Set<Int> = emptySet(),
    /** Enabled mods that players need too, or might. */
    val clientMods: List<String> = emptyList(),
    /** Worlds already in the save folder. */
    val worlds: Map<String, WorldFormat> = emptyMap(),
) {
    init {
        require(SERVER_ID.matches(serverId)) { "Not a server ID" }
    }

    private companion object {
        val SERVER_ID = Regex("[a-z0-9]{12}")
    }
}

enum class BepInExState {
    NOT_INSTALLED,

    /** The pack's start script sets variables we do not know, so our own could be wrong. */
    UNRECOGNISED,
    READY,
}

enum class WorldFormat {
    CURRENT,

    /** From before 1.0. The game converts it the first time it loads. */
    LEGACY,
}

/** Finds the worlds among the names in `worlds_local`. The value says whether it is a folder, which worlds are since 1.0. */
fun worldsIn(entries: Map<String, Boolean>): Map<String, WorldFormat> = buildMap {
    for ((name, folder) in entries) {
        val world = if (folder) name else name.removeSuffix(".fwl").removeSuffix(".db").takeIf { it != name } ?: continue
        if ("_backup_" in world) continue // Made by the game itself.
        // Both kinds may be there after a conversion. The game loads the folder.
        if (folder) put(world, WorldFormat.CURRENT) else putIfAbsent(world, WorldFormat.LEGACY)
    }
}

/** [field] uses the settings JSON names. [message] is shown to users and never holds the password. */
data class SettingsIssue(val field: String, val code: String, val message: String)

sealed interface Outcome<out T> {
    data class Ok<T>(val value: T) : Outcome<T>
    data class Invalid(val errors: List<SettingsIssue>) : Outcome<Nothing>
}

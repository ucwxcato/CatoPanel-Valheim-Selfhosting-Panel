package dev.catopanel.core.launch

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/** The stored form of the settings. The password is not in it: it is encrypted in a column of its own. */
object SettingsJson {
    const val SCHEMA_VERSION = 1

    fun encode(s: ServerSettings): String = Json.encodeToString(
        Stored(
            SCHEMA_VERSION, s.name, s.world, s.port, s.public, s.crossplay, s.instanceId, s.saveIntervalSeconds,
            s.backups, s.backupShortSeconds, s.backupLongSeconds,
            (s.worldRules as? WorldRules.Managed)?.let { rules ->
                StoredRules(
                    rules.preset.arg,
                    rules.modifiers.toSortedMap().entries.associate { (modifier, value) -> modifier.arg to value.arg },
                    rules.keys.sorted().map { it.arg },
                )
            },
            s.runner.name,
        ),
    )

    /** Refuses unknown versions, fields and names: guessing could start a world with the wrong rules. */
    fun decode(json: String, password: Secret): Outcome<ServerSettings> {
        fun invalid(field: String, code: String, message: String) = Outcome.Invalid(listOf(SettingsIssue(field, code, message)))
        val unreadable = invalid("", "unreadable", "The saved settings cannot be read.")
        val stored = try {
            val root = Json.parseToJsonElement(json) as? JsonObject ?: return unreadable
            if ((root["schemaVersion"] as? JsonPrimitive)?.intOrNull != SCHEMA_VERSION) {
                return invalid("schemaVersion", "unknown_version", "These settings were saved by another version of CatoPanel.")
            }
            Json.decodeFromJsonElement<Stored>(root)
        } catch (_: SerializationException) {
            return unreadable
        }
        val runner = Runner.entries.firstOrNull { it.name == stored.runner }
            ?: return invalid("runner", "unknown_name", "Unknown runner.")
        val rules = when (val r = stored.worldRules) {
            null -> WorldRules.Unmanaged
            else -> when (val parsed = parseWorldRules(r.preset, r.modifiers, r.keys)) {
                is Outcome.Invalid -> return parsed
                is Outcome.Ok -> parsed.value
            }
        }
        return Outcome.Ok(
            ServerSettings(
                stored.name, stored.world, password, stored.port, stored.public, stored.crossplay, stored.instanceId,
                stored.saveIntervalSeconds, stored.backups, stored.backupShortSeconds, stored.backupLongSeconds, rules, runner,
            ),
        )
    }

    // No default values, so a missing field is an error instead of a silent change.
    @Serializable
    private class Stored(
        val schemaVersion: Int,
        val name: String,
        val world: String,
        val port: Int,
        val public: Boolean,
        val crossplay: Boolean,
        val instanceId: String?,
        val saveIntervalSeconds: Int,
        val backups: Int,
        val backupShortSeconds: Int,
        val backupLongSeconds: Int,
        val worldRules: StoredRules?,
        val runner: String,
    )

    @Serializable
    private class StoredRules(val preset: String, val modifiers: Map<String, String>, val keys: List<String>)
}

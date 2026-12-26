package dev.catopanel.daemon.servers

import dev.catopanel.core.launch.Outcome
import dev.catopanel.core.launch.Secret
import dev.catopanel.core.launch.ServerSettings
import dev.catopanel.core.launch.SettingsJson
import dev.catopanel.core.lifecycle.DesiredState
import dev.catopanel.core.lifecycle.InstallState
import dev.catopanel.core.mods.BepInExPack
import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.db.LaunchSnapshots
import dev.catopanel.daemon.db.Mods
import dev.catopanel.daemon.db.Operations
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.db.SettingsRevisions
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.service.liveServer
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll

const val PACK_KEY = "${BepInExPack.NAMESPACE}-${BepInExPack.NAME}"

/** What the database knows about a server. */
class ServerRecord(
    val id: String,
    val name: String,
    val createdAt: Long,
    val install: InstallState,
    val desired: DesiredState,
    val revision: Int,
    /** Null if what is saved cannot be read. */
    val settings: ServerSettings?,
    val packVersion: String?,
    val lastStart: StartRecord?,
    val lastOperation: Operation?,
)

/** Stored with each start. [build] tells later whether the game has changed since. */
@Serializable
class StartRecord(val command: String, val build: String?)

/** Call inside a transaction. */
fun loadRecord(serverId: String, key: PanelKey): ServerRecord? {
    val row = liveServer(serverId) ?: return null
    val revision = row[Servers.appliedRevision] ?: row[Servers.draftRevision]
    val settings = SettingsRevisions.selectAll()
        .where { (SettingsRevisions.serverId eq serverId) and (SettingsRevisions.revision eq revision) }.singleOrNull()
        ?.let { readSettings(it, serverId, key) }
    return ServerRecord(
        serverId, row[Servers.displayName], row[Servers.createdAt],
        InstallState.valueOf(row[Servers.installState]), DesiredState.valueOf(row[Servers.desiredState]), revision, settings,
        Mods.selectAll().where { (Mods.serverId eq serverId) and (Mods.packageKey eq PACK_KEY) }.singleOrNull()?.get(Mods.version),
        LaunchSnapshots.selectAll().where { LaunchSnapshots.serverId eq serverId }.orderBy(LaunchSnapshots.startedAt, SortOrder.DESC).limit(1)
            .singleOrNull()?.let { PanelJson.decodeFromString(it[LaunchSnapshots.redactedJson]) },
        Operations.selectAll().where { Operations.serverId eq serverId }.orderBy(Operations.startedAt, SortOrder.DESC).limit(5)
            .map(Operation::of).let { latest -> latest.firstOrNull { it.finishedAt == null } ?: latest.firstOrNull() },
    )
}

private fun readSettings(row: ResultRow, serverId: String, key: PanelKey): ServerSettings? {
    val password = Secret(key.decrypt(row[SettingsRevisions.passwordEnc], passwordContext(serverId)).decodeToString())
    return (SettingsJson.decode(row[SettingsRevisions.settingsJson], password) as? Outcome.Ok)?.value
}

/** Call inside a transaction. */
fun saveSettings(serverId: String, revision: Int, settings: ServerSettings, key: PanelKey, authorId: String?, now: Long) {
    SettingsRevisions.insert {
        it[SettingsRevisions.serverId] = serverId
        it[SettingsRevisions.revision] = revision
        it[schemaVersion] = SettingsJson.SCHEMA_VERSION
        it[settingsJson] = SettingsJson.encode(settings)
        it[passwordEnc] = key.encrypt(settings.password.reveal().encodeToByteArray(), passwordContext(serverId))
        it[SettingsRevisions.authorId] = authorId
        it[createdAt] = now
    }
}

private fun passwordContext(serverId: String) = "server-password:$serverId"

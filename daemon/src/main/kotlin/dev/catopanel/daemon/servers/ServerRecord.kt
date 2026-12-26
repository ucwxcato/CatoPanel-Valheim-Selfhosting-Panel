package dev.catopanel.daemon.servers

import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.launch.CompileResult
import dev.catopanel.core.launch.InstallFacts
import dev.catopanel.core.launch.LaunchCompiler
import dev.catopanel.core.launch.LaunchSpec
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
import dev.catopanel.daemon.db.PanelState
import dev.catopanel.daemon.db.ServerPorts
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.db.SettingsRevisions
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.sha256Hex
import dev.catopanel.daemon.service.liveServer
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

const val PACK_KEY = "${BepInExPack.NAMESPACE}-${BepInExPack.NAME}"

/** What the database knows about a server. */
class ServerRecord(
    val id: String,
    val name: String,
    val createdAt: Long,
    val install: InstallState,
    val desired: DesiredState,
    val draftRevision: Int,
    /** Null until settings were applied once, which only an imported server has to wait for. */
    val appliedRevision: Int?,
    /** What applies, or else the draft. Null if it cannot be read. */
    val settings: ServerSettings?,
    val packVersion: String?,
    val lastStart: LastStart?,
    val lastOperation: Operation?,
)

/** Stored with each start. [build] tells later whether the game has changed since. */
@Serializable
class StartRecord(val command: String, val build: String?)

/** What the server was last started with. The first three tell whether that is still the same. */
class LastStart(val launchHmac: String, val mods: String, val files: String, val build: String?)

/** Call inside a transaction. */
fun loadRecord(serverId: String, key: PanelKey): ServerRecord? {
    val row = liveServer(serverId) ?: return null
    val revision = row[Servers.appliedRevision] ?: row[Servers.draftRevision]
    return ServerRecord(
        serverId, row[Servers.displayName], row[Servers.createdAt],
        InstallState.valueOf(row[Servers.installState]), DesiredState.valueOf(row[Servers.desiredState]),
        row[Servers.draftRevision], row[Servers.appliedRevision], loadSettings(serverId, revision, key)?.settings,
        Mods.selectAll().where { (Mods.serverId eq serverId) and (Mods.packageKey eq PACK_KEY) }.singleOrNull()?.get(Mods.version),
        LaunchSnapshots.selectAll().where { LaunchSnapshots.serverId eq serverId }.orderBy(LaunchSnapshots.startedAt, SortOrder.DESC).limit(1)
            .singleOrNull()?.let { LastStart(it[LaunchSnapshots.launchHmac], it[LaunchSnapshots.modFingerprint], it[LaunchSnapshots.configFingerprint], PanelJson.decodeFromString<StartRecord>(it[LaunchSnapshots.redactedJson]).build) },
        // A finished change of mods has its own place to show its result, and must not hide a failed install.
        Operations.selectAll().where { (Operations.serverId eq serverId) and ((Operations.kind neq OperationKind.MODS.name) or Operations.finishedAt.isNull()) }.orderBy(Operations.startedAt, SortOrder.DESC).limit(5)
            .map(Operation::of).let { latest -> latest.firstOrNull { it.finishedAt == null } ?: latest.firstOrNull() },
    )
}

class SavedSettings(val settings: ServerSettings, val authorId: String?, val savedAt: Long)

/** Call inside a transaction. Null if they cannot be read. */
fun loadSettings(serverId: String, revision: Int, key: PanelKey): SavedSettings? = SettingsRevisions.selectAll()
    .where { (SettingsRevisions.serverId eq serverId) and (SettingsRevisions.revision eq revision) }.singleOrNull()
    ?.let { row -> readSettings(row, serverId, key)?.let { SavedSettings(it, row[SettingsRevisions.authorId], row[SettingsRevisions.createdAt]) } }

/** Call inside a transaction. Numbers are never used twice, so an old one cannot come to mean something else. */
fun nextRevision(serverId: String): Int {
    val highest = SettingsRevisions.revision.max()
    return (SettingsRevisions.select(highest).where { SettingsRevisions.serverId eq serverId }.single()[highest] ?: 0) + 1
}

/** Call inside a transaction. */
fun ownPorts(serverId: String): Set<Int> = ServerPorts.selectAll().where { ServerPorts.serverId eq serverId }.map { it[ServerPorts.port] }.toSet()

/** Call inside a transaction. */
fun portsOfOthers(serverId: String): Set<Int> = ServerPorts.selectAll().where { ServerPorts.serverId neq serverId }.map { it[ServerPorts.port] }.toSet()

/** Call inside a transaction. Changes when mods are added, removed, switched or updated. */
fun modFingerprint(serverId: String): String = sha256Hex(
    Mods.selectAll().where { Mods.serverId eq serverId }.map { "${it[Mods.packageKey]} ${it[Mods.version]} ${it[Mods.archiveSha256]} ${it[Mods.state]}" }.sorted().joinToString("\n"),
)

/**
 * Call inside a transaction. Changes when someone changes configs or mod files through the panel. Not taken from the
 * files themselves, because mods rewrite their own configs all the time.
 */
fun fileStamp(serverId: String): String = PanelState.selectAll().where { PanelState.key eq "files:$serverId" }.singleOrNull()?.get(PanelState.value).orEmpty()

/** Call inside a transaction. */
fun renewFileStamp(serverId: String) {
    val stamp = UUID.randomUUID().toString()
    if (PanelState.update({ PanelState.key eq "files:$serverId" }) { it[value] = stamp } == 0) PanelState.insert {
        it[key] = "files:$serverId"
        it[value] = stamp
    }
}

fun HostSystem.serversRoot() = paths.servers.toString().replace('\\', '/')

/** The command these settings give, as if nothing stood in the way of a start. */
fun HostSystem.specOf(serverId: String, settings: ServerSettings): LaunchSpec? =
    (LaunchCompiler.compile(settings, InstallFacts(serverId, serversRoot(), BepInExState.READY)) as? CompileResult.Ready)?.spec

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

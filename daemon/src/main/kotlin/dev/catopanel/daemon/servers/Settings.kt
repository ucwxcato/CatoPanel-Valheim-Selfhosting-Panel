package dev.catopanel.daemon.servers

import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.launch.CompileResult
import dev.catopanel.core.launch.FieldChange
import dev.catopanel.core.launch.Impact
import dev.catopanel.core.launch.InstallFacts
import dev.catopanel.core.launch.LaunchCompiler
import dev.catopanel.core.launch.LaunchSpec
import dev.catopanel.core.launch.Outcome
import dev.catopanel.core.launch.Runner
import dev.catopanel.core.launch.Secret
import dev.catopanel.core.launch.ServerSettings
import dev.catopanel.core.launch.SettingsIssue
import dev.catopanel.core.launch.SettingsReview
import dev.catopanel.core.launch.WorldFormat
import dev.catopanel.core.launch.WorldRules
import dev.catopanel.core.launch.parseWorldRules
import dev.catopanel.core.launch.reviewSettings
import dev.catopanel.core.launch.worldsIn
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.ServerPorts
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.sameText
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.audit
import dev.catopanel.daemon.service.conflict
import dev.catopanel.daemon.service.invalid
import dev.catopanel.daemon.service.notFound
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.mods.PackInstaller
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.io.IOException

@Serializable
class WorldRulesBody(val preset: String, val modifiers: Map<String, String>, val keys: List<String>)

@Serializable
class SettingsBody(
    val name: String,
    val world: String,
    /** Only ever sent to the panel, never back. Null keeps the one in the draft. */
    val password: String? = null,
    val port: Int,
    val public: Boolean,
    val crossplay: Boolean,
    val instanceId: String? = null,
    val saveIntervalSeconds: Int,
    val backups: Int,
    val backupShortSeconds: Int,
    val backupLongSeconds: Int,
    val worldRules: WorldRulesBody? = null,
    val runner: Runner,
)

@Serializable
class SettingsView(
    val revision: Int,
    val applied: SettingsBody? = null,
    val draft: SettingsBody,
    val hasDraft: Boolean,
    val passwordChanged: Boolean,
    val editedBy: String? = null,
    val editedAt: Long,
    val worlds: List<String>,
    val bepInEx: BepInExState,
)

@Serializable
class ChangeView(val field: String, val before: String? = null, val after: String? = null)

@Serializable
class SettingsPreview(
    val revision: Int,
    val previewHash: String,
    val changes: List<ChangeView>,
    val command: List<String>,
    val previousCommand: List<String>,
    val impacts: List<Impact>,
    val warnings: List<String>,
    val confirmName: Boolean,
    val editedBy: String? = null,
    val editedAt: Long,
)

@Serializable
class RevealedPassword(val password: String, val draftPassword: String? = null)

fun unreadable() = conflict("SETTINGS_UNREADABLE", "The saved settings of this server cannot be read.")

/** One message per field: the first one found. */
fun CompileResult.Invalid.problem() = problem(errors)
private fun problem(errors: List<SettingsIssue>) =
    ProblemException(HttpStatusCode.BadRequest, "INVALID_INPUT", "Check the marked fields.", errors.reversed().associate { it.field to it.message })

/**
 * Settings are edited as a draft, reviewed and then applied. Applying only changes the database: the launch file is
 * written by each start. So a server that comes back after a crash still has the settings it ran with, and new ones
 * are used only when someone starts or restarts it.
 */
class SettingsService(
    private val db: PanelDatabase,
    private val key: PanelKey,
    private val clock: Clock,
    private val host: HostSystem,
    private val monitor: Monitor,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val operations = OperationStore(db, clock)

    private class Disk(val pack: BepInExState, val worlds: Map<String, WorldFormat>)

    /** What is saved, read in one transaction. */
    private class Saved(val name: String, val draftRevision: Int, val appliedRevision: Int?, val draft: SavedSettings, val applied: ServerSettings?) {
        val hasDraft get() = draftRevision != appliedRevision
    }

    suspend fun view(serverId: String): SettingsView {
        val disk = look(serverId)
        return db.query { view(load(serverId), disk) }
    }

    suspend fun saveDraft(actor: Actor, serverId: String, version: String, body: SettingsBody): SettingsView {
        db.query {
            val saved = load(serverId)
            if (version != "${saved.draftRevision}") throw stale()
            val next = settings(body, saved.draft.settings.password)
            // Mistakes are refused now. Whether the pack is there matters only when the draft is applied.
            val checked = LaunchCompiler.compile(next, facts(serverId, Disk(BepInExState.READY, emptyMap())))
            if (checked is CompileResult.Invalid) throw checked.problem()
            if (next == saved.draft.settings) return@query
            val now = clock.now()
            val revision = if (next == saved.applied) checkNotNull(saved.appliedRevision) else nextRevision(serverId).also { saveSettings(serverId, it, next, key, actor.userId, now) }
            Servers.update({ Servers.id eq serverId }) { it[draftRevision] = revision }
            audit(now, actor, "settings.draft", serverId, diff = diff(changes(serverId, saved.draft.settings, next)))
        }
        return changed(serverId)
    }

    suspend fun discard(actor: Actor, serverId: String, version: String): SettingsView {
        db.query {
            val saved = load(serverId)
            if (version != "${saved.draftRevision}") throw stale()
            if (!saved.hasDraft) return@query
            val applied = saved.appliedRevision ?: throw conflict("NOTHING_APPLIED", "No settings apply yet, so there is nothing to go back to.")
            Servers.update({ Servers.id eq serverId }) { it[draftRevision] = applied }
            audit(clock.now(), actor, "settings.discard", serverId)
        }
        return changed(serverId)
    }

    suspend fun preview(serverId: String, revision: Int): SettingsPreview {
        val disk = look(serverId)
        val running = runningWith(serverId)
        return db.query {
            val saved = load(serverId)
            if (revision != saved.draftRevision) throw stale()
            val plan = plan(serverId, saved, disk, running)
            SettingsPreview(
                saved.draftRevision, plan.hash, plan.review.changes.map { ChangeView(it.field, it.before, it.after) },
                plan.spec.redactedParts(), saved.applied?.let { host.specOf(serverId, it) }?.redactedParts().orEmpty(),
                plan.review.impacts.sorted(), plan.warnings.map { it.message }, plan.confirmName, author(saved.draft), saved.draft.savedAt,
            )
        }
    }

    suspend fun apply(actor: Actor, serverId: String, revision: Int, previewHash: String, confirmName: String?): SettingsView {
        val disk = look(serverId)
        val running = runningWith(serverId)
        db.query {
            operations.active(serverId)?.let { throw conflict("OPERATION_IN_PROGRESS", "Wait a moment: the server is still ${it.kind.doing}.") }
            val saved = load(serverId)
            if (revision != saved.draftRevision) throw stale()
            val plan = plan(serverId, saved, disk, running)
            if (!sameText(plan.hash, previewHash)) throw conflict("PREVIEW_STALE", "Something changed since you reviewed this. Review it again.")
            if (plan.confirmName && confirmName != saved.name) throw invalid("confirmName", "Type the server's name exactly.")
            if (!saved.hasDraft) return@query
            val next = saved.draft.settings
            Servers.update({ Servers.id eq serverId }) {
                it[appliedRevision] = saved.draftRevision
                it[displayName] = next.name.trim()
            }
            ServerPorts.deleteWhere { ServerPorts.serverId eq serverId }
            for (number in listOf(next.port, next.port + 1)) ServerPorts.insert {
                it[port] = number
                it[ServerPorts.serverId] = serverId
            }
            audit(clock.now(), actor, "settings.apply", serverId, diff = diff(plan.review.changes))
        }
        return changed(serverId).also { monitor.get(serverId).console.note("Settings applied by ${actor.username}", clock.now()) }
    }

    suspend fun reveal(actor: Actor, serverId: String): RevealedPassword = db.query {
        val saved = load(serverId)
        audit(clock.now(), actor, "settings.reveal", serverId)
        val draft = saved.draft.settings.password
        val current = saved.applied?.password ?: draft
        RevealedPassword(current.reveal(), draft.takeIf { it != current }?.reveal())
    }

    // ---- shared steps ----

    private class Plan(val spec: LaunchSpec, val warnings: List<SettingsIssue>, val review: SettingsReview, val hash: String) {
        val confirmName get() = review.impacts.any { it.typeServerName }
    }

    /** Call inside a transaction. Everything the person decides on, with a hash that only comes out again if all of it is the same. */
    private fun plan(serverId: String, saved: Saved, disk: Disk, runningHmac: String?): Plan {
        val facts = facts(serverId, disk)
        val compiled = when (val result = LaunchCompiler.compile(saved.draft.settings, facts)) {
            is CompileResult.Invalid -> throw result.problem()
            is CompileResult.Ready -> result
        }
        val restart = runningHmac != null && key.hmac(compiled.spec.sha256) != runningHmac
        val review = reviewSettings(saved.applied, saved.draft.settings, facts, restart)
        // Not the restart: whether the server runs may change meanwhile, and applying is harmless either way.
        val decidedOn = listOf("preview", serverId, saved.appliedRevision, saved.draftRevision, compiled.spec.sha256, (review.impacts - Impact.RESTART).sorted(), compiled.warnings.map { it.code })
        return Plan(compiled.spec, compiled.warnings, review, key.hmac(decidedOn.joinToString("\n")))
    }

    /** Call inside a transaction. */
    private fun facts(serverId: String, disk: Disk) = InstallFacts(serverId, host.serversRoot(), disk.pack, portsOfOthers(serverId) + (host.reservedPorts() - ownPorts(serverId)), worlds = disk.worlds, clientMods = clientMods(serverId))

    /** Call inside a transaction. */
    private fun load(serverId: String): Saved {
        val record = loadRecord(serverId, key) ?: throw notFound()
        val applied = record.appliedRevision?.let { loadSettings(serverId, it, key) ?: throw unreadable() }
        return Saved(record.name, record.draftRevision, record.appliedRevision, loadSettings(serverId, record.draftRevision, key) ?: throw unreadable(), applied?.settings)
    }

    /** Call inside a transaction. */
    private fun view(saved: Saved, disk: Disk) = SettingsView(
        saved.draftRevision, saved.applied?.let(::body), body(saved.draft.settings), saved.hasDraft,
        saved.applied != null && saved.applied.password != saved.draft.settings.password,
        author(saved.draft), saved.draft.savedAt, disk.worlds.keys.sorted(), disk.pack,
    )

    private fun author(saved: SavedSettings) = saved.authorId?.let { id -> Users.selectAll().where { Users.id eq id }.singleOrNull()?.get(Users.username) }

    private suspend fun changed(serverId: String): SettingsView {
        monitor.reload(monitor.get(serverId))
        return view(serverId)
    }

    /** What the server that runs now was started with. Null if none does. */
    private suspend fun runningWith(serverId: String): String? {
        val runtime = monitor.get(serverId)
        return if (runtime.status?.ended == false) runtime.record?.lastStart?.launchHmac else null
    }

    private suspend fun look(serverId: String): Disk = withContext(Dispatchers.IO) {
        val files = host.files(serverId)
        val worlds = try {
            files.names(WORLDS).take(MAX_WORLDS).associateWith { name ->
                // A link or something else that no world is made of.
                try { files.info("$WORLDS/$name")?.folder } catch (_: FileRefused) { null }
            }
        } catch (e: FileRefused) {
            log.warn("The worlds of {} were refused: {}", serverId, e.message)
            emptyMap()
        } catch (_: IOException) {
            emptyMap() // The folder appears with the first world.
        }
        val pack = try { PackInstaller.state(files) } catch (_: FileRefused) { BepInExState.UNRECOGNISED } catch (_: IOException) { BepInExState.NOT_INSTALLED }
        Disk(pack, worldsIn(worlds.mapNotNull { (name, folder) -> folder?.let { name to it } }.toMap()))
    }

    private fun changes(serverId: String, old: ServerSettings, new: ServerSettings) = reviewSettings(old, new, InstallFacts(serverId), restartNeeded = false).changes

    /** Passwords are already masked in a [FieldChange]. */
    private fun diff(changes: List<FieldChange>) = changes.associate { it.field to listOf(it.before ?: "none", it.after ?: "none") }

    private fun settings(body: SettingsBody, password: Secret): ServerSettings {
        val rules = when (val r = body.worldRules) {
            null -> WorldRules.Unmanaged
            else -> when (val parsed = parseWorldRules(r.preset, r.modifiers, r.keys)) {
                is Outcome.Invalid -> throw problem(parsed.errors)
                is Outcome.Ok -> parsed.value
            }
        }
        return ServerSettings(
            body.name, body.world, body.password?.let(::Secret) ?: password, body.port, body.public, body.crossplay, body.instanceId,
            body.saveIntervalSeconds, body.backups, body.backupShortSeconds, body.backupLongSeconds, rules, body.runner,
        )
    }

    private fun body(s: ServerSettings) = SettingsBody(
        s.name, s.world, null, s.port, s.public, s.crossplay, s.instanceId, s.saveIntervalSeconds, s.backups, s.backupShortSeconds, s.backupLongSeconds,
        (s.worldRules as? WorldRules.Managed)?.let { rules -> WorldRulesBody(rules.preset.arg, rules.modifiers.entries.associate { it.key.arg to it.value.arg }, rules.keys.sorted().map { it.arg }) },
        s.runner,
    )

    private fun stale() = conflict("STALE", "Someone else changed these settings in the meantime.")

    private companion object { const val WORLDS = "save/worlds_local"; const val MAX_WORLDS = 200 }
}

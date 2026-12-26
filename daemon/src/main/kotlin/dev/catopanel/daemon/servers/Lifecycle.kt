package dev.catopanel.daemon.servers

import dev.catopanel.core.access.Scope
import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.launch.CompileResult
import dev.catopanel.core.launch.InstallFacts
import dev.catopanel.core.launch.LaunchCompiler
import dev.catopanel.core.launch.LaunchFile
import dev.catopanel.core.launch.LaunchSpec
import dev.catopanel.core.launch.Runner
import dev.catopanel.core.launch.ServerSettings
import dev.catopanel.core.lifecycle.DesiredState
import dev.catopanel.core.lifecycle.InstallState
import dev.catopanel.core.lifecycle.UnitActivity
import dev.catopanel.core.lifecycle.UnitStatus
import dev.catopanel.core.mods.BepInExPack
import dev.catopanel.core.steam.AppManifest
import dev.catopanel.core.steam.SteamOutput
import dev.catopanel.core.steam.judgeInstall
import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.db.Grants
import dev.catopanel.daemon.db.Invites
import dev.catopanel.daemon.db.LaunchSnapshots
import dev.catopanel.daemon.db.ModFiles
import dev.catopanel.daemon.db.Mods
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.PanelState
import dev.catopanel.daemon.db.ServerPorts
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.db.SftpCredentials
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.randomBytes
import dev.catopanel.daemon.service.AccessService
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.AuditOutcome
import dev.catopanel.daemon.service.Client
import dev.catopanel.daemon.service.audit
import dev.catopanel.daemon.service.conflict
import dev.catopanel.daemon.service.invalid
import dev.catopanel.daemon.service.liveServer
import dev.catopanel.daemon.service.loadAccess
import dev.catopanel.daemon.service.notFound
import dev.catopanel.host.fs.ChangedOnDisk
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.fs.deleteTree
import dev.catopanel.host.fs.replaceFile
import dev.catopanel.host.logs.LogPosition
import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.Move
import dev.catopanel.host.mods.PackInstaller
import dev.catopanel.host.mods.PreparedPack
import dev.catopanel.host.mods.Swap
import dev.catopanel.host.supervisor.SupervisorException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

/** An expected end of an operation. The message is for the user. */
private class Ended(val state: OperationState, message: String) : Exception(message)
private fun failed(message: String): Nothing = throw Ended(OperationState.FAILED, message)

enum class InstallMode { UPDATE, REPAIR, PACK }

/**
 * Creates, installs, starts, stops and deletes servers. Each request is checked, stored as an operation and
 * answered; the work goes on in [scope]. All steps can be repeated, so after a restart of the panel an
 * unfinished operation simply runs again from the phase it was in.
 */
class Lifecycle(
    private val db: PanelDatabase,
    private val key: PanelKey,
    private val clock: Clock,
    private val host: HostSystem,
    private val monitor: Monitor,
    private val scope: CoroutineScope,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val operations = OperationStore(db, clock)
    private val packs = PackInstaller(host.packages, host.paths.staging)
    private val pace get() = monitor.pace

    // ---- creating and deleting ----

    fun neededDiskBytes() = host.minFreeDiskBytes
    fun freeDiskBytes(): Long? = host.resources.host()?.diskFree

    suspend fun freePort(): Int {
        val used = db.query { ServerPorts.selectAll().map { it[ServerPorts.port] }.toSet() } + withContext(Dispatchers.IO) { host.reservedPorts() }
        return withContext(Dispatchers.IO) {
            (2456..65000 step 2).first { port -> listOf(port, port + 1).none { it in used || host.portBusy(it) } }
        }
    }

    /** Returns the new server's ID. Its game is being installed by then. */
    suspend fun create(actor: Actor, settings: ServerSettings, idempotencyKey: String?): String {
        db.query { operations.repeated(actor, idempotencyKey, OperationKind.INSTALL, null) }?.let { return it.serverId }
        val id = newServerId()
        val reserved = withContext(Dispatchers.IO) { requireDiskSpace(); host.reservedPorts() }
        val operation = db.query {
            val used = ServerPorts.selectAll().map { it[ServerPorts.port] }.toSet() + reserved
            // The pack comes later, so check everything else as if it were there.
            val checked = LaunchCompiler.compile(settings, InstallFacts(id, host.serversRoot(), BepInExState.READY, used))
            if (checked is CompileResult.Invalid) {
                throw checked.problem()
            }
            val now = clock.now()
            Servers.insert {
                it[Servers.id] = id
                it[displayName] = settings.name.trim()
                it[desiredState] = DesiredState.STOPPED.name
                it[installState] = InstallState.INSTALLING.name
                it[draftRevision] = 1
                it[appliedRevision] = 1
                it[createdAt] = now
            }
            for (number in listOf(settings.port, settings.port + 1)) ServerPorts.insert {
                it[port] = number
                it[serverId] = id
            }
            saveSettings(id, 1, settings, key, actor.userId, now)
            // Whoever may create servers must also be able to use the one they made.
            if (!loadAccess(actor.userId).isAdmin) AccessService.addGrants(null, actor.userId, id, setOf(Scope.SERVER_ADMIN), now)
            audit(now, actor, "server.create", id, settings.name.trim(), diff = mapOf("port" to listOf("${settings.port}"), "world" to listOf(settings.world), "runner" to listOf(settings.runner.name)))
            operations.begin(id, OperationKind.INSTALL, actor.userId, OperationDetail(idempotencyKey, InstallMode.UPDATE.name, before = InstallState.NOT_INSTALLED.name))
        }
        val runtime = monitor.get(id)
        runtime.console.note("Server created by ${actor.username}", clock.now())
        run(runtime, operation)
        return id
    }

    suspend fun delete(actor: Actor, serverId: String, confirmName: String, deleteFiles: Boolean) {
        val runtime = monitor.get(serverId)
        requireStopped(runtime, "Stop the server before deleting it.")
        val operation = db.query {
            val name = (liveServer(serverId) ?: throw notFound())[Servers.displayName]
            if (confirmName != name) throw invalid("confirmName", "Type the server's name exactly.")
            operations.begin(serverId, OperationKind.DELETE, actor.userId)
        }
        monitor.setOperation(runtime, operation)
        // Not in the request's own coroutine: closing the browser must not stop it half-way.
        val problem = scope.async {
            try {
                if (deleteFiles) {
                    host.files(serverId).deleteAll()
                    deleteTree(host.paths.logs(serverId))
                }
                Files.deleteIfExists(host.paths.launchFile(serverId))
                db.query {
                    val now = clock.now()
                    Servers.update({ Servers.id eq serverId }) { it[deletedAt] = now; it[desiredState] = DesiredState.STOPPED.name }
                    ServerPorts.deleteWhere { ServerPorts.serverId eq serverId }
                    Grants.deleteWhere { Grants.serverId eq serverId }
                    Invites.deleteWhere { Invites.serverId eq serverId }
                    SftpCredentials.deleteWhere { SftpCredentials.serverId eq serverId }
                    audit(now, actor, "server.delete", serverId, confirmName, diff = mapOf("files" to listOf(if (deleteFiles) "deleted" else "kept")))
                }
                operations.save(operation.copy(state = OperationState.SUCCEEDED, finishedAt = clock.now()))
                monitor.forget(serverId)
                null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log.error("Server {} could not be deleted", serverId, e)
                finish(runtime, operation, OperationState.FAILED, "Not all files could be deleted. The panel's log has the details.")
                ProblemException(HttpStatusCode.InternalServerError, "DELETE_FAILED", "Not all files could be deleted. The panel's log has the details.")
            }
        }.await()
        if (problem != null) throw problem
    }

    // ---- requests about one server ----

    suspend fun start(actor: Actor, serverId: String, idempotencyKey: String?): OperationView = request(actor, serverId, OperationKind.START, idempotencyKey, DesiredState.RUNNING) { runtime ->
        val status = requireStatus(runtime)
        if (status.activity == UnitActivity.ACTIVE) throw conflict("ALREADY_RUNNING", "The server is already running.")
        requireStartable(runtime)
    }

    suspend fun restart(actor: Actor, serverId: String, idempotencyKey: String?): OperationView = request(actor, serverId, OperationKind.RESTART, idempotencyKey, DesiredState.RUNNING) { runtime ->
        requireStatus(runtime)
        requireStartable(runtime)
    }

    suspend fun stop(actor: Actor, serverId: String, idempotencyKey: String?): OperationView = request(actor, serverId, OperationKind.STOP, idempotencyKey, DesiredState.STOPPED) { runtime ->
        val status = requireStatus(runtime)
        // A crashed server still counts as wanted. Stopping it means that it may stay down.
        if (status.ended && checkNotNull(runtime.record).desired == DesiredState.STOPPED) throw conflict("NOT_RUNNING", "The server is not running.")
    }

    suspend fun kill(actor: Actor, serverId: String, idempotencyKey: String?): OperationView {
        val runtime = monitor.get(serverId)
        if (withContext(Dispatchers.IO) { requireStatus(runtime) }.ended) throw conflict("NOT_RUNNING", "The server is not running.")
        // A stop that takes too long is the usual reason to kill, so it must not be in the way.
        val waiting = db.query {
            operations.active(serverId)?.takeIf { it.kind == OperationKind.STOP || it.kind == OperationKind.RESTART && it.phase == Phase.STOPPING }?.also {
                Servers.update({ Servers.id eq serverId }) { row -> row[desiredState] = DesiredState.STOPPED.name }
                audit(clock.now(), actor, "server.kill", serverId)
            }
        } ?: return request(actor, serverId, OperationKind.KILL, idempotencyKey, DesiredState.STOPPED) { }
        runtime.console.note("Kill requested by ${actor.username}", clock.now())
        withContext(Dispatchers.IO) { supervised { host.supervisor.kill(runtime.unit) } }
        return waiting.view()
    }

    suspend fun install(actor: Actor, serverId: String, mode: InstallMode, idempotencyKey: String?): OperationView {
        val before = checkNotNull(monitor.get(serverId).record).install
        return request(actor, serverId, OperationKind.INSTALL, idempotencyKey, null, OperationDetail(idempotencyKey, mode.name, before = before.name)) { runtime ->
            requireStopped(runtime, "Stop the server first. Its files cannot change while it runs.")
            if (mode == InstallMode.PACK) {
                if (before != InstallState.INSTALLED && before != InstallState.PACK_FAILED) throw conflict("NOT_INSTALLED", "Install the game first.")
            } else requireDiskSpace()
        }
    }

    /** For when the pack cannot be had and the owner would rather play without mods. Never happens by itself. */
    suspend fun useVanilla(actor: Actor, serverId: String) {
        val runtime = monitor.get(serverId)
        requireStopped(runtime, "Stop the server first.")
        db.query {
            operations.active(serverId)?.let { throw conflict("OPERATION_IN_PROGRESS", "Wait a moment: the server is still ${it.kind.doing}.") }
            val record = loadRecord(serverId, key) ?: throw notFound()
            val settings = record.settings ?: throw unreadable()
            val now = clock.now()
            val next = nextRevision(serverId)
            saveSettings(serverId, next, settings.copy(runner = Runner.VANILLA), key, actor.userId, now)
            // Someone's draft stays, but must not bring the mods back unnoticed.
            val draft = if (record.draftRevision == record.appliedRevision) null else loadSettings(serverId, record.draftRevision, key)
            if (draft != null) saveSettings(serverId, next + 1, draft.settings.copy(runner = Runner.VANILLA), key, draft.authorId, now)
            Servers.update({ Servers.id eq serverId }) {
                it[draftRevision] = if (draft == null) next else next + 1
                it[appliedRevision] = next
                if (record.install == InstallState.PACK_FAILED) it[installState] = InstallState.INSTALLED.name
            }
            audit(now, actor, "server.vanilla", serverId, diff = mapOf("runner" to listOf(settings.runner.name, Runner.VANILLA.name)))
        }
        monitor.reload(runtime)
        runtime.console.note("Set to run without mods by ${actor.username}", clock.now())
    }

    private suspend fun request(
        actor: Actor, serverId: String, kind: OperationKind, idempotencyKey: String?, desired: DesiredState?,
        detail: OperationDetail = OperationDetail(idempotencyKey), check: suspend (ServerRuntime) -> Unit,
    ): OperationView {
        val runtime = monitor.get(serverId)
        db.query { operations.repeated(actor, idempotencyKey, kind, serverId) }?.let { return it.view() }
        // First, so that "is still installing" wins over what the checks would say because of it.
        db.query { operations.active(serverId) }?.let { throw conflict("OPERATION_IN_PROGRESS", "Wait a moment: the server is still ${it.kind.doing}.") }
        withContext(Dispatchers.IO) { check(runtime) }
        val operation = db.query {
            if (liveServer(serverId) == null) throw notFound()
            operations.begin(serverId, kind, actor.userId, detail).also {
                if (desired != null) Servers.update({ Servers.id eq serverId }) { row -> row[desiredState] = desired.name }
                if (kind == OperationKind.INSTALL && detail.mode != InstallMode.PACK.name) Servers.update({ Servers.id eq serverId }) { row -> row[installState] = InstallState.INSTALLING.name }
                audit(clock.now(), actor, "server.${kind.name.lowercase()}", serverId, detail.mode?.lowercase())
            }
        }
        monitor.reload(runtime)
        val what = when (kind) {
            OperationKind.INSTALL -> if (detail.mode == InstallMode.PACK.name) "BepInEx install" else if (detail.mode == InstallMode.REPAIR.name) "Repair" else "Update"
            else -> kind.name.lowercase().replaceFirstChar(Char::uppercase)
        }
        runtime.console.note("$what requested by ${actor.username}", clock.now())
        run(runtime, operation)
        return operation.view()
    }

    // ---- checks ----

    private fun requireDiskSpace() {
        val free = freeDiskBytes() ?: return
        if (free < host.minFreeDiskBytes) {
            throw conflict("DISK_FULL", "The game needs ${gigabytes(host.minFreeDiskBytes)} of free disk space, and there is ${gigabytes(free)}.")
        }
    }

    private fun gigabytes(bytes: Long) = "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)

    private fun requireStatus(runtime: ServerRuntime): UnitStatus =
        monitor.ask(runtime) ?: throw ProblemException(HttpStatusCode.ServiceUnavailable, "SYSTEMD_UNAVAILABLE", "The panel cannot reach systemd, so it does not know what the server is doing.")

    private suspend fun requireStopped(runtime: ServerRuntime, title: String) {
        if (!withContext(Dispatchers.IO) { requireStatus(runtime) }.ended) throw conflict("SERVER_RUNNING", title)
    }

    private suspend fun requireStartable(runtime: ServerRuntime) {
        val record = checkNotNull(runtime.record)
        when (record.install) {
            InstallState.INSTALLED -> Unit
            InstallState.PACK_FAILED -> throw conflict("PACK_MISSING", "BepInEx is not installed yet. Try it again, or run the server without mods.")
            InstallState.FAILED -> throw conflict("NOT_INSTALLED", "The last install did not finish. Repair the game files first.")
            InstallState.NOT_INSTALLED, InstallState.INSTALLING -> throw conflict("NOT_INSTALLED", "The game is not installed yet.")
        }
        if (record.appliedRevision == null) throw conflict("SETTINGS_NOT_APPLIED", "Review and apply the server's settings first.")
        when (val compiled = compile(runtime)) {
            null -> throw unreadable()
            is CompileResult.Invalid -> throw conflict("SETTINGS_INVALID", compiled.errors.first().message)
            is CompileResult.Ready -> Unit
        }
        if (checkNotNull(runtime.status).ended) {
            val port = checkNotNull(record.settings).port
            listOf(port, port + 1).firstOrNull(host.portBusy)?.let { throw conflict("PORT_BUSY", "Port $it is used by another program on this machine.") }
        }
    }

    /** Null if the settings cannot be read. */
    private suspend fun compile(runtime: ServerRuntime): CompileResult? {
        val settings = runtime.record?.settings ?: return null
        val others = db.query { portsOfOthers(runtime.id) }
        return LaunchCompiler.compile(settings, InstallFacts(runtime.id, host.serversRoot(), PackInstaller.state(host.files(runtime.id)), others))
    }

    private fun supervised(block: () -> Unit) = try {
        block()
    } catch (e: SupervisorException) {
        log.warn(e.message)
        throw ProblemException(HttpStatusCode.ServiceUnavailable, "SYSTEMD_UNAVAILABLE", "systemd refused this. The panel's log has the details.")
    }

    // ---- the work ----

    private fun run(runtime: ServerRuntime, operation: Operation) {
        monitor.setOperation(runtime, operation)
        scope.launch(Dispatchers.IO) {
            val (state, message) = try {
                OperationState.SUCCEEDED to when (operation.kind) {
                    OperationKind.INSTALL -> doInstall(runtime, operation)
                    OperationKind.START -> doStart(runtime, operation)
                    OperationKind.STOP, OperationKind.KILL -> doStop(runtime, operation)
                    OperationKind.RESTART -> {
                        if (operation.phase != Phase.STARTING) doStop(runtime, operation)
                        // Someone killed it meanwhile, so it should stay down.
                        if (desired(runtime.id) == DesiredState.STOPPED) failed("The restart was cancelled.")
                        doStart(runtime, operation)
                    }
                    // Only after a restart of the panel: ModService does the whole change by itself.
                    OperationKind.MODS -> {
                        val left = undoMoves(host.files(runtime.id), operation, log)
                        host.files(runtime.id).delete(Swap.WORK)
                        failed("The panel was restarted while mods were being changed, so nothing was changed. Try again.$left")
                    }
                    // Only after a restart of the panel. Deleting again is safe, but the owner should decide.
                    OperationKind.DELETE -> failed("Deleting was interrupted. Delete the server again.")
                }
            } catch (e: CancellationException) {
                throw e // The panel is going down. It goes on after the restart.
            } catch (e: Ended) {
                e.state to e.message
            } catch (e: Exception) {
                log.error("{} of server {} failed", operation.kind, operation.serverId, e)
                val message = if (e is SupervisorException) "systemd refused this. The panel's log has the details." else "Something went wrong. The panel's log has the details."
                if (operation.kind == OperationKind.INSTALL) setInstall(runtime.id, InstallState.FAILED)
                OperationState.FAILED to message
            }
            finish(runtime, operation, state, message)
        }
    }

    private suspend fun finish(runtime: ServerRuntime, operation: Operation, state: OperationState, message: String?) {
        // So that whoever sees the end also sees the last lines, such as the final save.
        monitor.readLogs(runtime)
        val latest = runtime.operation?.takeIf { it.id == operation.id } ?: operation
        val done = latest.copy(state = state, detail = latest.detail.copy(message = message), finishedAt = clock.now())
        operations.save(done)
        if (state != OperationState.SUCCEEDED) db.query { audit(clock.now(), SYSTEM, null, "CatoPanel", "server.${operation.kind.name.lowercase()}", operation.serverId, message, AuditOutcome.FAILED) }
        if (message != null) runtime.console.note(message, clock.now())
        monitor.ask(runtime)
        monitor.reload(runtime)
    }

    private suspend fun phase(runtime: ServerRuntime, operation: Operation, phase: Phase, change: (OperationDetail) -> OperationDetail = { it }) {
        val latest = runtime.operation?.takeIf { it.id == operation.id } ?: operation
        val next = latest.copy(phase = phase, detail = change(latest.detail))
        operations.save(next)
        monitor.setOperation(runtime, next)
    }

    private suspend fun desired(serverId: String) = db.query { liveServer(serverId)?.get(Servers.desiredState)?.let(DesiredState::valueOf) }
    private suspend fun setInstall(serverId: String, state: InstallState) = db.query { Servers.update({ Servers.id eq serverId }) { it[installState] = state.name } }

    /** Waits until systemd has nothing left to do for the server. Everyone who watches sees each step at once. */
    private suspend fun settled(runtime: ServerRuntime, done: (UnitStatus) -> Boolean): UnitStatus = settled({ monitor.ask(runtime) }, done)

    private suspend fun steamSettled(runtime: ServerRuntime): UnitStatus = settled({
        try {
            host.supervisor.status(listOf(runtime.steamUnit))[runtime.steamUnit]
        } catch (e: SupervisorException) {
            log.warn(e.message)
            null
        }
    }) { it.ended }

    private suspend fun settled(ask: () -> UnitStatus?, done: (UnitStatus) -> Boolean): UnitStatus {
        while (true) {
            val status = ask()
            if (status != null && done(status)) return status
            delay(pace.settle)
        }
    }

    // ---- start and stop ----

    private suspend fun doStart(runtime: ServerRuntime, operation: Operation): String? {
        val asked = settled(runtime) { !it.jobPending }
        phase(runtime, operation, Phase.STARTING)
        // Running already: the panel was restarted after it had asked for the start.
        if (asked.ended) {
            val spec = (compile(runtime) as? CompileResult.Ready)?.spec ?: failed("The settings do not allow a start any more. Look at them again.")
            lookAtMods(runtime)
            writeLaunchFile(runtime, spec)
            host.supervisor.resetFailed(runtime.unit)
            host.supervisor.start(runtime.unit)
        }
        val first = settled(runtime) { !it.jobPending && (it.activity != UnitActivity.ACTIVATING || it.waitingToRestart) }
        // The launcher checks its file and lock only after systemd has called it a success.
        if (first.activity == UnitActivity.ACTIVE) delay(pace.afterStart)
        val status = settled(runtime) { true }
        if (status.activity == UnitActivity.ACTIVE) return null
        failed(
            when (status.exitCode) {
                64, 65 -> "The launch file is damaged, so the server did not start."
                75 -> "The game files were being updated, so the server did not start."
                else -> "The server ended right after it started. The console shows its last lines."
            },
        )
    }

    /** Mods are files, and people change files. Says what is not as the panel left it, but starts anyway. */
    private suspend fun lookAtMods(runtime: ServerRuntime) {
        if (runtime.record?.settings?.runner != Runner.BEPINEX) return
        try {
            val files = host.files(runtime.id)
            val missing = followDisk(db, runtime.id, files)
            if (missing.isNotEmpty()) runtime.console.note("The files of these mods are gone: ${missing.joinToString { it.name }}", clock.now())
            val others = untracked(files, db.query { loadMods(runtime.id) })
            if (others.isNotEmpty()) runtime.console.note("Not added by the panel, but loaded too: ${others.take(20).joinToString()}", clock.now())
        } catch (e: FileRefused) {
            log.warn("The mods of {} could not be checked: {}", runtime.id, e.message)
        }
    }

    private suspend fun writeLaunchFile(runtime: ServerRuntime, spec: LaunchSpec) {
        runtime.console.prepare()
        val content = LaunchFile.encode(spec)
        replaceFile(host.paths.launchFile(runtime.id), content, "rw-r-----")
        val record = checkNotNull(runtime.record)
        db.query {
            val mods = modFingerprint(runtime.id)
            val files = fileStamp(runtime.id)
            LaunchSnapshots.insert {
                it[id] = UUID.randomUUID().toString()
                it[serverId] = runtime.id
                it[revision] = checkNotNull(record.appliedRevision)
                it[launchHmac] = key.hmac(spec.sha256)
                it[redactedJson] = PanelJson.encodeToString(StartRecord(spec.redactedCommand(), runtime.gameBuild))
                it[modFingerprint] = mods
                it[configFingerprint] = files
                it[startedAt] = clock.now()
            }
        }
        monitor.reload(runtime)
    }

    private suspend fun doStop(runtime: ServerRuntime, operation: Operation): String? {
        phase(runtime, operation, Phase.STOPPING)
        // Always, because this also cancels a restart that systemd is waiting to do.
        host.supervisor.stop(runtime.unit)
        if (operation.kind == OperationKind.KILL) host.supervisor.kill(runtime.unit)
        val status = settled(runtime) { it.ended }
        if (operation.kind == OperationKind.KILL) return "The server was killed. Changes since its last save are lost."
        if (status.activity == UnitActivity.FAILED && status.result == "timeout") return "The server did not end in time and was killed. Changes since its last save may be lost."
        return null
    }

    // ---- install ----

    private suspend fun doInstall(runtime: ServerRuntime, operation: Operation): String? {
        val mode = InstallMode.valueOf(checkNotNull(operation.detail.mode))
        val files = host.files(runtime.id)
        for (folder in listOf("game", "save", "home", "mods-disabled")) files.makeFolder(folder)
        runtime.console.prepare()
        runtime.steam.prepare()

        if (mode != InstallMode.PACK && (operation.phase == null || operation.phase == Phase.GAME)) installGame(runtime, operation, mode)

        val settings = runtime.record?.settings ?: failed("The saved settings of this server cannot be read.")
        if (mode == InstallMode.PACK || settings.runner == Runner.BEPINEX && PackInstaller.state(files) != BepInExState.READY) {
            phase(runtime, operation, Phase.PACK)
            installPack(runtime, operation)
        }
        phase(runtime, operation, Phase.FINISH)
        setInstall(runtime.id, InstallState.INSTALLED)
        return null
    }

    private suspend fun installGame(runtime: ServerRuntime, operation: Operation, mode: InstallMode) {
        val resuming = operation.detail.logGeneration != null
        for (attempt in 1..2) {
            if (!resuming || attempt > 1) {
                if (mode == InstallMode.REPAIR) host.files(runtime.id).delete("game/${AppManifest.FILE}")
                val from = runtime.steam.run { poll(clock.now()); position }
                phase(runtime, operation, Phase.GAME) { it.copy(logGeneration = from.generation, logOffset = from.offset) }
                runtime.newSteamRun()
                host.supervisor.resetFailed(runtime.steamUnit)
                host.supervisor.start(runtime.steamUnit)
            }
            val status = steamSettled(runtime)
            runtime.steam.poll(clock.now())
            val detail = checkNotNull(runtime.operation).detail
            val output = SteamOutput().apply { runtime.steam.from(LogPosition(detail.logGeneration ?: 0, detail.logOffset ?: 0)).forEach(::line) }
            // systemd forgets a unit that ended well, so "no failure" is all there is to see.
            val exitCode = if (status.activity == UnitActivity.FAILED) status.exitCode.takeIf { status.result == "exit-code" } else 0
            val binary = host.files(runtime.id).info("game/valheim_server.x86_64")
            val problem = judgeInstall(exitCode, output, monitor.manifest(runtime.id), binary?.executable == true, freeDiskBytes() ?: 0) ?: return
            if (problem.retry && attempt == 1) {
                runtime.console.note("${problem.message} Trying once more.", clock.now())
                delay(pace.settle)
                continue
            }
            // When the files were in use nothing has changed, so the server is as good as it was.
            val before = detail.before?.let(InstallState::valueOf)
            setInstall(runtime.id, if (problem.code == "LOCKED" && before != null) before else InstallState.FAILED)
            failed(problem.message)
        }
    }

    private suspend fun installPack(runtime: ServerRuntime, operation: Operation) {
        val files = host.files(runtime.id)
        // From a run that the panel did not survive.
        undoMoves(files, operation, log)
        val previous = db.query {
            (Mods innerJoin ModFiles).selectAll().where { (Mods.serverId eq runtime.id) and (Mods.packageKey eq PACK_KEY) }.map { it[ModFiles.path] }.toSet()
        }
        var moves = emptyList<Move>()
        fun putBack() {
            undoMoves(files, operation.copy(detail = operation.detail.copy(moves = moves)), log)
            try { files.delete(Swap.WORK) } catch (e: IOException) { log.warn("The work folder of {} could not be deleted", runtime.id, e) }
        }
        val pack = try {
            val pack = packs.prepareNewest(files, previous)
            phase(runtime, operation, Phase.PACK) { it.copy(moves = pack.moves) }
            moves = pack.moves
            Swap.apply(files, moves)
            pack
        } catch (e: ModProblem) {
            e.cause?.let { log.warn("The BepInEx pack could not be installed", it) }
            packMissing(runtime, checkNotNull(e.message))
        } catch (e: FileRefused) {
            putBack()
            packMissing(runtime, checkNotNull(e.message))
        } catch (_: ChangedOnDisk) {
            putBack()
            packMissing(runtime, "Something else changed the files of BepInEx at the same time.")
        } catch (e: IOException) {
            putBack()
            log.error("The BepInEx pack could not be written", e)
            packMissing(runtime, "The files of BepInEx could not be written.")
        }
        try {
            remember(runtime, operation, pack)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            putBack()
            throw e
        }
        files.delete(Swap.WORK)
        runtime.console.note("BepInEx pack ${pack.version} installed", clock.now())
    }

    private suspend fun packMissing(runtime: ServerRuntime, reason: String): Nothing {
        // A failed update may have left the old pack whole. Then nothing is missing.
        val usable = PackInstaller.state(host.files(runtime.id)) == BepInExState.READY
        val needed = runtime.record?.settings?.runner == Runner.BEPINEX
        setInstall(runtime.id, if (usable || !needed) InstallState.INSTALLED else InstallState.PACK_FAILED)
        if (usable) failed("$reason The BepInEx pack that was there is still in place.")
        if (!needed) failed(reason)
        throw Ended(OperationState.NEEDS_ATTENTION, "$reason The game is installed, but BepInEx is not.")
    }

    private suspend fun remember(runtime: ServerRuntime, operation: Operation, pack: PreparedPack) {
        // In the same transaction as the records: from then on nothing must be taken back.
        val done = checkNotNull(runtime.operation?.takeIf { it.id == operation.id }).let { it.copy(detail = it.detail.copy(moves = emptyList())) }
        db.query {
            operations.write(done)
            rememberFiles(runtime.id, pack)
        }
        monitor.setOperation(runtime, done)
    }

    /** Call inside a transaction. */
    private fun rememberFiles(serverId: String, pack: PreparedPack) {
        Mods.deleteWhere { (Mods.serverId eq serverId) and (Mods.packageKey eq PACK_KEY) }
        val modId = UUID.randomUUID().toString()
        Mods.insert {
            it[id] = modId
            it[Mods.serverId] = serverId
            it[packageKey] = PACK_KEY
            it[namespace] = BepInExPack.NAMESPACE
            it[name] = BepInExPack.NAME
            it[version] = pack.version
            it[sourceKind] = "THUNDERSTORE"
            it[archiveSha256] = pack.archiveSha256
            it[state] = "ENABLED"
            it[clientLabel] = "UNKNOWN"
            it[installedAt] = clock.now()
        }
        for (file in pack.files) ModFiles.insert {
            it[ModFiles.modId] = modId
            it[path] = file.path
            it[sha256] = file.sha256
            it[size] = file.size
            it[kind] = if (BepInExPack.isConfig(file.path)) "CONFIG" else "FILE"
        }
    }

    // ---- when the panel starts ----

    /** Goes on with what was unfinished, and after a reboot starts the servers that were running before it. */
    suspend fun resume() = withContext(Dispatchers.IO) {
        try {
            Files.createDirectories(host.paths.staging)
            Files.list(host.paths.staging).use { all -> all.toList() }.forEach(::deleteTree)
        } catch (e: IOException) {
            log.error("{} cannot be used, so nothing can be installed", host.paths.staging, e)
        }
        val servers = monitor.loadAll().associateBy { it.id }
        for (operation in operations.unfinished()) servers[operation.serverId]?.let {
            log.info("Going on with {} of server {}", operation.kind, operation.serverId)
            run(it, operation)
        }

        val boot = host.bootId() ?: return@withContext
        val before = db.query { PanelState.selectAll().where { PanelState.key eq BOOT }.singleOrNull()?.get(PanelState.value) }
        if (before != null && before != boot) startAgain(servers.values)
        // Last: if the panel stops in the middle, the next one looks at the servers again.
        db.query {
            PanelState.deleteWhere { PanelState.key eq BOOT }
            PanelState.insert { it[key] = BOOT; it[value] = boot }
        }
    }

    private suspend fun startAgain(servers: Collection<ServerRuntime>) {
        for (runtime in servers) {
            if (desired(runtime.id) != DesiredState.RUNNING || monitor.ask(runtime)?.ended != true) continue
            try {
                requireStartable(runtime)
                val operation = db.query {
                    operations.begin(runtime.id, OperationKind.START, null).also { audit(clock.now(), SYSTEM, null, "CatoPanel", "server.start", runtime.id, "after a reboot") }
                }
                runtime.console.note("Started again after the machine was restarted", clock.now())
                run(runtime, operation)
            } catch (e: ProblemException) {
                log.warn("Server {} was not started after the reboot: {}", runtime.id, e.title)
                runtime.console.note("Not started after the machine was restarted. ${e.title}", clock.now())
                continue
            }
            // Loading a world takes a lot of the machine. Not all of them at the same time.
            delay(pace.betweenStarts)
        }
    }

    private companion object {
        const val BOOT = "boot-id"
        const val ID_LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789"
        val SYSTEM = Client("local", null, "panel")

        fun newServerId(): String = generateSequence { randomBytes(32).map { it.toInt() and 0xFF } }.flatten()
            // Without this, the first letters of the alphabet would come up more often.
            .filter { it < 252 }.take(12).map { ID_LETTERS[it % 36] }.joinToString("")
    }
}

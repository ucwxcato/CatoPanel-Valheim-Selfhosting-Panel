package dev.catopanel.daemon.servers

import dev.catopanel.core.launch.Runner
import dev.catopanel.core.lifecycle.Notice
import dev.catopanel.core.lifecycle.ServerState
import dev.catopanel.core.lifecycle.UnitStatus
import dev.catopanel.core.lifecycle.observe
import dev.catopanel.core.logs.LogFacts
import dev.catopanel.core.logs.ServerLog
import dev.catopanel.core.steam.AppManifest
import dev.catopanel.core.steam.SteamOutput
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.service.notFound
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.supervisor.ServerUnit
import dev.catopanel.host.supervisor.SupervisorException
import dev.catopanel.host.supervisor.UnitKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/** How often things are looked at, in milliseconds. */
class Pace(val units: Long = 2_000, val logs: Long = 250, val stats: Long = 5_000, val settle: Long = 250, val afterStart: Long = 1_500, val betweenStarts: Long = 15_000)

/** The live side of one server. */
class ServerRuntime(val id: String, host: HostSystem) {
    val unit = ServerUnit(UnitKind.SERVER, id)
    val steamUnit = ServerUnit(UnitKind.STEAMCMD, id)

    private val tracker = ServerLog(ZoneId.systemDefault())
    @Volatile private var steamRun = SteamOutput()
    val console = ConsoleLog(host.paths.logs(id).resolve("console.log"), "server", ROTATE_AT, host.logRotations, tracker::line)
    val steam = ConsoleLog(host.paths.logs(id).resolve("steamcmd.log"), "steamcmd", ROTATE_AT, host.logRotations) { text, _ -> steamRun.line(text); null }

    @Volatile var record: ServerRecord? = null
    @Volatile var gameBuild: String? = null

    /** A start now would use something else than the last one did. */
    @Volatile var changedSinceStart = false
    @Volatile var status: UnitStatus? = null
    @Volatile var operation: Operation? = null

    val facts: LogFacts get() = synchronized(console) { tracker.facts }
    val steamProgress get() = steamRun.progress
    fun newSteamRun() { steamRun = SteamOutput() }

    val detail = MutableStateFlow<ServerDetail?>(null)
    val stats = MutableStateFlow<StatsUpdate?>(null)
    private val samples = ArrayDeque<SampleView>()
    private var previous: Triple<Long, Long, Long>? = null // pid, CPU time, moment

    @Synchronized fun samples(): List<SampleView> = samples.toList()

    @Synchronized
    fun sample(host: HostSystem, hostView: HostView?, at: Long, nanos: Long) {
        val status = status
        val usage = status?.controlGroup?.takeIf { status.mainPid != 0L }?.let(host.resources::server)
        val before = previous
        previous = if (usage == null) null else Triple(checkNotNull(status).mainPid, usage.cpuMicros, nanos)
        val percent = if (usage != null && before != null && before.first == status.mainPid && nanos > before.third && usage.cpuMicros >= before.second) {
            (usage.cpuMicros - before.second) * 100_000.0 / (nanos - before.third)
        } else null
        val sample = SampleView(at, percent, usage?.memoryBytes, usage?.cgroupMemoryBytes)
        samples += sample
        if (samples.size > 720) samples.removeFirst()
        stats.value = StatsUpdate(sample, hostView)
    }

    private companion object { const val ROTATE_AT = 50L * 1024 * 1024 }
}

/** Watches every server, whether or not someone is looking, and shares what it sees with everyone who is. */
class Monitor(private val db: PanelDatabase, private val key: PanelKey, private val host: HostSystem, private val clock: Clock, val pace: Pace) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val runtimes = ConcurrentHashMap<String, ServerRuntime>()
    private val loading = Mutex()
    private val states = MutableStateFlow(emptyMap<String, Pair<String, String>>())

    /** Name and state of every server that is loaded. */
    val overview: StateFlow<Map<String, Pair<String, String>>> get() = states

    fun state(serverId: String): String = states.value[serverId]?.second ?: ServerState.UNKNOWN.name

    /** The server, loaded now if it is new. */
    suspend fun get(serverId: String): ServerRuntime = runtimes[serverId] ?: loading.withLock {
        runtimes[serverId] ?: withContext(Dispatchers.IO) {
            val runtime = ServerRuntime(serverId, host)
            reload(runtime)
            runtime.console.load(clock.now())
            runtime.steam.load(clock.now())
            ask(listOf(runtime))
            runtimes[serverId] = runtime
            publish(runtime)
            runtime
        }
    }

    suspend fun loadAll(): List<ServerRuntime> = db.query { Servers.selectAll().where { Servers.deletedAt.isNull() }.map { it[Servers.id] } }.mapNotNull {
        try {
            get(it)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("Server {} could not be loaded", it, e)
            null
        }
    }

    fun forget(serverId: String) {
        runtimes.remove(serverId)
        states.update { it - serverId }
    }

    /** Call after changing anything about the server in the database or on disk. */
    suspend fun reload(runtime: ServerRuntime) = withContext(Dispatchers.IO) {
        val (record, mods, files) = db.query { Triple(loadRecord(runtime.id, key), modFingerprint(runtime.id), fileStamp(runtime.id)) }
        if (record == null) throw notFound()
        runtime.changedSinceStart = record.lastStart?.let { last ->
            last.mods != mods || last.files != files || record.settings?.let { host.specOf(runtime.id, it) }?.let { key.hmac(it.sha256) } != last.launchHmac
        } == true
        runtime.record = record
        runtime.operation = record.lastOperation
        runtime.gameBuild = manifest(runtime.id)?.build
        publish(runtime)
    }

    fun manifest(serverId: String): AppManifest? = try {
        host.files(serverId).read("game/${AppManifest.FILE}", 1024 * 1024)?.let { AppManifest.parse(it.decodeToString()) }
    } catch (e: FileRefused) {
        log.warn("The install record of {} was refused: {}", serverId, e.message)
        null
    } catch (_: IOException) {
        null
    }

    fun setOperation(runtime: ServerRuntime, operation: Operation) {
        runtime.operation = operation
        publish(runtime)
    }

    /** Asks systemd now. Null if it does not answer. */
    fun ask(runtime: ServerRuntime): UnitStatus? = ask(listOf(runtime)).let { runtime.status }

    private fun ask(servers: Collection<ServerRuntime>) {
        val answer = try {
            host.supervisor.status(servers.map { it.unit })
        } catch (e: SupervisorException) {
            log.warn(e.message)
            emptyMap()
        } catch (e: IOException) {
            log.warn("systemctl could not be run: {}", e.message)
            emptyMap()
        }
        for (runtime in servers) {
            runtime.status = answer[runtime.unit]
            if (runtime.record != null) publish(runtime)
        }
    }

    /** Works out what to show from everything known, and tells the viewers if that changed. */
    private fun publish(runtime: ServerRuntime) = synchronized(runtime) {
        val record = runtime.record ?: return@synchronized
        val status = runtime.status
        val facts = runtime.facts
        val seen = observe(record.install, record.desired, status, facts, clock.now())
        val up = seen.state == ServerState.RUNNING || seen.state == ServerState.STARTING || seen.state == ServerState.STOPPING
        val current = up && facts.runSeenAt != null && facts.runSeenAt!! >= status!!.startedAt
        val settings = record.settings
        val updated = record.lastStart != null && settings?.runner == Runner.BEPINEX && record.lastStart.build != runtime.gameBuild && !up
        val installing = runtime.operation?.takeIf { it.finishedAt == null && it.phase == Phase.GAME }?.let { runtime.steamProgress }
        runtime.detail.value = ServerDetail(
            record.id, record.name, seen.state.name, record.createdAt, record.desired.name,
            (seen.notices + if (updated) setOf(Notice.GAME_UPDATED) else emptySet()).map { it.name },
            status?.startedAt?.takeIf { up && it > 0 }, status?.restarts ?: 0,
            settings?.runner?.name, settings?.world, settings?.port, settings?.crossplay,
            facts.joinCode.takeIf { current }, facts.gameVersion, runtime.gameBuild, record.packVersion, facts.lastSaveAt,
            when {
                !up || seen.state == ServerState.STARTING && !facts.ready -> PlayersView(0, emptyList())
                // Without readable lines for this run, nobody can say who is there.
                !current -> PlayersView()
                else -> PlayersView(facts.online.count, facts.online.players?.map { PlayerView(it.name, it.since) })
            },
            record.draftRevision != record.appliedRevision,
            status != null && !status.ended && runtime.changedSinceStart,
            runtime.operation?.view(installing?.phase, installing?.percent),
        )
        states.update { it + (record.id to (record.name to seen.state.name)) }
    }

    fun readLogs(runtime: ServerRuntime) {
        val before = runtime.console.changes.value to runtime.steam.changes.value
        runtime.console.poll(clock.now())
        runtime.steam.poll(clock.now())
        if (before != runtime.console.changes.value to runtime.steam.changes.value) publish(runtime)
    }

    fun hostView(): HostView? = host.resources.host()?.let { HostView(it.cores, it.load, it.memoryTotal, it.memoryAvailable, it.diskTotal, it.diskFree) }

    fun start(scope: CoroutineScope) {
        scope.every(pace.units) { ask(runtimes.values) }
        scope.every(pace.logs) { runtimes.values.forEach { runtime -> guarded("read the log of ${runtime.id}") { readLogs(runtime) } } }
        scope.every(pace.stats) {
            val view = hostView()
            runtimes.values.forEach { it.sample(host, view, clock.now(), System.nanoTime()) }
        }
    }

    private fun CoroutineScope.every(ms: Long, block: () -> Unit) = launch(Dispatchers.IO) {
        while (true) {
            guarded("watch the servers", block)
            delay(ms)
        }
    }

    /** One bad file must not end the watching of all the others. */
    private fun guarded(what: String, block: () -> Unit) = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.error("Could not {}", what, e)
    }
}

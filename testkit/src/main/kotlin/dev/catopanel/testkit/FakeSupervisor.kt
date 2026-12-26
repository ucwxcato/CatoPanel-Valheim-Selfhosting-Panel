package dev.catopanel.testkit

import dev.catopanel.core.lifecycle.UnitActivity
import dev.catopanel.core.lifecycle.UnitStatus
import dev.catopanel.core.steam.AppManifest
import dev.catopanel.host.HostPaths
import dev.catopanel.host.stats.HostUsage
import dev.catopanel.host.stats.Resources
import dev.catopanel.host.stats.ServerUsage
import dev.catopanel.host.supervisor.ServerUnit
import dev.catopanel.host.supervisor.Supervisor
import dev.catopanel.host.supervisor.SupervisorException
import dev.catopanel.host.supervisor.UnitKind
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Behaves like systemd with the units from `deploy/`, a Valheim server and SteamCMD, all without a real process. */
class FakeSupervisor(private val paths: HostPaths, private val now: () -> Long = System::currentTimeMillis) : Supervisor, Resources, AutoCloseable {
    /** Things a test can change while the panel runs. */
    @Volatile var readyAfterMs = 50L
    @Volatile var stopTakesMs = 50L
    @Volatile var ignoresInterrupt = false
    @Volatile var installTakesMs = 50L
    @Volatile var exitsAtOnceWith: Int? = null
    @Volatile var unreachable = false

    /** Lines SteamCMD prints instead of a success, for each coming run. */
    val steamFailures = ArrayDeque<Pair<Int, String>>()
    val calls = java.util.Collections.synchronizedList(mutableListOf<String>())

    private val clock = Executors.newSingleThreadScheduledExecutor { Thread(it, "fake-supervisor").apply { isDaemon = true } }
    private val units = HashMap<ServerUnit, UnitStatus>()
    private val runs = HashMap<ServerUnit, Int>()
    private val pids = AtomicLong(1000)
    private val cpu = AtomicLong()

    @Synchronized override fun status(units: Collection<ServerUnit>): Map<ServerUnit, UnitStatus> =
        if (unreachable) throw SupervisorException("systemctl did not answer.") else units.associateWith { this.units[it] ?: UnitStatus.STOPPED }

    @Synchronized override fun start(unit: ServerUnit) {
        calls += "start ${unit.unitName}"
        if (unreachable) throw SupervisorException("systemctl did not answer.")
        if ((units[unit] ?: UnitStatus.STOPPED).activity.let { it == UnitActivity.ACTIVE || it == UnitActivity.ACTIVATING }) return
        if (unit.kind == UnitKind.STEAMCMD) install(unit) else launch(unit)
    }

    private fun launch(unit: ServerUnit, restarts: Int = 0) {
        val run = nextRun(unit)
        exitsAtOnceWith?.let {
            units[unit] = UnitStatus(UnitActivity.FAILED, result = "exit-code", exitCode = it, startedAt = now())
            return
        }
        units[unit] = UnitStatus(UnitActivity.ACTIVE, mainPid = pids.incrementAndGet(), startedAt = now(), restarts = restarts, controlGroup = "/fake/${unit.id}")
        print(unit.id, "[UnityMemory] Configuration Parameters - Can be set up in boot.config")
        say(unit.id, "Valheim version: l-1.0.32 (network version 42)")
        after(readyAfterMs, unit, run) { say(unit.id, "Opened Steam server", "Game server connected") }
    }

    private fun install(unit: ServerUnit) {
        val run = nextRun(unit)
        units[unit] = UnitStatus(UnitActivity.ACTIVATING, mainPid = pids.incrementAndGet(), startedAt = now())
        steam(unit.id, " Update state (0x61) downloading, progress: 42.00 (919000000 / 2187879577)")
        after(installTakesMs, unit, run) {
            val failure = steamFailures.removeFirstOrNull()
            if (failure != null) {
                steam(unit.id, failure.second)
                units[unit] = UnitStatus(UnitActivity.FAILED, result = "exit-code", exitCode = failure.first, startedAt = now())
            } else {
                val game = Files.createDirectories(paths.servers.resolve(unit.id).resolve("game/steamapps")).parent
                Files.writeString(game.resolve(FakeValheim.BINARY), "a pretend game")
                Files.writeString(game.resolve(AppManifest.FILE), "\"AppState\"\n{\n\t\"StateFlags\"\t\t\"4\"\n\t\"buildid\"\t\t\"27032955\"\n}\n")
                steam(unit.id, "Success! App '896660' fully installed.")
                units[unit] = UnitStatus.STOPPED.copy(startedAt = now())
            }
        }
    }

    @Synchronized override fun stop(unit: ServerUnit) {
        calls += "stop ${unit.unitName}"
        val status = units[unit] ?: return
        if (status.waitingToRestart) {
            nextRun(unit)
            units[unit] = UnitStatus.STOPPED
        }
        if (status.activity != UnitActivity.ACTIVE) return
        val run = nextRun(unit)
        units[unit] = status.copy(activity = UnitActivity.DEACTIVATING)
        if (!ignoresInterrupt) after(stopTakesMs, unit, run) {
            say(unit.id, "Shutting down", "World save (5/5) done. Total time [41ms]", "Net scene destroyed")
            units[unit] = UnitStatus.STOPPED.copy(startedAt = status.startedAt)
        }
    }

    @Synchronized override fun kill(unit: ServerUnit) {
        calls += "kill ${unit.unitName}"
        val status = units[unit] ?: return
        when (status.activity) {
            UnitActivity.DEACTIVATING -> { nextRun(unit); units[unit] = UnitStatus(UnitActivity.FAILED, result = "signal", exitCode = 9, startedAt = status.startedAt) }
            UnitActivity.ACTIVE -> crash(unit.id)
            else -> Unit
        }
    }

    /** Ends the server as if the game had failed. It comes back after [restartAfterMs], like the real unit. */
    @Synchronized fun crash(id: String, restartAfterMs: Long = 100) {
        val unit = ServerUnit(UnitKind.SERVER, id)
        val status = units.getValue(unit)
        val run = nextRun(unit)
        units[unit] = UnitStatus(UnitActivity.ACTIVATING, waitingToRestart = true, restarts = status.restarts, result = "signal", exitCode = 11)
        after(restartAfterMs, unit, run) { launch(unit, status.restarts + 1) }
    }

    /** Puts a unit in any state, for example one that a test on real systemd has shown. */
    @Synchronized fun set(unit: ServerUnit, status: UnitStatus) { nextRun(unit); units[unit] = status }

    @Synchronized override fun resetFailed(unit: ServerUnit) {
        calls += "reset-failed ${unit.unitName}"
        if (units[unit]?.activity == UnitActivity.FAILED) units[unit] = UnitStatus.STOPPED
    }

    override fun server(controlGroup: String) = ServerUsage(cpu.addAndGet(900_000), 1_455_000_000, 2_242_000_000)
    override fun host() = HostUsage(8, 0.42, 32_000_000_000, 19_000_000_000, 500_000_000_000, 117_000_000_000)

    /** Lines with the game's own time in front. */
    fun say(id: String, vararg lines: String) = lines.forEach { print(id, "${STAMP.format(Instant.ofEpochMilli(now()).atZone(ZoneId.systemDefault()))}: $it") }
    fun print(id: String, line: String) = append(paths.logs(id).resolve("console.log"), line)
    private fun steam(id: String, line: String) = append(paths.logs(id).resolve("steamcmd.log"), line)
    private fun append(file: Path, line: String) { Files.writeString(file, "$line\n", CREATE, APPEND) }

    private fun nextRun(unit: ServerUnit) = runs.merge(unit, 1, Int::plus)!!
    private fun after(ms: Long, unit: ServerUnit, run: Int, block: () -> Unit) {
        clock.schedule({ synchronized(this) { if (runs[unit] == run) block() } }, ms, TimeUnit.MILLISECONDS)
    }

    override fun close() { clock.shutdownNow() }

    private companion object { val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss") }
}

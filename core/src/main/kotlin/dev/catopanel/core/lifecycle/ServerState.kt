package dev.catopanel.core.lifecycle

import dev.catopanel.core.logs.LogFacts

enum class InstallState {
    NOT_INSTALLED,
    INSTALLING,
    INSTALLED,
    FAILED,

    /** The game is there, but the BepInEx pack this server is set to use is not. */
    PACK_FAILED,
}

enum class DesiredState { RUNNING, STOPPED }

enum class UnitActivity { INACTIVE, ACTIVATING, ACTIVE, DEACTIVATING, FAILED }

/** What systemd says about one unit. */
data class UnitStatus(
    val activity: UnitActivity,
    /** Waiting before it starts again after a crash. */
    val waitingToRestart: Boolean = false,
    val mainPid: Long = 0,
    /** Start of the current process, or 0. */
    val startedAt: Long = 0,
    val restarts: Int = 0,
    /** "success", "exit-code", "signal", "timeout" and others. */
    val result: String = "success",
    val exitCode: Int = 0,
    val controlGroup: String? = null,
    /** systemd has accepted a start or stop and not finished it. */
    val jobPending: Boolean = false,
) {
    /** The process, if there was one, has ended and nothing is about to start. */
    val ended get() = !jobPending && (activity == UnitActivity.INACTIVE || activity == UnitActivity.FAILED)

    companion object {
        val STOPPED = UnitStatus(UnitActivity.INACTIVE)
    }
}

enum class ServerState { NOT_INSTALLED, INSTALLING, INSTALL_FAILED, STOPPED, STARTING, RUNNING, STOPPING, BACKOFF, CRASHED, UNKNOWN }

/** Something the owner should know that the state alone does not say. */
enum class Notice {
    /** Up for five minutes without saying that it is ready. It is left alone. */
    READINESS_UNKNOWN,

    /** It ended by itself without an error, so systemd does not start it again. */
    STOPPED_UNEXPECTEDLY,

    /** It had to be killed, so the last changes may not be saved. */
    UNSAFE_STOP,
    LAUNCH_FILE_DAMAGED,
    FILES_IN_USE,
    CROSSPLAY_LIBRARY_MISSING,
    PACK_MISSING,

    /** The game changed since the last start, so mods may not fit it yet. */
    GAME_UPDATED,

    /** The game ignored one of its settings. */
    SETTING_REFUSED,
}

data class Observed(val state: ServerState, val notices: Set<Notice> = emptySet())

const val READINESS_WAIT_MS = 5 * 60_000L

/** [unit] is null when systemd could not be asked. */
fun observe(install: InstallState, desired: DesiredState, unit: UnitStatus?, log: LogFacts, now: Long): Observed {
    val live = unit?.activity != null && unit.activity != UnitActivity.INACTIVE && unit.activity != UnitActivity.FAILED
    if (unit != null && !live) when (install) {
        InstallState.NOT_INSTALLED -> return Observed(ServerState.NOT_INSTALLED)
        InstallState.INSTALLING -> return Observed(ServerState.INSTALLING)
        InstallState.FAILED -> return Observed(ServerState.INSTALL_FAILED)
        InstallState.INSTALLED, InstallState.PACK_FAILED -> Unit
    }
    // Lines of an earlier run say nothing about this one.
    val thisRun = log.runSeenAt != null && unit != null && log.runSeenAt >= unit.startedAt
    val state = when {
        unit == null -> ServerState.UNKNOWN
        unit.waitingToRestart -> ServerState.BACKOFF
        unit.activity == UnitActivity.ACTIVE -> if (thisRun && log.ready) ServerState.RUNNING else ServerState.STARTING
        unit.activity == UnitActivity.ACTIVATING -> ServerState.STARTING
        unit.activity == UnitActivity.DEACTIVATING -> ServerState.STOPPING
        unit.activity == UnitActivity.FAILED && desired == DesiredState.RUNNING -> ServerState.CRASHED
        else -> ServerState.STOPPED
    }
    val notices = buildSet {
        if (install == InstallState.PACK_FAILED) add(Notice.PACK_MISSING)
        if (unit == null) return@buildSet
        if (state == ServerState.STARTING && unit.startedAt > 0 && now - unit.startedAt > READINESS_WAIT_MS) add(Notice.READINESS_UNKNOWN)
        if (unit.activity == UnitActivity.INACTIVE && desired == DesiredState.RUNNING) add(Notice.STOPPED_UNEXPECTEDLY)
        if (unit.activity == UnitActivity.FAILED) {
            if (desired == DesiredState.STOPPED && (unit.result == "timeout" || unit.result == "signal")) add(Notice.UNSAFE_STOP)
            if (unit.exitCode == 64 || unit.exitCode == 65) add(Notice.LAUNCH_FILE_DAMAGED)
            if (unit.exitCode == 75) add(Notice.FILES_IN_USE)
        }
        if (live && thisRun && log.crossplayLibraryMissing) add(Notice.CROSSPLAY_LIBRARY_MISSING)
        if (live && thisRun && log.settingRefused) add(Notice.SETTING_REFUSED)
    }
    return Observed(state, notices)
}

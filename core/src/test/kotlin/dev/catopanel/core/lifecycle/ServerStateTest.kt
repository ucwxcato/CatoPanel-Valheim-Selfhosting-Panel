package dev.catopanel.core.lifecycle

import dev.catopanel.core.lifecycle.DesiredState.RUNNING
import dev.catopanel.core.lifecycle.DesiredState.STOPPED
import dev.catopanel.core.logs.LogFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ServerStateTest {
    private val ready = LogFacts(runSeenAt = 1000, worldReady = true, networkReady = true)
    private fun active(startedAt: Long = 900) = UnitStatus(UnitActivity.ACTIVE, mainPid = 5, startedAt = startedAt)
    private fun see(unit: UnitStatus?, desired: DesiredState = RUNNING, log: LogFacts = ready, install: InstallState = InstallState.INSTALLED, now: Long = 2000) =
        observe(install, desired, unit, log, now)

    @Test
    fun `follows the evidence table`() {
        assertEquals(Observed(ServerState.RUNNING), see(active()))
        assertEquals(Observed(ServerState.STARTING), see(active(), log = LogFacts(runSeenAt = 1000, worldReady = true)))
        assertEquals(Observed(ServerState.STARTING), see(active(startedAt = 1500)), "ready lines of the run before")
        assertEquals(Observed(ServerState.STARTING, setOf(Notice.READINESS_UNKNOWN)), see(active(), log = LogFacts(), now = 900 + READINESS_WAIT_MS + 1))
        assertEquals(Observed(ServerState.STOPPING), see(UnitStatus(UnitActivity.DEACTIVATING), STOPPED))
        assertEquals(Observed(ServerState.BACKOFF), see(UnitStatus(UnitActivity.ACTIVATING, waitingToRestart = true)))
        assertEquals(Observed(ServerState.CRASHED), see(UnitStatus(UnitActivity.FAILED, result = "signal", exitCode = 11)))
        assertEquals(Observed(ServerState.STOPPED), see(UnitStatus.STOPPED, STOPPED))
        assertEquals(Observed(ServerState.STOPPED, setOf(Notice.STOPPED_UNEXPECTEDLY)), see(UnitStatus.STOPPED))
        assertEquals(Observed(ServerState.STOPPED, setOf(Notice.UNSAFE_STOP)), see(UnitStatus(UnitActivity.FAILED, result = "timeout"), STOPPED))
        assertEquals(Observed(ServerState.CRASHED, setOf(Notice.LAUNCH_FILE_DAMAGED)), see(UnitStatus(UnitActivity.FAILED, result = "exit-code", exitCode = 65)))
        assertEquals(Observed(ServerState.CRASHED, setOf(Notice.FILES_IN_USE)), see(UnitStatus(UnitActivity.FAILED, result = "exit-code", exitCode = 75)))
        assertEquals(Observed(ServerState.UNKNOWN), see(null))
    }

    @Test
    fun `an install shows until the game itself runs`() {
        assertEquals(Observed(ServerState.INSTALLING), see(UnitStatus.STOPPED, STOPPED, install = InstallState.INSTALLING))
        assertEquals(Observed(ServerState.INSTALL_FAILED), see(UnitStatus.STOPPED, STOPPED, install = InstallState.FAILED))
        assertEquals(Observed(ServerState.STOPPED, setOf(Notice.PACK_MISSING)), see(UnitStatus.STOPPED, STOPPED, install = InstallState.PACK_FAILED))
        assertEquals(ServerState.RUNNING, see(active(), install = InstallState.FAILED).state)
    }
}

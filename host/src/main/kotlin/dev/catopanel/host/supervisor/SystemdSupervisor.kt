package dev.catopanel.host.supervisor

import dev.catopanel.core.lifecycle.UnitActivity
import dev.catopanel.core.lifecycle.UnitStatus
import java.util.concurrent.TimeUnit

/** Uses `systemctl`. The polkit rule in `deploy/` lets the panel control its own units and nothing else. */
class SystemdSupervisor(private val systemctl: String = "/usr/bin/systemctl") : Supervisor {
    override fun status(units: Collection<ServerUnit>): Map<ServerUnit, UnitStatus> {
        if (units.isEmpty()) return emptyMap()
        val byName = units.associateBy { it.unitName }
        return parseShow(run("show", "--timestamp=unix", "--property=$PROPERTIES", *byName.keys.toTypedArray()))
            .mapNotNull { (name, status) -> byName[name]?.let { it to status } }.toMap()
    }

    override fun start(unit: ServerUnit) { run("start", "--no-block", unit.unitName) }
    override fun stop(unit: ServerUnit) { run("stop", "--no-block", unit.unitName) }
    override fun kill(unit: ServerUnit) { run("kill", "--signal=SIGKILL", unit.unitName) }
    override fun resetFailed(unit: ServerUnit) {
        try {
            run("reset-failed", unit.unitName)
        } catch (e: SupervisorException) {
            // systemd forgets units that ended well, and then there is nothing to reset.
            if ("not loaded" !in e.message.orEmpty()) throw e
        }
    }

    private fun run(vararg arguments: String): String {
        // The locale fixes the wording of errors.
        val process = ProcessBuilder(systemctl, "--no-ask-password", "--no-pager", *arguments)
            .redirectErrorStream(true).apply { environment()["LC_ALL"] = "C.UTF-8" }.start()
        process.outputStream.close()
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw SupervisorException("systemctl did not answer.")
        }
        if (process.exitValue() != 0) throw SupervisorException("systemctl ${arguments.first()} failed: ${output.trim().take(300)}")
        return output
    }

    companion object {
        private const val PROPERTIES =
            "Id,LoadState,ActiveState,SubState,MainPID,ExecMainStartTimestamp,NRestarts,Result,ExecMainStatus,ControlGroup,Job"

        /** Blocks of `Name=value`, one per unit, with an empty line between them. */
        fun parseShow(output: String): Map<String, UnitStatus> = output.trim().split(Regex("\n\\s*\n")).mapNotNull { block ->
            val values = block.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            if (values["LoadState"] != "loaded") return@mapNotNull null
            val activity = when (values["ActiveState"]) {
                "inactive" -> UnitActivity.INACTIVE
                "activating" -> UnitActivity.ACTIVATING
                "active", "reloading" -> UnitActivity.ACTIVE
                "deactivating" -> UnitActivity.DEACTIVATING
                "failed" -> UnitActivity.FAILED
                else -> return@mapNotNull null
            }
            values.getValue("Id") to UnitStatus(
                activity,
                waitingToRestart = values["SubState"]?.startsWith("auto-restart") == true,
                mainPid = values["MainPID"]?.toLongOrNull() ?: 0,
                startedAt = (values["ExecMainStartTimestamp"]?.removePrefix("@")?.toLongOrNull() ?: 0) * 1000,
                restarts = values["NRestarts"]?.toIntOrNull() ?: 0,
                result = values["Result"].orEmpty(),
                exitCode = values["ExecMainStatus"]?.toIntOrNull() ?: 0,
                controlGroup = values["ControlGroup"]?.ifEmpty { null },
                jobPending = (values["Job"]?.toLongOrNull() ?: 0) != 0L,
            )
        }.toMap()
    }
}

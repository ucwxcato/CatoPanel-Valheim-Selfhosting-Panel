package dev.catopanel.host.supervisor

import dev.catopanel.core.lifecycle.UnitStatus

enum class UnitKind(val prefix: String) { SERVER("catopanel-server"), STEAMCMD("catopanel-steamcmd") }

data class ServerUnit(val kind: UnitKind, val id: String) {
    init {
        require(ID.matches(id)) { "Not a server ID" }
    }

    val unitName get() = "${kind.prefix}@$id.service"

    private companion object {
        val ID = Regex("[a-z0-9]{12}")
    }
}

class SupervisorException(message: String) : Exception(message)

/** Asks for things to happen. None of these wait until they have: look at [status]. All of them block briefly. */
interface Supervisor {
    /** Units that could not be asked about are missing from the answer. */
    fun status(units: Collection<ServerUnit>): Map<ServerUnit, UnitStatus>
    fun start(unit: ServerUnit)

    /** Interrupts the server, and kills it when it has not ended after 150 seconds. */
    fun stop(unit: ServerUnit)

    /** Kills at once. On its own this counts as a crash and starts the server again, so call [stop] first. */
    fun kill(unit: ServerUnit)

    /** Forgets earlier crashes, which otherwise count towards the limit. */
    fun resetFailed(unit: ServerUnit)
}

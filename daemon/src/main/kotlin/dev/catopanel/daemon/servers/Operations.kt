package dev.catopanel.daemon.servers

import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.db.Operations
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.conflict
import dev.catopanel.host.mods.Move
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

enum class OperationKind(val doing: String) {
    INSTALL("installing"), START("starting"), STOP("stopping"), RESTART("restarting"), KILL("being killed"), DELETE("being deleted"), MODS("changing its mods"),
}

/** NEEDS_ATTENTION: what was asked for is only partly done, and the user has to choose how to go on. */
enum class OperationState { ACTIVE, SUCCEEDED, FAILED, NEEDS_ATTENTION }

enum class Phase { GAME, PACK, FINISH, STOPPING, STARTING }

/** Enough to go on after the panel was restarted in the middle. */
@Serializable
data class OperationDetail(
    /** Sent by the browser, so that a repeated request is not done twice. */
    val key: String? = null,
    val mode: String? = null,
    /** Where this run's SteamCMD output starts. */
    val logGeneration: Long? = null,
    val logOffset: Long? = null,
    /** The install state to go back to if nothing was touched. */
    val before: String? = null,
    /** Renames of mod files that were about to be made, to take them back if they were not finished. */
    val moves: List<Move> = emptyList(),
    val message: String? = null,
)

data class Operation(
    val id: String,
    val serverId: String,
    val kind: OperationKind,
    val state: OperationState,
    val phase: Phase?,
    val detail: OperationDetail,
    val startedAt: Long,
    val finishedAt: Long?,
) {
    fun view(step: String? = null, percent: Double? = null) =
        OperationView(id, kind.name, state.name, phase?.name, step, percent, detail.message, startedAt, finishedAt)

    companion object {
        fun of(row: ResultRow) = Operation(
            row[Operations.id], row[Operations.serverId], OperationKind.valueOf(row[Operations.kind]), OperationState.valueOf(row[Operations.state]),
            row[Operations.phase]?.let(Phase::valueOf), PanelJson.decodeFromString(row[Operations.detailJson]),
            row[Operations.startedAt], row[Operations.finishedAt],
        )
    }
}

/** At most one operation per server, which a unique index guarantees. The rows survive a restart of the panel. */
class OperationStore(private val db: PanelDatabase, private val clock: Clock) {
    /** Call inside a transaction. Refuses if another operation is still running. */
    fun begin(serverId: String, kind: OperationKind, actorId: String?, detail: OperationDetail = OperationDetail()): Operation {
        active(serverId)?.let { throw conflict("OPERATION_IN_PROGRESS", "Wait a moment: the server is still ${it.kind.doing}.") }
        val operation = Operation(UUID.randomUUID().toString(), serverId, kind, OperationState.ACTIVE, null, detail, clock.now(), null)
        Operations.insert {
            it[id] = operation.id
            it[Operations.serverId] = serverId
            it[Operations.kind] = kind.name
            it[state] = operation.state.name
            it[detailJson] = PanelJson.encodeToString(detail)
            it[Operations.actorId] = actorId
            it[startedAt] = operation.startedAt
        }
        return operation
    }

    /** Call inside a transaction. */
    fun active(serverId: String): Operation? =
        Operations.selectAll().where { (Operations.serverId eq serverId) and Operations.finishedAt.isNull() }.singleOrNull()?.let(Operation::of)

    /** Call inside a transaction. The operation that this same request has already started. */
    fun repeated(actor: Actor, key: String?, kind: OperationKind, serverId: String?): Operation? {
        if (key == null) return null
        return Operations.selectAll().where { (Operations.actorId eq actor.userId) and (Operations.kind eq kind.name) and (Operations.startedAt greater clock.now() - DAY) }
            .map(Operation::of).firstOrNull { it.detail.key == key && (serverId == null || it.serverId == serverId) }
    }

    suspend fun unfinished(): List<Operation> = db.query { Operations.selectAll().where { Operations.finishedAt.isNull() }.map(Operation::of) }

    suspend fun save(operation: Operation) = db.query { write(operation) }

    /** Call inside a transaction. */
    fun write(operation: Operation) {
        Operations.update({ Operations.id eq operation.id }) {
            it[state] = operation.state.name
            it[phase] = operation.phase?.name
            it[detailJson] = PanelJson.encodeToString(operation.detail)
            it[finishedAt] = operation.finishedAt
        }
    }

    private companion object { const val DAY = 86_400_000L }
}

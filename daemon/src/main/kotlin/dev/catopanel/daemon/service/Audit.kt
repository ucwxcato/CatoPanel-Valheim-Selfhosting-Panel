package dev.catopanel.daemon.service

import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.db.AuditEvents
import org.jetbrains.exposed.v1.jdbc.insert
import java.util.UUID

enum class AuditOutcome { OK, FAILED, DENIED }

/**
 * Adds one row, inside the transaction that makes the change, so a change is never saved without its record.
 * [diff] is shown to others: never put a password, code or token in it.
 */
fun audit(
    now: Long,
    client: Client,
    actorId: String?,
    actorName: String,
    action: String,
    serverId: String? = null,
    target: String? = null,
    outcome: AuditOutcome = AuditOutcome.OK,
    diff: Map<String, List<String>> = emptyMap(),
) {
    AuditEvents.insert {
        it[id] = UUID.randomUUID().toString()
        it[at] = now
        it[AuditEvents.actorId] = actorId
        it[AuditEvents.actorName] = actorName
        it[ip] = client.ip.take(45)
        it[AuditEvents.serverId] = serverId
        it[AuditEvents.action] = action
        it[AuditEvents.target] = target
        it[AuditEvents.outcome] = outcome.name
        it[diffJson] = PanelJson.encodeToString(diff)
        it[requestId] = client.requestId
    }
}

fun audit(now: Long, actor: Actor, action: String, serverId: String? = null, target: String? = null, outcome: AuditOutcome = AuditOutcome.OK, diff: Map<String, List<String>> = emptyMap()) =
    audit(now, actor.client, actor.userId, actor.username, action, serverId, target, outcome, diff + (actor.via?.let { mapOf("via" to listOf(it)) } ?: emptyMap()))

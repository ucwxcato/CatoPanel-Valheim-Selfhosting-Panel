package dev.catopanel.daemon.service

import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.db.AuditEvents
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll

/** What the activity pages can be narrowed to, and how those actions start. */
enum class ActivityGroup(vararg val prefixes: String) {
    SERVER("server."),
    SETTINGS("settings."),
    PLAYERS("lists."),
    MODS("mods."),
    FILES("files.", "sftp."),
    PEOPLE("access.", "invite.", "users."),
    SIGN_IN("auth."),

    /** Everything that was refused or did not work, whatever it was. */
    PROBLEMS,
}

@Serializable
data class ActivityView(
    val id: String,
    val at: Long,
    val actor: String,
    /** Only for people who may see the whole panel's activity: it tells where someone lives, roughly. */
    val ip: String? = null,
    val serverId: String? = null,
    val serverName: String? = null,
    val action: String,
    val target: String? = null,
    val outcome: AuditOutcome,
    val details: Map<String, List<String>>,
)

/** @property next send it as `before` to get older entries; absent at the end */
@Serializable
data class ActivityPage(val events: List<ActivityView>, val next: String? = null)

class ActivityService(private val db: PanelDatabase, private val clock: Clock, private val keepDays: Int) {
    /** Newest first. Without [serverId], everything on the panel. */
    suspend fun page(serverId: String?, group: String?, before: String?): ActivityPage {
        val wanted = group?.let { name -> ActivityGroup.entries.firstOrNull { it.name == name } ?: throw badQuery() }
        val from = before?.let { cursor(it) ?: throw badQuery() }
        val rows = db.query {
            val query = AuditEvents.selectAll()
            if (serverId != null) query.andWhere { AuditEvents.serverId eq serverId }
            if (from != null) query.andWhere { (AuditEvents.at less from.first) or ((AuditEvents.at eq from.first) and (AuditEvents.id less from.second)) }
            if (wanted == ActivityGroup.PROBLEMS) query.andWhere { AuditEvents.outcome neq AuditOutcome.OK.name }
            else if (wanted != null) query.andWhere { wanted.prefixes.map<String, Op<Boolean>> { AuditEvents.action like "$it%" }.reduce { a, b -> a or b } }
            val found = query.orderBy(AuditEvents.at to SortOrder.DESC, AuditEvents.id to SortOrder.DESC).limit(PAGE + 1).toList()
            val names = Servers.selectAll().where { Servers.id inList found.mapNotNull { it[AuditEvents.serverId] }.toSet() }.associate { it[Servers.id] to it[Servers.displayName] }
            found.map { row ->
                val server = row[AuditEvents.serverId]
                ActivityView(
                    row[AuditEvents.id], row[AuditEvents.at], row[AuditEvents.actorName], if (serverId == null) row[AuditEvents.ip]?.ifEmpty { null } else null,
                    server, server?.let(names::get), row[AuditEvents.action], row[AuditEvents.target], AuditOutcome.valueOf(row[AuditEvents.outcome]),
                    PanelJson.decodeFromString(row[AuditEvents.diffJson]),
                )
            }
        }
        val events = rows.take(PAGE)
        return ActivityPage(events, if (rows.size > PAGE) events.last().let { "${it.at}_${it.id}" } else null)
    }

    /** The only thing that ever removes an entry. */
    suspend fun dropOld(): Int = db.query { AuditEvents.deleteWhere { at less clock.now() - keepDays * DAY_MS } }

    private fun cursor(text: String): Pair<Long, String>? = text.split('_').takeIf { it.size == 2 }?.let { (at, id) -> at.toLongOrNull()?.to(id) }
    private fun badQuery() = ProblemException(HttpStatusCode.BadRequest, "BAD_REQUEST", "The request could not be read.")

    companion object {
        const val PAGE = 50
        private const val DAY_MS = 86_400_000L
    }
}

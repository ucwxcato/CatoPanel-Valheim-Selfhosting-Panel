package dev.catopanel.daemon.servers

import dev.catopanel.core.files.decodeText
import dev.catopanel.core.lists.IdProblem
import dev.catopanel.core.lists.ListKind
import dev.catopanel.core.lists.PlayerList
import dev.catopanel.core.lists.checkId
import dev.catopanel.core.lists.playerKey
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.conflict
import dev.catopanel.daemon.service.invalid
import dev.catopanel.daemon.service.liveServer
import dev.catopanel.daemon.service.notFound
import dev.catopanel.host.fs.ServerFiles
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

@Serializable class ListEntryView(val id: String, val problem: IdProblem? = null, val spaced: Boolean, val duplicate: Boolean, val alsoOn: List<String>)
@Serializable class ListView(val kind: String, val hash: String, val text: String? = null, val entries: List<ListEntryView>)
@Serializable class ListsView(val lists: List<ListView>)
@Serializable class ListChange(val add: String? = null, val remove: String? = null, val text: String? = null, val confirmLockout: Boolean = false)

private val ListKind.id get() = name.lowercase()

/** The game rereads these files by itself within about ten seconds, so nothing has to be restarted. */
class PlayerListService(private val db: PanelDatabase, private val files: FileService) {
    private class OnDisk(val hash: String, val text: String?) { val list = PlayerList.parse(text.orEmpty()) }

    private suspend fun load(serverId: String, kind: ListKind): OnDisk {
        val bytes = files.bytes(serverId, path(kind)) ?: return OnDisk(NO_FILE, "")
        return OnDisk(ServerFiles.sha256(bytes), decodeText(bytes))
    }

    suspend fun view(serverId: String): ListsView {
        if (db.query { liveServer(serverId) } == null) throw notFound()
        val all = ListKind.entries.associateWith { load(serverId, it) }
        return ListsView(all.map { (kind, disk) ->
            ListView(kind.id, disk.hash, disk.text, disk.list.entries.map { entry ->
                val others = all.filter { (other, its) -> other != kind && playerKey(entry.id) in its.list.players }.keys
                ListEntryView(entry.id, entry.problem, entry.spaced, entry.duplicate, others.map { it.id })
            })
        })
    }

    suspend fun change(actor: Actor, serverId: String, list: String, hash: String, change: ListChange): ListsView {
        val kind = ListKind.entries.firstOrNull { it.id == list } ?: throw notFound()
        if (listOfNotNull(change.add, change.remove, change.text).size != 1) throw ProblemException(HttpStatusCode.BadRequest, "BAD_REQUEST", "The request could not be read.")
        val old = load(serverId, kind)
        if (old.hash != hash) throw conflict("CHANGED_ON_DISK", "This list has changed since you opened it.")
        if (old.text == null) throw conflict("NOT_TEXT", "This file is not text, so it cannot be changed here.")
        val new = when {
            change.add != null -> {
                checkId(change.add).problem?.takeIf { it.blocks }?.let { throw invalid("add", message(it)) }
                old.list.add(change.add)
            }
            change.remove != null -> old.list.remove(change.remove)
            else -> PlayerList.parse(checkNotNull(change.text))
        }
        if (new.text == old.text) return view(serverId)
        // As soon as one entry is on it, the game lets nobody else in.
        if (kind == ListKind.PERMITTED && old.list.entries.isEmpty() && new.entries.isNotEmpty() && !change.confirmLockout) {
            throw conflict("LOCKS_OUT", "With the first player on this list, nobody else can join any more.")
        }
        val diff = mapOf("added" to (new.players - old.list.players).take(50), "removed" to (old.list.players - new.players).take(50))
        files.saveList(actor, serverId, path(kind), hash, diff, new.text)
        return view(serverId)
    }

    private fun path(kind: ListKind) = "save/${kind.fileName}"

    private fun message(problem: IdProblem) = when (problem) {
        IdProblem.WRONG_CASE -> "The game needs the exact capitals: Steam_, Xbox_ or V_."
        IdProblem.BAD_NUMBER -> "The number after the prefix is not complete. A Steam ID has 17 digits."
        else -> "Enter one player ID."
    }
}

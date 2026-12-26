package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.servers.ConfigChange
import dev.catopanel.daemon.servers.FileService
import dev.catopanel.daemon.servers.ListChange
import dev.catopanel.daemon.servers.PlayerListService
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.Route
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.serialization.Serializable

@Serializable private class TextBody(val text: String)
@Serializable private class PathBody(val path: String)
@Serializable private class MoveBody(val from: String, val to: String)
@Serializable private class ExtractBody(val path: String, val to: String)
@Serializable private class ConfigBody(val changes: List<ConfigChange>)

/** Text up to 5 MB, which JSON can make longer. */
private const val TEXT_BODY = 12 * 1024 * 1024

/** The scopes here are the least a route needs. FileService then asks FilePolicy about every single file. */
fun Route.fileRoutes(api: Api, files: FileService, lists: PlayerListService) = with(api) {
    val view = Need.Scopes(Scope.SERVER_FILES_VIEW)
    val edit = Need.Scopes(Scope.SERVER_FILES_EDIT)

    operation(HttpMethod.Get, "/servers/{serverId}/lists", Need.Scopes(Scope.SERVER_LISTS_VIEW)) { respond(lists.view(path("serverId"))) }
    operation(HttpMethod.Put, "/servers/{serverId}/lists/{list}", Need.Scopes(Scope.SERVER_LISTS_EDIT)) {
        respond(lists.change(actor, path("serverId"), path("list"), version(), body<ListChange>(TEXT_BODY)))
    }

    operation(HttpMethod.Get, "/servers/{serverId}/files", view) { respond(files.folder(actor, path("serverId"), call.request.queryParameters["path"].orEmpty())) }
    operation(HttpMethod.Get, "/servers/{serverId}/files/content", view) { respond(files.content(actor, path("serverId"), query("path"))) }
    operation(HttpMethod.Put, "/servers/{serverId}/files/content", edit) {
        respond(files.save(actor, path("serverId"), query("path"), version(), body<TextBody>(TEXT_BODY).text))
    }
    operation(HttpMethod.Get, "/servers/{serverId}/files/count", view) { respond(files.count(actor, path("serverId"), query("path"))) }
    operation(HttpMethod.Post, "/servers/{serverId}/files/upload", edit) {
        val replace = call.request.queryParameters["replace"] == "true"
        files.upload(actor, path("serverId"), query("path"), replace, call.request.contentLength()) { call.receiveChannel().toInputStream() }
        done()
    }
    operation(HttpMethod.Get, "/servers/{serverId}/files/download", view) {
        val download = files.download(actor, path("serverId"), query("path"))
        // Always saved, never shown: a file could hold a page that would then run with the panel's rights.
        call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileNameAsterisk, download.name).toString())
        call.respondOutputStream(ContentType.Application.OctetStream, contentLength = download.size) { download.write(this) }
    }
    operation(HttpMethod.Post, "/servers/{serverId}/files/mkdir", edit) {
        files.makeFolder(actor, path("serverId"), body<PathBody>().path)
        done()
    }
    operation(HttpMethod.Post, "/servers/{serverId}/files/move", edit) {
        val body = body<MoveBody>()
        files.move(actor, path("serverId"), body.from, body.to)
        done()
    }
    operation(HttpMethod.Post, "/servers/{serverId}/files/delete", edit) {
        files.delete(actor, path("serverId"), body<PathBody>().path)
        done()
    }
    operation(HttpMethod.Post, "/servers/{serverId}/files/extract", edit) {
        val body = body<ExtractBody>()
        files.extract(actor, path("serverId"), body.path, body.to)
        done()
    }
    operation(HttpMethod.Get, "/servers/{serverId}/files/versions", view) { respond(files.versions(actor, path("serverId"), query("path"))) }
    operation(HttpMethod.Get, "/servers/{serverId}/files/versions/{versionId}", view) { respond(files.version(actor, path("serverId"), path("versionId"))) }

    operation(HttpMethod.Get, "/servers/{serverId}/configs", view) { respond(files.config(actor, path("serverId"), query("path"))) }
    operation(HttpMethod.Put, "/servers/{serverId}/configs", edit) {
        respond(files.changeConfig(actor, path("serverId"), query("path"), version(), body<ConfigBody>(TEXT_BODY).changes))
    }
}

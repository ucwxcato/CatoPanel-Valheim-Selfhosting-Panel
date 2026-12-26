package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.core.mods.ClientLabel
import dev.catopanel.daemon.servers.ModService
import io.ktor.http.HttpMethod
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.routing.Route
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.serialization.Serializable

@Serializable private class PackageBody(val `package`: String)
@Serializable private class InstallModsBody(val planId: String, val hash: String, val dependencies: Boolean = true)
@Serializable private class EnabledBody(val enabled: Boolean)
@Serializable private class LabelBody(val label: ClientLabel? = null, val note: String = "")

/** All but looking needs `server.mods.manage`, because a mod is a program that runs on the machine. */
fun Route.modRoutes(api: Api, mods: ModService) = with(api) {
    val view = Need.Scopes(Scope.SERVER_MODS_VIEW)
    val manage = Need.Scopes(Scope.SERVER_MODS_MANAGE)

    operation(HttpMethod.Get, "/servers/{serverId}/mods", view) { respond(mods.view(path("serverId"))) }
    operation(HttpMethod.Get, "/servers/{serverId}/mods/newest", view) { respond(mods.newest(path("serverId"))) }
    operation(HttpMethod.Post, "/servers/{serverId}/mods/plan", manage) { respond(mods.plan(actor, path("serverId"), body<PackageBody>().`package`)) }
    operation(HttpMethod.Post, "/servers/{serverId}/mods/plan/upload", manage) {
        respond(mods.plan(actor, path("serverId"), query("name"), call.request.contentLength()) { call.receiveChannel().toInputStream() })
    }
    operation(HttpMethod.Delete, "/servers/{serverId}/mods/plan/{planId}", manage) {
        mods.discard(actor, path("serverId"), path("planId"))
        done()
    }
    operation(HttpMethod.Post, "/servers/{serverId}/mods/install", manage) {
        val body = body<InstallModsBody>()
        respond(mods.install(actor, path("serverId"), body.planId, body.hash, body.dependencies))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/mods/reconcile", manage) { respond(mods.reconcile(actor, path("serverId"))) }
    operation(HttpMethod.Put, "/servers/{serverId}/mods/{modId}/enabled", manage) {
        respond(mods.setEnabled(actor, path("serverId"), path("modId"), body<EnabledBody>().enabled))
    }
    operation(HttpMethod.Put, "/servers/{serverId}/mods/{modId}/label", manage) {
        val body = body<LabelBody>()
        respond(mods.setLabel(actor, path("serverId"), path("modId"), body.label, body.note))
    }
    operation(HttpMethod.Delete, "/servers/{serverId}/mods/{modId}", manage) {
        respond(mods.remove(actor, path("serverId"), path("modId"), call.request.queryParameters["configs"] == "true"))
    }
}

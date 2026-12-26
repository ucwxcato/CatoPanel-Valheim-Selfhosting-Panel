package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.servers.SftpService
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route

fun Route.sftpRoutes(api: Api, sftp: SftpService) = with(api) {
    val need = Need.Scopes(Scope.SERVER_SFTP)
    operation(HttpMethod.Get, "/servers/{serverId}/sftp", need) { respond(sftp.details(actor, path("serverId"))) }
    operation(HttpMethod.Post, "/servers/{serverId}/sftp/password", need, recentSignIn = true) { respond(sftp.createPassword(actor, path("serverId"))) }
    operation(HttpMethod.Delete, "/servers/{serverId}/sftp/password", need) {
        sftp.removePassword(actor, path("serverId"))
        done()
    }
}

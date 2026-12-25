package dev.catopanel.daemon.http

import dev.catopanel.daemon.db.PanelDatabase
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.net.InetAddress

fun Route.healthRoutes(database: PanelDatabase) {
    get("/healthz") {
        call.requireDirectLocal()
        call.respondText("ok")
    }
    get("/readyz") {
        call.requireDirectLocal()
        if (database.isReady()) call.respondText("ready") else call.respondText("database unavailable", status = HttpStatusCode.ServiceUnavailable)
    }
}

/** The proxy also connects from loopback, so its forwarding header is what tells a visitor from a local check. */
private fun ApplicationCall.requireDirectLocal() {
    val forwarded = request.header(HttpHeaders.XForwardedFor) != null || request.header(HttpHeaders.Forwarded) != null
    val peer = request.origin.remoteAddress
    val local = peer == "localhost" || InetAddress.getByName(peer).isLoopbackAddress
    if (forwarded || !local) throw ProblemException(HttpStatusCode.NotFound, "NOT_FOUND", "There is nothing here.")
}

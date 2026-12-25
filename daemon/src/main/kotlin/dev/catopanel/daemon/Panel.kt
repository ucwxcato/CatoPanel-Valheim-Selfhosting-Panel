package dev.catopanel.daemon

import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.http.healthRoutes
import dev.catopanel.daemon.http.installProblems
import dev.catopanel.daemon.http.installSecurityHeaders
import dev.catopanel.daemon.http.webApp
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.util.UUID

val PanelJson = Json { encodeDefaults = true; explicitNulls = false }

fun Application.panel(config: PanelConfig, database: PanelDatabase) {
    install(CallId) {
        // Always our own ID: a visitor must not be able to choose what appears in the audit log.
        generate { UUID.randomUUID().toString() }
        replyToHeader(HttpHeaders.XRequestId)
    }
    install(CallLogging) {
        callIdMdc("requestId")
        // Path only. Query strings may hold searches or file names.
        format { "${it.response.status()?.value ?: "-"} ${it.request.httpMethod.value} ${it.request.path()}" }
    }
    install(ContentNegotiation) { json(PanelJson) }
    installSecurityHeaders()
    installProblems()
    routing {
        healthRoutes(database)
        webApp(Path.of(config.web.root))
    }
}

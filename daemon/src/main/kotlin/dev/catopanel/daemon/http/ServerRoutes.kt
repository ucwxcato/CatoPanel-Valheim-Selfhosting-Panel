package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.core.launch.Runner
import dev.catopanel.core.launch.Secret
import dev.catopanel.core.launch.ServerSettings
import dev.catopanel.daemon.Services
import dev.catopanel.daemon.servers.ConsoleLine
import dev.catopanel.daemon.servers.Cursor
import dev.catopanel.daemon.servers.InstallMode
import dev.catopanel.daemon.servers.StatsView
import dev.catopanel.daemon.service.ServerView
import dev.catopanel.daemon.service.invalid
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
private class CreateBody(val name: String, val world: String, val password: String, val port: Int, val runner: Runner = Runner.BEPINEX)
@Serializable private class DeleteBody(val confirmName: String, val deleteFiles: Boolean = false)
@Serializable private class InstallBody(val mode: String)
@Serializable private class Defaults(val port: Int, val neededDiskBytes: Long, val freeDiskBytes: Long? = null)
@Serializable private class Lines(val lines: List<ConsoleLine>)
@Serializable private class Empty

fun Route.serverRoutes(api: Api, services: Services) = with(api) {
    val access = services.access
    val monitor = services.monitor
    val lifecycle = services.lifecycle

    fun ApiCall.idempotencyKey() = call.request.header("Idempotency-Key")?.also {
        if (it.length > 64) throw badRequest()
    }

    operation(HttpMethod.Get, "/servers", Need.Filtered(Scope.SERVER_VIEW)) { respond(access.servers(actor, monitor::state)) }
    operation(HttpMethod.Post, "/servers", Need.Scopes(Scope.SERVERS_CREATE)) {
        val body = body<CreateBody>()
        val id = lifecycle.create(actor, ServerSettings(body.name, body.world, Secret(body.password), body.port, runner = body.runner), idempotencyKey())
        call.respond(HttpStatusCode.Accepted, access.server(id, monitor::state))
    }
    operation(HttpMethod.Get, "/servers/defaults", Need.Scopes(Scope.SERVERS_CREATE)) {
        respond(Defaults(lifecycle.freePort(), lifecycle.neededDiskBytes(), withContext(Dispatchers.IO) { lifecycle.freeDiskBytes() }))
    }
    operation(HttpMethod.Get, "/servers/{serverId}", Need.Scopes(Scope.SERVER_VIEW)) {
        respond(monitor.get(path("serverId")).detail.filterNotNull().first())
    }
    operation(HttpMethod.Delete, "/servers/{serverId}", Need.Scopes(Scope.SERVER_DELETE), recentSignIn = true) {
        val body = body<DeleteBody>()
        lifecycle.delete(actor, path("serverId"), body.confirmName, body.deleteFiles)
        done()
    }

    operation(HttpMethod.Post, "/servers/{serverId}/actions/start", Need.Scopes(Scope.SERVER_START)) {
        call.respond(HttpStatusCode.Accepted, lifecycle.start(actor, path("serverId"), idempotencyKey()))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/actions/stop", Need.Scopes(Scope.SERVER_STOP)) {
        call.respond(HttpStatusCode.Accepted, lifecycle.stop(actor, path("serverId"), idempotencyKey()))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/actions/restart", Need.Scopes(Scope.SERVER_START, Scope.SERVER_STOP)) {
        call.respond(HttpStatusCode.Accepted, lifecycle.restart(actor, path("serverId"), idempotencyKey()))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/actions/kill", Need.Scopes(Scope.SERVER_KILL)) {
        call.respond(HttpStatusCode.Accepted, lifecycle.kill(actor, path("serverId"), idempotencyKey()))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/install", Need.Scopes(Scope.SERVER_INSTALL)) {
        val name = body<InstallBody>().mode
        val mode = InstallMode.entries.firstOrNull { it.name.lowercase() == name } ?: throw invalid("mode", "Unknown kind of install.")
        call.respond(HttpStatusCode.Accepted, lifecycle.install(actor, path("serverId"), mode, idempotencyKey()))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/install/vanilla", Need.Scopes(Scope.SERVER_SETTINGS_EDIT)) {
        lifecycle.useVanilla(actor, path("serverId"))
        done()
    }

    operation(HttpMethod.Get, "/servers/{serverId}/stats", Need.Scopes(Scope.SERVER_VIEW)) {
        val samples = monitor.get(path("serverId")).samples()
        respond(StatsView(monitor.pace.stats, samples, withContext(Dispatchers.IO) { monitor.hostView() }))
    }

    // ---- live streams ----

    operation(HttpMethod.Get, "/servers/{serverId}/events", Need.Scopes(Scope.SERVER_VIEW)) {
        val runtime = monitor.get(path("serverId"))
        services.streams.respond(this, { who, block -> access.whileAllowed(who, Scope.SERVER_VIEW, runtime.id, block = block) }) {
            coroutineScope {
                // State flows drop what a slow reader misses and keep the newest, which is all that matters here.
                launch { runtime.detail.filterNotNull().collect { send("server", it) } }
                launch { runtime.stats.filterNotNull().collect { send("stats", it) } }
            }
        }
    }
    operation(HttpMethod.Get, "/servers/{serverId}/console/stream", Need.Scopes(Scope.SERVER_CONSOLE_VIEW)) {
        val runtime = monitor.get(path("serverId"))
        val console = when (call.parameters["source"] ?: "server") {
            "server" -> runtime.console
            "steamcmd" -> runtime.steam
            else -> throw invalid("source", "Unknown log.")
        }
        var cursor = (call.request.header("Last-Event-ID") ?: call.parameters["after"])?.let { Cursor.parse(it) }
        services.streams.respond(this, { who, block -> access.whileAllowed(who, Scope.SERVER_CONSOLE_VIEW, runtime.id, block = block) }) {
            while (true) {
                val seen = console.changes.value
                val slice = console.after(cursor, 200)
                if (slice.gap) send("gap", Empty())
                if (slice.lines.isEmpty()) {
                    console.changes.first { it != seen }
                    continue
                }
                send("lines", Lines(slice.lines), slice.lines.last().cursor)
                cursor = Cursor.parse(slice.lines.last().cursor)
            }
        }
    }
    operation(HttpMethod.Get, "/events", Need.Session) {
        services.streams.respond(this, access::whileSignedIn) {
            // The user's own permissions are read again every few seconds, as for every other stream.
            var before: String? = null
            var shown: List<ServerView>? = null
            combine(monitor.overview, access.changes(actor)) { _, mine -> mine }.collect { mine ->
                if (before != null && before != mine) send("access", Empty())
                before = mine
                val servers = access.servers(actor, monitor::state)
                if (servers != shown) send("servers", servers)
                shown = servers
            }
        }
    }
}

package dev.catopanel.daemon

import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.http.Api
import dev.catopanel.daemon.http.Streams
import dev.catopanel.daemon.http.accessRoutes
import dev.catopanel.daemon.http.activityRoutes
import dev.catopanel.daemon.http.authRoutes
import dev.catopanel.daemon.http.fileRoutes
import dev.catopanel.daemon.http.healthRoutes
import dev.catopanel.daemon.http.installProblems
import dev.catopanel.daemon.http.installSecurityHeaders
import dev.catopanel.daemon.http.modRoutes
import dev.catopanel.daemon.http.serverRoutes
import dev.catopanel.daemon.http.settingsRoutes
import dev.catopanel.daemon.http.sftpRoutes
import dev.catopanel.daemon.http.webApp
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.security.RateLimiter
import dev.catopanel.daemon.servers.FileService
import dev.catopanel.daemon.servers.HostSystem
import dev.catopanel.daemon.servers.Lifecycle
import dev.catopanel.daemon.servers.ModService
import dev.catopanel.daemon.servers.Monitor
import dev.catopanel.daemon.servers.Pace
import dev.catopanel.daemon.servers.PlayerListService
import dev.catopanel.daemon.servers.SettingsService
import dev.catopanel.daemon.servers.SftpService
import dev.catopanel.daemon.service.AccessService
import dev.catopanel.daemon.service.ActivityService
import dev.catopanel.daemon.service.AuthService
import dev.catopanel.daemon.service.InviteService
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
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

val PanelJson = Json { encodeDefaults = true; explicitNulls = false }

/** Everything the routes use. Tests replace the clock and the slow password hashing. */
class Services(
    database: PanelDatabase,
    key: PanelKey,
    host: HostSystem,
    hasher: PasswordHasher = PasswordHasher(),
    clock: Clock = Clock(),
    pace: Pace = Pace(),
    sftpConfig: SftpConfig = SftpConfig(),
    retention: RetentionConfig = RetentionConfig(),
) : AutoCloseable {
    private val log = LoggerFactory.getLogger(javaClass)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val auth = AuthService(database, key, hasher, clock)
    val access = AccessService(database, clock)
    val invites = InviteService(database, auth, hasher, clock)
    val activity = ActivityService(database, clock, retention.auditDays)
    val requests = RateLimiter(300, 60_000, clock)
    val monitor = Monitor(database, key, host, clock, pace)
    val lifecycle = Lifecycle(database, key, clock, host, monitor, scope)
    val settings = SettingsService(database, key, clock, host, monitor)
    val files = FileService(database, clock, host, monitor)
    val lists = PlayerListService(database, files)
    val mods = ModService(database, clock, host, monitor, scope)
    val streams = Streams()
    val sftp = SftpService(database, clock, files, sftpConfig)

    /** Starts watching the servers. The web side can answer before this has finished. */
    fun start() {
        monitor.start(scope)
        scope.launch { lifecycle.resume() }
        scope.launch { sftp.start() }
        scope.launch {
            while (true) {
                delay(60_000)
                mods.dropExpired()
                sftp.dropExpired()
            }
        }
        scope.launch {
            while (true) {
                try { val _ = activity.dropOld() } catch (e: CancellationException) { throw e } catch (e: Exception) { log.warn("Old activity was not deleted", e) }
                delay(24 * 3_600_000L)
            }
        }
    }

    /** Waits until no work touches the database any more. */
    override fun close() {
        sftp.close()
        runBlocking { checkNotNull(scope.coroutineContext[Job]).cancelAndJoin() }
    }
}

fun Application.panel(config: PanelConfig, database: PanelDatabase, services: Services) {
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
        route("/api/v1") {
            val api = Api(config.server, services)
            authRoutes(api, services.auth)
            accessRoutes(api, services)
            serverRoutes(api, services)
            settingsRoutes(api, services.settings)
            fileRoutes(api, services.files, services.lists)
            sftpRoutes(api, services.sftp)
            modRoutes(api, services.mods)
            activityRoutes(api, services.activity)
        }
        webApp(Path.of(config.web.root))
    }
}

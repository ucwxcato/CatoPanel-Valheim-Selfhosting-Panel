package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.core.launch.Runner
import dev.catopanel.core.launch.Secret
import dev.catopanel.core.launch.ServerSettings
import dev.catopanel.core.mods.ModSite
import dev.catopanel.daemon.db.AuditEvents
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.ServerPorts
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.http.SESSION_COOKIE
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.servers.HostSystem
import dev.catopanel.daemon.servers.OperationView
import dev.catopanel.daemon.servers.Pace
import dev.catopanel.daemon.servers.ServerDetail
import dev.catopanel.daemon.servers.saveSettings
import dev.catopanel.daemon.service.AccessService
import dev.catopanel.daemon.service.InviteService
import dev.catopanel.host.HostPaths
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.stats.Resources
import dev.catopanel.testkit.FakePackages
import dev.catopanel.testkit.FakeSupervisor
import dev.catopanel.testkit.PlainFiles
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.setCookie
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.fail

const val ORIGIN = "http://localhost"
const val PASSWORD = "seven quiet ravens"

/** A whole panel on a new SQLite database, with a clock the test moves and cheap password hashing. */
class TestPanel(dir: Path, private val realTime: Boolean = false, private val pace: Pace = if (realTime) Pace() else QUICK, private val sftp: SftpConfig = SftpConfig(enabled = false), private val files: (ServerFiles) -> ServerFiles = { it }) : AutoCloseable {
    var now = if (realTime) System.currentTimeMillis() else 1_800_000_000_000L
    val slept = mutableListOf<Long>()
    val db = PanelDatabase.open(DatabaseConfig("jdbc:sqlite:${dir.resolve("api.db")}"))
    private val clock = if (realTime) Clock() else Clock({ now }, { slept += it })
    private val hasher = PasswordHasher(memoryKb = 64, iterations = 1)
    private val key = PanelKey(ByteArray(32) { 7 })
    val paths = HostPaths(dir.resolve("srv"), dir.resolve("log")).also { for (folder in listOf("servers", "launch", "staging")) it.root.resolve(folder).createDirectories() }
    val systemd = FakeSupervisor(paths) { if (realTime) System.currentTimeMillis() else now }
    val packages = FakePackages()
    val hexium = FakePackages(ModSite.HEXIUM)
    @Volatile var busyPort = 0
    @Volatile var freeDisk: Long? = null
    @Volatile var reservedPorts = emptySet<Int>()
    @Volatile var bootId = "boot-1"

    private fun host() = HostSystem(
        paths, systemd, object : Resources by systemd { override fun host() = systemd.host().let { it.copy(diskFree = freeDisk ?: it.diskFree) } },
        packages, { files(PlainFiles(paths.servers, it)) }, { it == busyPort }, { bootId }, reservedPorts = { reservedPorts }, hexium = hexium,
    )
    private fun newServices() = Services(db, key, host(), hasher, clock, pace, sftp)
    var services = newServices()
        private set
    lateinit var routes: RoutingRoot
    lateinit var http: HttpClient

    fun test(block: suspend TestPanel.() -> Unit) = testApplication {
        application {
            panel(PanelConfig(ServerConfig(publicOrigin = ORIGIN), DatabaseConfig("unused"), WebConfig("missing"), SecurityConfig("unused")), db, services)
            routes = routing {}
        }
        startApplication()
        http = client
        services.start()
        block()
    }

    /** What a crash or an update of the panel does: everything in memory is gone, the servers are not. Call [test] again after it. */
    fun stopPanel() {
        services.close()
        services = newServices()
    }

    suspend fun server(id: String, name: String = "Server $id") = db.query {
        Servers.insert {
            it[Servers.id] = id
            it[displayName] = name
            it[desiredState] = "STOPPED"
            it[installState] = "INSTALLED"
            it[draftRevision] = 1
            it[appliedRevision] = 1
            it[createdAt] = now
        }
        val port = 2456 + 2 * ServerPorts.selectAll().count().toInt()
        for (number in listOf(port, port + 1)) ServerPorts.insert { it[ServerPorts.port] = number; it[serverId] = id }
        saveSettings(id, 1, ServerSettings(name, "Midgard", Secret("longships"), port, runner = Runner.VANILLA), key, null, now)
    }

    suspend fun user(name: String, global: Set<Scope> = emptySet(), servers: Map<String, Set<Scope>> = emptyMap()): String {
        val hash = hasher.hash(PASSWORD)
        return db.query {
            val id = InviteService.createUser(name, hash, now)
            AccessService.addGrants(null, id, null, global, now)
            for ((server, scopes) in servers) AccessService.addGrants(null, id, server, scopes, now)
            id
        }
    }

    suspend fun audit(): List<String> = db.query { AuditEvents.selectAll().map { "${it[AuditEvents.action]} ${it[AuditEvents.outcome]} ${it[AuditEvents.actorName]} ${it[AuditEvents.target].orEmpty()}".trim() } }
    suspend fun auditText(): String = db.query { AuditEvents.selectAll().joinToString("\n") }

    suspend fun signedIn(name: String): Browser = Browser(this).also {
        // The real limit is per address, and here everyone has the same one.
        now += 61_000
        check(it.login(name).status.value == 200) { "Could not sign in as $name" }
    }

    /** The server's live view, once [until] holds. */
    suspend fun live(id: String, until: (ServerDetail) -> Boolean): ServerDetail = withContext(Dispatchers.Default) {
        val detail = services.monitor.get(id).detail
        withTimeoutOrNull(10_000) { detail.filterNotNull().first(until) } ?: fail("Still ${detail.value}\n${systemd.calls}\n${consoleText(id)}")
    }

    /** What the last operation ended with. */
    suspend fun finished(id: String): OperationView = live(id) { it.operation?.finishedAt != null }.operation!!
    suspend fun consoleText(id: String) = services.monitor.get(id).console.after(null).lines.joinToString("\n") { "${it.source}: ${it.text}" }

    override fun close() {
        services.close()
        systemd.close()
        db.close()
    }

    private companion object { val QUICK = Pace(units = 20, logs = 10, stats = 20, settle = 10, afterStart = 50, betweenStarts = 200) }
}

/** Behaves like the web app: keeps the cookie and sends Origin and the CSRF token. */
class Browser(private val panel: TestPanel) {
    var cookie: String? = null
    var csrf: String? = null

    suspend fun send(method: String, path: String, body: Any? = null, headers: Map<String, String?> = emptyMap()): HttpResponse {
        // Time passes between requests, as it does in reality. Otherwise "the latest" would mean nothing.
        panel.now++
        val all = mapOf("Origin" to ORIGIN, "X-CSRF-Token" to csrf, "Cookie" to cookie?.let { "$SESSION_COOKIE=$it" }) + headers
        val response = panel.http.request("/api/v1$path") {
            this.method = HttpMethod.parse(method)
            for ((name, value) in all) if (value != null) header(name, value)
            if (body != null) {
                header("Content-Type", if (body is ByteArray) "application/octet-stream" else "application/json")
                setBody(body)
            }
        }
        response.setCookie().firstOrNull { it.name == SESSION_COOKIE }?.let { cookie = it.value.ifEmpty { null } }
        return response
    }

    /** Only the answer's status, for streams that never end. */
    suspend fun peek(path: String): String = panel.http.prepareGet("/api/v1$path") { cookie?.let { header("Cookie", "$SESSION_COOKIE=$it") } }
        .execute { if (it.status.value >= 400) it.code() else "${it.status.value}" }

    suspend fun login(name: String, password: String = PASSWORD): HttpResponse =
        send("POST", "/auth/login", """{"username":"$name","password":"$password"}""").also { remember(it.json().at("me") ?: return@also) }

    fun remember(me: JsonElement) { csrf = me.text("csrfToken") }
}

suspend fun HttpResponse.json(): JsonElement = Json.parseToJsonElement(bodyAsText())
suspend fun HttpResponse.code(): String = "${status.value} " + (if (status.value >= 400) json().text("code") else "")
fun JsonElement.at(name: String): JsonElement? = jsonObject[name]
fun JsonElement.text(name: String): String = jsonObject.getValue(name).jsonPrimitive.content

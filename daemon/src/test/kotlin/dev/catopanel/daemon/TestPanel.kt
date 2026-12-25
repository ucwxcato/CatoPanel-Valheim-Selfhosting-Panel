package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.db.AuditEvents
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Servers
import dev.catopanel.daemon.http.SESSION_COOKIE
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.service.AccessService
import dev.catopanel.daemon.service.InviteService
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.setCookie
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.nio.file.Path

const val ORIGIN = "http://localhost"
const val PASSWORD = "seven quiet ravens"

/** A whole panel on a new SQLite database, with a clock the test moves and cheap password hashing. */
class TestPanel(dir: Path, realTime: Boolean = false) : AutoCloseable {
    var now = if (realTime) System.currentTimeMillis() else 1_800_000_000_000L
    val slept = mutableListOf<Long>()
    val db = PanelDatabase.open(DatabaseConfig("jdbc:sqlite:${dir.resolve("api.db")}"))
    private val clock = if (realTime) Clock() else Clock({ now }, { slept += it })
    private val hasher = PasswordHasher(memoryKb = 64, iterations = 1)
    val services = Services(db, PanelKey(ByteArray(32) { 7 }), hasher, clock)
    lateinit var routes: RoutingRoot
    lateinit var http: HttpClient

    fun test(block: suspend TestPanel.() -> Unit) = testApplication {
        application {
            panel(PanelConfig(ServerConfig(publicOrigin = ORIGIN), DatabaseConfig("unused"), WebConfig("missing"), SecurityConfig("unused")), db, services)
            routes = routing {}
        }
        startApplication()
        http = client
        block()
    }

    suspend fun server(id: String, name: String = "Server $id") = db.query {
        Servers.insert {
            it[Servers.id] = id
            it[displayName] = name
            it[desiredState] = "STOPPED"
            it[installState] = "INSTALLED"
            it[draftRevision] = 1
            it[createdAt] = now
        }
        Unit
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

    override fun close() = db.close()
}

/** Behaves like the web app: keeps the cookie and sends Origin and the CSRF token. */
class Browser(private val panel: TestPanel) {
    var cookie: String? = null
    var csrf: String? = null

    suspend fun send(method: String, path: String, body: String? = null, headers: Map<String, String?> = emptyMap()): HttpResponse {
        val all = mapOf("Origin" to ORIGIN, "X-CSRF-Token" to csrf, "Cookie" to cookie?.let { "$SESSION_COOKIE=$it" }) + headers
        val response = panel.http.request("/api/v1$path") {
            this.method = HttpMethod.parse(method)
            for ((name, value) in all) if (value != null) header(name, value)
            if (body != null) {
                header("Content-Type", "application/json")
                setBody(body)
            }
        }
        response.setCookie().firstOrNull { it.name == SESSION_COOKIE }?.let { cookie = it.value.ifEmpty { null } }
        return response
    }

    suspend fun login(name: String, password: String = PASSWORD): HttpResponse =
        send("POST", "/auth/login", """{"username":"$name","password":"$password"}""").also { remember(it.json().at("me") ?: return@also) }

    fun remember(me: JsonElement) { csrf = me.text("csrfToken") }
}

suspend fun HttpResponse.json(): JsonElement = Json.parseToJsonElement(bodyAsText())
suspend fun HttpResponse.code(): String = "${status.value} " + (if (status.value >= 400) json().text("code") else "")
fun JsonElement.at(name: String): JsonElement? = jsonObject[name]
fun JsonElement.text(name: String): String = jsonObject.getValue(name).jsonPrimitive.content

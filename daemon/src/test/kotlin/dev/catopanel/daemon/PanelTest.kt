package dev.catopanel.daemon

import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.servers.HostSystem
import dev.catopanel.host.HostPaths
import dev.catopanel.testkit.FakePackages
import dev.catopanel.testkit.FakeSupervisor
import dev.catopanel.testkit.PlainFiles
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PanelTest {
    @TempDir
    lateinit var dir: Path
    private lateinit var database: PanelDatabase

    @BeforeEach
    fun open() {
        database = PanelDatabase.open(DatabaseConfig("jdbc:sqlite:${dir.resolve("t.db")}"))
        dir.resolve("dist/assets").createDirectories()
        dir.resolve("dist/index.html").writeText("<!doctype html><title>app</title>")
        dir.resolve("dist/assets/app-abc.js").writeText("1")
        dir.resolve("secret.txt").writeText("outside")
    }

    @AfterEach
    fun close() = database.close()

    private fun panelTest(block: suspend (HttpClient) -> Unit) = testApplication {
        application {
            panel(PanelConfig(ServerConfig(publicOrigin = "http://localhost"), DatabaseConfig("unused"), WebConfig(dir.resolve("dist").toString()), SecurityConfig("unused")), database, Services(database, PanelKey(ByteArray(32)), noHost(dir)))
            routing {
                get("/api/test/crash") { error("password=hunter2") }
                get("/api/test/fields") {
                    throw ProblemException(HttpStatusCode.BadRequest, "INVALID_INPUT", "Check the fields.", mapOf("port" to "Already used."))
                }
            }
        }
        block(client)
    }

    private suspend fun assertProblem(response: HttpResponse, status: Int, code: String): String {
        val body = response.bodyAsText()
        assertEquals(status, response.status.value, body)
        assertEquals("application/problem+json", response.headers["Content-Type"]?.substringBefore(';'))
        assertEquals(emptyList<String>(), OpenApi.errors("Problem", body))
        assertTrue("\"code\":\"$code\"" in body, body)
        assertTrue("\"requestId\":\"${response.headers["X-Request-Id"]}\"" in body, body)
        return body
    }

    @Test
    fun `health checks answer locally but not through the proxy`() = panelTest { client ->
        assertEquals("ok", client.get("/healthz").bodyAsText())
        assertEquals("ready", client.get("/readyz").bodyAsText())
        assertProblem(client.get("/healthz") { header("X-Forwarded-For", "203.0.113.9") }, 404, "NOT_FOUND")
    }

    @Test
    fun `readiness fails when the database is gone`() = panelTest { client ->
        database.close()
        assertEquals(503, client.get("/readyz").status.value)
        assertEquals(200, client.get("/healthz").status.value)
    }

    @Test
    fun `a crash gives a problem without its details`() = panelTest { client ->
        val body = assertProblem(client.get("/api/test/crash"), 500, "INTERNAL")
        assertFalse("hunter2" in body)
    }

    @Test
    fun `field errors reach the client`() = panelTest { client ->
        val body = assertProblem(client.get("/api/test/fields"), 400, "INVALID_INPUT")
        assertTrue("\"port\":\"Already used.\"" in body)
    }

    @Test
    fun `request IDs are ours and differ`() = panelTest { client ->
        val first = client.get("/healthz") { header("X-Request-Id", "chosen-by-visitor") }.headers["X-Request-Id"]
        assertNotEquals("chosen-by-visitor", first)
        assertNotEquals(first, client.get("/healthz").headers["X-Request-Id"])
    }

    @Test
    fun `page links load the app but missing files and API paths do not`() = panelTest { client ->
        for (path in listOf("/", "/servers/abc123def456/files")) {
            val response = client.get(path)
            assertTrue("<title>app" in response.bodyAsText(), path)
            assertEquals("no-cache", response.headers["Cache-Control"])
        }
        for (path in listOf("/api/v1/nothing", "/api", "/assets/gone.js", "/favicon.ico")) assertProblem(client.get(path), 404, "NOT_FOUND")
        assertEquals(405, client.post("/healthz").status.value)
    }

    @Test
    fun `assets are cached and cannot reach outside the folder`() = panelTest { client ->
        val asset = client.get("/assets/app-abc.js")
        assertEquals("1", asset.bodyAsText())
        assertTrue("max-age=31536000" in asset.headers["Cache-Control"].orEmpty())
        for (path in listOf("/assets/../../secret.txt", "/assets/%2e%2e/%2e%2e/secret.txt", "/assets/..%2f..%2fsecret.txt", "/assets/..%5c..%5csecret.txt")) {
            assertFalse("outside" in client.get(path).bodyAsText(), path)
        }
    }

    @Test
    fun `every answer carries the security headers`() = panelTest { client ->
        for (path in listOf("/", "/api/test/crash", "/assets/app-abc.js")) {
            val headers = client.get(path).headers
            assertTrue("frame-ancestors 'none'" in headers["Content-Security-Policy"].orEmpty(), path)
            assertEquals("nosniff", headers["X-Content-Type-Options"], path)
        }
    }
}

/** For tests that have nothing to do with servers. */
private fun noHost(dir: Path): HostSystem {
    val fake = FakeSupervisor(HostPaths(dir, dir))
    return HostSystem(HostPaths(dir, dir), fake, fake, FakePackages(), { PlainFiles(dir, it) })
}

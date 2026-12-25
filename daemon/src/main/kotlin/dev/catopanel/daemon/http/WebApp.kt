package dev.catopanel.daemon.http

import io.ktor.http.CacheControl
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.http.content.staticFiles
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.nio.file.Path

private const val YEAR_SECONDS = 31_536_000
private val reserved = setOf("api", "assets", "healthz", "readyz")

/** Serves the built frontend. Unknown page paths get index.html so links into the app work after a reload. */
fun Route.webApp(root: Path) {
    // Vite puts a content hash in every asset name.
    staticFiles("/assets", root.resolve("assets").toFile(), index = null) {
        cacheControl { listOf(CacheControl.MaxAge(YEAR_SECONDS, visibility = CacheControl.Visibility.Public)) }
    }
    get("/{path...}") {
        val segments = call.request.path().trim('/').split('/')
        val index = root.resolve("index.html").toFile()
        // A missing file must be a 404, not a page of HTML that a script tag then tries to run.
        if (segments.first() in reserved || '.' in segments.last() || !index.isFile) {
            throw ProblemException(HttpStatusCode.NotFound, "NOT_FOUND", "There is nothing here.")
        }
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respondFile(index)
    }
}

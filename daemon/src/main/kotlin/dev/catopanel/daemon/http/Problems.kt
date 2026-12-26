package dev.catopanel.daemon.http

import dev.catopanel.daemon.PanelJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.util.cio.ChannelWriteException
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.UnsupportedMediaTypeException
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory

/** RFC 9457 body. The frontend decides on [code], never on the wording. */
@Serializable
data class Problem(
    val type: String = "about:blank",
    val title: String,
    val status: Int,
    val code: String,
    val requestId: String,
    val fieldErrors: Map<String, String>? = null,
)

/** Thrown by services for expected failures. [title] is shown to users, so keep internals out of it. */
class ProblemException(
    val status: HttpStatusCode,
    val code: String,
    val title: String,
    val fieldErrors: Map<String, String>? = null,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(code)

private val log = LoggerFactory.getLogger("dev.catopanel.daemon.http")

suspend fun ApplicationCall.respondProblem(status: HttpStatusCode, code: String, title: String, fieldErrors: Map<String, String>? = null) {
    val body = Problem(title = title, status = status.value, code = code, requestId = callId.orEmpty(), fieldErrors = fieldErrors)
    respondText(PanelJson.encodeToString(Problem.serializer(), body), ContentType.Application.ProblemJson, status)
}

fun Application.installProblems() {
    install(StatusPages) {
        exception<ProblemException> { call, e ->
            e.retryAfterSeconds?.let { call.response.header(HttpHeaders.RetryAfter, it) }
            call.respondProblem(e.status, e.code, e.title, e.fieldErrors)
        }
        exception<BadRequestException> { call, _ ->
            call.respondProblem(HttpStatusCode.BadRequest, "BAD_REQUEST", "The request could not be read.")
        }
        exception<UnsupportedMediaTypeException> { call, _ ->
            call.respondProblem(HttpStatusCode.UnsupportedMediaType, "UNSUPPORTED_MEDIA_TYPE", "This content type is not supported.")
        }
        exception<Throwable> { call, e ->
            if (e is CancellationException) throw e
            // The browser went away in the middle of an answer. Live pages do that every time they are closed.
            if (e is ChannelWriteException) return@exception
            log.error("Unhandled error", e)
            call.respondProblem(HttpStatusCode.InternalServerError, "INTERNAL", "Something went wrong in the panel. The request ID is in its log.")
        }
        status(HttpStatusCode.NotFound) { call, status -> call.respondProblem(status, "NOT_FOUND", "There is nothing here.") }
        status(HttpStatusCode.MethodNotAllowed) { call, status -> call.respondProblem(status, "METHOD_NOT_ALLOWED", "This action is not supported here.") }
    }
}

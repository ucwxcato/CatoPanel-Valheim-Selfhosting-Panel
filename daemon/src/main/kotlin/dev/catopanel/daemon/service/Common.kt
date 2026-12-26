package dev.catopanel.daemon.service

import dev.catopanel.daemon.http.ProblemException
import io.ktor.http.HttpStatusCode
import java.text.Normalizer
import java.util.Locale

/** Who sent the request, signed in or not. */
data class Client(val ip: String, val userAgent: String?, val requestId: String)

/** A signed-in user for one request. It holds no permissions: those are read again each time. */
data class Actor(
    val userId: String,
    val username: String,
    val sessionHash: String,
    val csrfToken: String,
    val reauthAt: Long,
    val client: Client,
    /** Shown in the activity log when it was not the panel's own pages. */
    val via: String? = null,
)

/** Two names that look the same must not be two accounts. */
fun normalizeUsername(name: String): String = Normalizer.normalize(name.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

private val USERNAME = Regex("""[\p{L}\p{N}][\p{L}\p{N}._-]{2,31}""")

fun usernameProblem(name: String): String? =
    if (USERNAME.matches(Normalizer.normalize(name, Normalizer.Form.NFKC))) null
    else "Use 3 to 32 letters, digits, dots, dashes or underscores, starting with a letter or digit."

fun notFound() = ProblemException(HttpStatusCode.NotFound, "NOT_FOUND", "There is nothing here.")
fun forbidden(code: String = "FORBIDDEN", title: String = "You do not have permission to do this.") =
    ProblemException(HttpStatusCode.Forbidden, code, title)
fun conflict(code: String, title: String) = ProblemException(HttpStatusCode.Conflict, code, title)
fun invalid(field: String, message: String) =
    ProblemException(HttpStatusCode.BadRequest, "INVALID_INPUT", "Check the marked field.", mapOf(field to message))
fun tooMany(seconds: Long) =
    ProblemException(HttpStatusCode.TooManyRequests, "RATE_LIMITED", "Too many tries. Wait a moment and try again.", retryAfterSeconds = seconds)

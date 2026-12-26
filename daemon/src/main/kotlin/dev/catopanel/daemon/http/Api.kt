package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.ServerConfig
import dev.catopanel.daemon.Services
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.AuthService
import dev.catopanel.daemon.service.Client
import dev.catopanel.daemon.service.forbidden
import dev.catopanel.daemon.service.tooMany
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.origin
import io.ktor.server.request.contentType
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.method
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
import java.net.InetAddress

const val SESSION_COOKIE = "__Host-cato"

/** Who may call a route. [label] is the route's `x-scope` in the contract. */
sealed class Need(val label: String) {
    data object Public : Need("public")
    data object Challenge : Need("challenge")
    data object Session : Need("session")

    /** Any signed-in user, but the answer holds only what [scope] lets them see. */
    class Filtered(val scope: Scope) : Need(scope.id)
    class Scopes(vararg val scopes: Scope) : Need(scopes.joinToString("+") { it.id })
}

class RouteRule(val need: Need, val recentSignIn: Boolean)

/** Set on every API route. A test walks the routes and fails if one lacks it or differs from the contract. */
val RouteRuleKey = AttributeKey<RouteRule>("RouteRule")

class ApiCall(val call: ApplicationCall, val client: Client, private val signedIn: Actor?) {
    val actor: Actor get() = checkNotNull(signedIn) { "This route has no signed-in user" }
    fun path(name: String): String = checkNotNull(call.parameters[name])
    fun query(name: String): String = call.request.queryParameters[name] ?: throw badRequest()

    fun optional(name: String): String? = call.request.queryParameters[name]

    suspend inline fun <reified T : Any> respond(value: T) = call.respond(value)
    suspend fun done() = call.respond(HttpStatusCode.NoContent)

    /** Strict: unknown or missing fields are an error. Small limit, since uploads have their own route. */
    suspend inline fun <reified T> body(maxBytes: Int = MAX_BODY): T = PanelJson.runCatching { decodeFromString(serializer<T>(), text(maxBytes)) }.getOrElse {
        // Its message can quote the body, which may hold a password.
        if (it is SerializationException || it is IllegalArgumentException) throw badRequest() else throw it
    }

    suspend fun text(maxBytes: Int): String {
        if (!call.request.contentType().match(ContentType.Application.Json)) {
            throw ProblemException(HttpStatusCode.UnsupportedMediaType, "UNSUPPORTED_MEDIA_TYPE", "This content type is not supported.")
        }
        val bytes = call.receiveChannel().readBuffer(maxBytes + 1L).readByteArray()
        if (bytes.size > maxBytes) throw ProblemException(HttpStatusCode.PayloadTooLarge, "TOO_LARGE", "The request is too large.")
        return bytes.decodeToString()
    }

    fun badRequest() = ProblemException(HttpStatusCode.BadRequest, "BAD_REQUEST", "The request could not be read.")

    /** The version the change is based on. */
    fun version(): String = call.request.header(HttpHeaders.IfMatch)?.trim('"')
        ?: throw ProblemException(HttpStatusCode.PreconditionRequired, "VERSION_REQUIRED", "Reload the page and try again.")

    fun setSession(token: String) = cookie(token, (AuthService.ABSOLUTE_MS / 1000).toInt())
    fun clearSession() = cookie("", 0)

    private fun cookie(value: String, maxAge: Int) = call.response.cookies.append(
        Cookie(SESSION_COOKIE, value, maxAge = maxAge, path = "/", secure = true, httpOnly = true, extensions = mapOf("SameSite" to "Strict")),
    )

    companion object { const val MAX_BODY = 64 * 1024 }
}

class Api(private val config: ServerConfig, private val services: Services) {
    private val trusted = config.trustedProxies.map(InetAddress::getByName).toSet()

    /** The only way to add an API route, so none can exist without its rule. */
    fun Route.operation(method: HttpMethod, path: String, need: Need, recentSignIn: Boolean = false, handler: suspend ApiCall.() -> Unit) {
        route(path) {
            method(method) {
                attributes.put(RouteRuleKey, RouteRule(need, recentSignIn))
                handle { handler(check(call, need, recentSignIn, "${method.value} $path")) }
            }
        }
    }

    private suspend fun check(call: ApplicationCall, need: Need, recentSignIn: Boolean, action: String): ApiCall {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        val client = Client(clientIp(call), call.request.header(HttpHeaders.UserAgent), call.callId.orEmpty())
        val changes = call.request.local.method != HttpMethod.Get
        // Browsers always send Origin with these, and a page on another site cannot fake it.
        if (changes && call.request.header(HttpHeaders.Origin) != config.publicOrigin) {
            throw forbidden("BAD_ORIGIN", "This request did not come from the panel's own address.")
        }
        if (need == Need.Public || need == Need.Challenge) return ApiCall(call, client, null)

        val actor = call.request.cookies[SESSION_COOKIE]?.let { services.auth.authenticate(it, client) }
            ?: throw ProblemException(HttpStatusCode.Unauthorized, "SIGNED_OUT", "Sign in to continue.")
        services.requests.hit(actor.userId)?.let { throw tooMany(it) }
        if (changes && !services.auth.csrfMatches(actor, call.request.header("X-CSRF-Token"))) {
            throw forbidden("BAD_CSRF", "Reload the page and try again.")
        }
        if (need is Need.Scopes) services.access.require(actor, need.scopes.toList(), call.parameters["serverId"], action.take(64))
        if (recentSignIn && !services.auth.isRecent(actor)) {
            throw forbidden("RECENT_SIGN_IN_REQUIRED", "Enter your password again to do this.")
        }
        return ApiCall(call, client, actor)
    }

    /** Believes X-Forwarded-For only from our own proxy, and then only the part that proxy added itself. */
    private fun clientIp(call: ApplicationCall): String {
        val peer = address(call.request.origin.remoteAddress) ?: return "unknown"
        if (peer !in trusted) return peer.hostAddress
        val hops = call.request.headers.getAll(HttpHeaders.XForwardedFor).orEmpty().flatMap { it.split(',') }.map { it.trim() }
        for (hop in hops.asReversed()) {
            val ip = address(hop) ?: break
            if (ip !in trusted) return ip.hostAddress
        }
        return peer.hostAddress
    }

    // Only literal addresses, because a name would start a DNS lookup chosen by the visitor.
    private fun address(text: String): InetAddress? =
        if (text == "localhost") InetAddress.getLoopbackAddress()
        else if (text.isNotEmpty() && text.all { it.isDigit() || it in "abcdefABCDEF:." } && (':' in text || IPV4.matches(text))) runCatching { InetAddress.getByName(text) }.getOrNull()
        else null

    private companion object { val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""") }
}

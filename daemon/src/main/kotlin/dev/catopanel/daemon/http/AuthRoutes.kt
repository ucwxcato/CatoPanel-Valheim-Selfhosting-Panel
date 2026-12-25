package dev.catopanel.daemon.http

import dev.catopanel.daemon.security.Totp
import dev.catopanel.daemon.service.AuthService
import dev.catopanel.daemon.service.LoginOutcome
import dev.catopanel.daemon.service.Me
import dev.catopanel.daemon.service.NewSession
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable

// Not data classes: a generated toString() would print the password.
@Serializable private class LoginBody(val username: String, val password: String)
@Serializable private class VerifyBody(val challenge: String, val code: String)
@Serializable private class CodeBody(val code: String)
@Serializable private class ReauthBody(val password: String, val code: String? = null)
@Serializable private class PasswordBody(val currentPassword: String, val newPassword: String)
@Serializable private class LoginResult(val status: String, val me: Me? = null, val challenge: String? = null)
@Serializable private class Enrollment(val secret: String, val otpauthUri: String)
@Serializable private class RecoveryCodeList(val recoveryCodes: List<String>)

fun Route.authRoutes(api: Api, auth: AuthService) = with(api) {
    operation(HttpMethod.Post, "/auth/login", Need.Public) {
        val body = body<LoginBody>()
        if (body.username.length > 64 || body.password.length > 1024) throw badRequest()
        when (val result = auth.login(client, body.username, body.password)) {
            is LoginOutcome.CodeRequired -> respond(LoginResult("CODE_REQUIRED", challenge = result.challenge))
            is LoginOutcome.SignedIn -> {
                setSession(result.session.token)
                respond(LoginResult("SIGNED_IN", me = result.session.me))
            }
        }
    }
    operation(HttpMethod.Post, "/auth/2fa/verify", Need.Challenge) {
        val body = body<VerifyBody>()
        signIn(auth.verifyChallenge(client, body.challenge, body.code))
    }
    operation(HttpMethod.Post, "/auth/logout", Need.Session) {
        auth.logout(actor)
        clearSession()
        done()
    }
    operation(HttpMethod.Get, "/auth/me", Need.Session) { respond(auth.me(actor)) }
    operation(HttpMethod.Post, "/auth/reauth", Need.Session) {
        val body = body<ReauthBody>()
        auth.reauthenticate(actor, body.password, body.code)
        done()
    }
    operation(HttpMethod.Post, "/auth/password", Need.Session) {
        val body = body<PasswordBody>()
        auth.changePassword(actor, body.currentPassword, body.newPassword)
        done()
    }
    operation(HttpMethod.Get, "/auth/sessions", Need.Session) { respond(auth.sessions(actor)) }
    operation(HttpMethod.Delete, "/auth/sessions/{sessionId}", Need.Session) {
        auth.endSession(actor, path("sessionId"))
        done()
    }
    operation(HttpMethod.Post, "/auth/2fa/enroll", Need.Session, recentSignIn = true) {
        val secret = auth.enrollTwoFactor(actor)
        respond(Enrollment(Totp.base32(secret), Totp.uri(secret, actor.username)))
    }
    operation(HttpMethod.Post, "/auth/2fa/confirm", Need.Session, recentSignIn = true) {
        respond(RecoveryCodeList(auth.confirmTwoFactor(actor, body<CodeBody>().code)))
    }
    operation(HttpMethod.Post, "/auth/2fa/disable", Need.Session, recentSignIn = true) {
        auth.disableTwoFactor(actor)
        done()
    }
}

internal suspend fun ApiCall.signIn(session: NewSession) {
    setSession(session.token)
    respond(session.me)
}

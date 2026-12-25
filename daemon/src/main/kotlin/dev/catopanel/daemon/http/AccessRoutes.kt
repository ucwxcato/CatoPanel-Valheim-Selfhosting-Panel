package dev.catopanel.daemon.http

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.Services
import dev.catopanel.daemon.service.AccessService.Companion.parseScopes
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable

@Serializable private class PresetView(val name: String, val scopes: List<String>)
@Serializable private class ScopeList(val scopes: List<String>)
@Serializable private class UserChange(val disabled: Boolean)
@Serializable private class InviteBody(val label: String, val scopes: List<String>)
@Serializable private class TokenBody(val token: String)
@Serializable private class AcceptBody(val token: String, val username: String, val password: String)
@Serializable private class Joined(val serverId: String)

fun Route.accessRoutes(api: Api, services: Services) = with(api) {
    val access = services.access
    val invites = services.invites

    operation(HttpMethod.Get, "/access/presets", Need.Session) {
        respond(RolePreset.entries.map { preset -> PresetView(preset.label, preset.scopes.map { it.id }) })
    }

    operation(HttpMethod.Get, "/users", Need.Scopes(Scope.USERS_VIEW)) { respond(access.users()) }
    operation(HttpMethod.Patch, "/users/{userId}", Need.Scopes(Scope.USERS_MANAGE), recentSignIn = true) {
        access.setDisabled(actor, path("userId"), body<UserChange>().disabled)
        done()
    }
    operation(HttpMethod.Post, "/users/{userId}/end-sessions", Need.Scopes(Scope.USERS_MANAGE), recentSignIn = true) {
        access.endSessions(actor, path("userId"))
        done()
    }
    operation(HttpMethod.Post, "/users/{userId}/reset-2fa", Need.Scopes(Scope.ADMIN), recentSignIn = true) {
        access.resetTwoFactor(actor, path("userId"))
        done()
    }
    operation(HttpMethod.Put, "/users/{userId}/grants", Need.Scopes(Scope.ADMIN), recentSignIn = true) {
        access.setGlobalGrants(actor, path("userId"), version(), parseScopes(body<ScopeList>().scopes))
        done()
    }

    operation(HttpMethod.Get, "/servers", Need.Filtered(Scope.SERVER_VIEW)) { respond(access.servers(actor)) }
    operation(HttpMethod.Get, "/servers/{serverId}", Need.Scopes(Scope.SERVER_VIEW)) { respond(access.server(path("serverId"))) }

    operation(HttpMethod.Get, "/servers/{serverId}/members", Need.Scopes(Scope.SERVER_USERS_VIEW)) {
        respond(access.members(actor, path("serverId")))
    }
    operation(HttpMethod.Put, "/servers/{serverId}/members/{userId}", Need.Scopes(Scope.SERVER_USERS_MANAGE), recentSignIn = true) {
        val scopes = parseScopes(body<ScopeList>().scopes)
        access.setMember(actor, path("serverId"), path("userId"), version(), scopes)
        done()
    }
    operation(HttpMethod.Delete, "/servers/{serverId}/members/{userId}", Need.Scopes(Scope.SERVER_USERS_MANAGE), recentSignIn = true) {
        access.setMember(actor, path("serverId"), path("userId"), version(), emptySet())
        done()
    }
    operation(HttpMethod.Get, "/servers/{serverId}/invites", Need.Scopes(Scope.SERVER_USERS_MANAGE)) { respond(invites.list(path("serverId"))) }
    operation(HttpMethod.Post, "/servers/{serverId}/invites", Need.Scopes(Scope.SERVER_USERS_MANAGE), recentSignIn = true) {
        val body = body<InviteBody>()
        respond(invites.create(actor, path("serverId"), body.label, parseScopes(body.scopes)))
    }
    operation(HttpMethod.Delete, "/servers/{serverId}/invites/{inviteId}", Need.Scopes(Scope.SERVER_USERS_MANAGE)) {
        invites.revoke(actor, path("serverId"), path("inviteId"))
        done()
    }

    operation(HttpMethod.Post, "/invites/inspect", Need.Public) { respond(invites.inspect(client, body<TokenBody>().token)) }
    operation(HttpMethod.Post, "/invites/accept", Need.Public) {
        val body = body<AcceptBody>()
        signIn(invites.accept(client, body.token, body.username, body.password))
    }
    operation(HttpMethod.Post, "/invites/join", Need.Session) { respond(Joined(invites.join(actor, body<TokenBody>().token))) }
}

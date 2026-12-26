package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.servers.SettingsBody
import dev.catopanel.daemon.servers.SettingsService
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable

@Serializable private class PreviewBody(val revision: Int)
@Serializable private class ApplyBody(val revision: Int, val previewHash: String, val confirmName: String? = null)

fun Route.settingsRoutes(api: Api, settings: SettingsService) = with(api) {
    operation(HttpMethod.Get, "/servers/{serverId}/settings", Need.Scopes(Scope.SERVER_SETTINGS_VIEW)) { respond(settings.view(path("serverId"))) }
    operation(HttpMethod.Put, "/servers/{serverId}/settings/draft", Need.Scopes(Scope.SERVER_SETTINGS_EDIT)) {
        respond(settings.saveDraft(actor, path("serverId"), version(), body<SettingsBody>()))
    }
    operation(HttpMethod.Delete, "/servers/{serverId}/settings/draft", Need.Scopes(Scope.SERVER_SETTINGS_EDIT)) {
        respond(settings.discard(actor, path("serverId"), version()))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/settings/preview", Need.Scopes(Scope.SERVER_SETTINGS_EDIT)) {
        respond(settings.preview(path("serverId"), body<PreviewBody>().revision))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/settings/apply", Need.Scopes(Scope.SERVER_SETTINGS_EDIT)) {
        val body = body<ApplyBody>()
        respond(settings.apply(actor, path("serverId"), body.revision, body.previewHash, body.confirmName))
    }
    operation(HttpMethod.Post, "/servers/{serverId}/settings/reveal-password", Need.Scopes(Scope.SERVER_SECRETS_VIEW), recentSignIn = true) { respond(settings.reveal(actor, path("serverId"))) }
}

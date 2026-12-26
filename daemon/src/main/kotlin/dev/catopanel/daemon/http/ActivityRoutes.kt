package dev.catopanel.daemon.http

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.service.ActivityService
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route

fun Route.activityRoutes(api: Api, activity: ActivityService) = with(api) {
    operation(HttpMethod.Get, "/audit", Need.Scopes(Scope.AUDIT_VIEW)) { respond(activity.page(null, optional("group"), optional("before"))) }
    operation(HttpMethod.Get, "/servers/{serverId}/audit", Need.Scopes(Scope.SERVER_AUDIT_VIEW)) {
        respond(activity.page(path("serverId"), optional("group"), optional("before")))
    }
}

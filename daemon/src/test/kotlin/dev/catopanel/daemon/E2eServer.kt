package dev.catopanel.daemon

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.runBlocking
import java.nio.file.Files

/** Each browser project gets its own people, because both run at once and change them. */
fun main() {
    val panel = TestPanel(Files.createTempDirectory("catopanel-e2e"), realTime = true)
    runBlocking {
        for (project in listOf("desktop", "phone")) {
            val hall = if (project == "desktop") "desktophall1" else "phonehall001"
            panel.server(hall, "The $project hall")
            panel.user("owner-$project", setOf(Scope.ADMIN))
            panel.user("manager-$project", servers = mapOf(hall to RolePreset.OPERATOR.scopes + setOf(Scope.SERVER_USERS_VIEW, Scope.SERVER_USERS_MANAGE)))
            panel.user("viewer-$project", servers = mapOf(hall to RolePreset.VIEWER.scopes))
            panel.user("leaver-$project", servers = mapOf(hall to RolePreset.MODERATOR.scopes))
            panel.user("phoneless-$project")
        }
        panel.user("nobody")
    }
    val config = PanelConfig(
        // Vite passes the browser's address on, so each test can come from its own and not share the sign-in limit.
        ServerConfig(publicOrigin = "http://localhost:5173"), DatabaseConfig("unused"), WebConfig("missing"), SecurityConfig("unused"),
    )
    embeddedServer(Netty, host = "127.0.0.1", port = 18420) { panel(config, panel.db, panel.services) }.start(wait = true)
}

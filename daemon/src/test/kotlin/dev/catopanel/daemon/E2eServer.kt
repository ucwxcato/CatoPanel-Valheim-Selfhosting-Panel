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
            // Changed by the settings tests while others use the hall.
            val forge = if (project == "desktop") "desktopforge" else "phoneforge01"
            panel.server(forge, "The $project forge")
            panel.user("owner-$project", setOf(Scope.ADMIN))
            panel.user("manager-$project", servers = mapOf(hall to RolePreset.OPERATOR.scopes + setOf(Scope.SERVER_USERS_VIEW, Scope.SERVER_USERS_MANAGE)))
            panel.user("viewer-$project", servers = mapOf(hall to RolePreset.VIEWER.scopes))
            panel.user("smith-$project", servers = mapOf(forge to RolePreset.MANAGER.scopes))
            panel.user("keeper-$project", servers = mapOf(forge to RolePreset.OPERATOR.scopes + Scope.SERVER_SECRETS_VIEW))
            panel.user("leaver-$project", servers = mapOf(hall to RolePreset.MODERATOR.scopes))
            panel.user("phoneless-$project")
        }
        panel.user("nobody")
    }
    // What a mod or a player with a clever name could write.
    Files.createDirectories(panel.paths.logs("desktophall1"))
    panel.systemd.print("desktophall1", "\u001B[31mGot character ZDOID from <img src=x onerror=alert(1)>\u001B[0m : 1:1")
    // Slow enough to see each state.
    panel.systemd.readyAfterMs = 1_000
    panel.systemd.stopTakesMs = 1_500
    panel.systemd.installTakesMs = 2_000
    panel.services.start()
    val config = PanelConfig(
        // Vite passes the browser's address on, so each test can come from its own and not share the sign-in limit.
        ServerConfig(publicOrigin = System.getenv("E2E_ORIGIN") ?: "http://localhost:5173"), DatabaseConfig("unused"), WebConfig(System.getProperty("catopanel.web")), SecurityConfig("unused"),
    )
    embeddedServer(Netty, host = "127.0.0.1", port = 18420) { panel(config, panel.db, panel.services) }.start(wait = true)
}

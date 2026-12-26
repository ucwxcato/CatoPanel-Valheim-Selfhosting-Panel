package dev.catopanel.daemon

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

/** Each browser project gets its own people, because both run at once and change them. */
fun main() {
    val folder = Files.createTempDirectory("catopanel-e2e")
    val panel = TestPanel(folder, realTime = true, sftp = SftpConfig(enabled = true, bind = "127.0.0.1", port = 0, publicHost = "panel.example.com", hostKeyFile = "$folder/host_key"))
    runBlocking {
        for (project in listOf("desktop", "phone")) {
            val hall = if (project == "desktop") "desktophall1" else "phonehall001"
            panel.server(hall, "The $project hall")
            // Changed by the settings tests while others use the hall.
            val forge = if (project == "desktop") "desktopforge" else "phoneforge01"
            panel.server(forge, "The $project forge")
            val store = if (project == "desktop") "desktopstore" else "phonestore01"
            panel.server(store, "The $project store")
            fillStore(panel.paths.servers.resolve(store))
            // Only the mods tests change this one.
            panel.server(if (project == "desktop") "desktopmods1" else "phonemods001", "The $project workshop")
            panel.user("owner-$project", setOf(Scope.ADMIN))
            // One person may make 300 requests a minute, and the owner is near that already.
            panel.user("modder-$project", setOf(Scope.ADMIN))
            panel.user("auditor-$project", setOf(Scope.ADMIN))
            panel.user("watcher-$project", setOf(Scope.AUDIT_VIEW), mapOf(hall to RolePreset.OPERATOR.scopes))
            panel.user("reader-$project", servers = mapOf(
                store to RolePreset.VIEWER.scopes + setOf(Scope.SERVER_LISTS_VIEW, Scope.SERVER_FILES_VIEW, Scope.SERVER_MODS_VIEW),
            ))
            panel.user("manager-$project", servers = mapOf(hall to RolePreset.OPERATOR.scopes + setOf(Scope.SERVER_USERS_VIEW, Scope.SERVER_USERS_MANAGE)))
            panel.user("viewer-$project", servers = mapOf(hall to RolePreset.VIEWER.scopes))
            panel.user("smith-$project", servers = mapOf(forge to RolePreset.MANAGER.scopes))
            panel.user("keeper-$project", servers = mapOf(forge to RolePreset.OPERATOR.scopes + Scope.SERVER_SECRETS_VIEW))
            panel.user("leaver-$project", servers = mapOf(hall to RolePreset.MODERATOR.scopes))
            panel.user("phoneless-$project")
        }
        panel.user("nobody")
    }
    panel.packages.offer("Example-Boat_Library-1.0.0", categories = listOf("Libraries"))
    panel.packages.offer("Example-Better_Boats-1.1.0", "Example-Boat_Library-1.0.0", categories = listOf("Server-side", "Client-side"))
    panel.packages.offer(
        "Example-Better_Boats-1.2.0", "Example-Boat_Library-1.0.0", categories = listOf("Server-side", "Client-side"),
        files = mapOf("plugins/BetterBoats.dll" to "MZ", "config/example.boats.cfg" to "[Boats]\nSpeed = 2\n", "README.md" to "Boats"),
    )
    panel.hexium.offer("North-Wind-Sails-1.0.0", categories = listOf("Client & Server"))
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

/** Files for the players, configs and files tests. */
private fun fillStore(root: Path) {
    fun put(path: String, bytes: ByteArray) = root.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.write(it, bytes) }
    put("game/BepInEx/config/BepInEx.cfg", Files.readAllBytes(Path.of(System.getProperty("catopanel.fixtures"), "configs/BepInEx.cfg")))
    put("game/BepInEx/config/notes.txt", "first line\nsecond line\nthird line\n".toByteArray())
    put("game/BepInEx/config/raids/a-file.json", "{}\n".toByteArray())
    put("game/BepInEx/plugins/Example/Example.dll", byteArrayOf(0x4D, 0x5A, 0, 1, 2))
    put("save/worlds_local/Midgard.fwl", byteArrayOf(1, 0, 2))
    put("save/adminlist.txt", "// List admin players ID  ONE per line\nSteam_76561190000000001\nastrid\n".toByteArray())
    put("save/bannedlist.txt", "// List banned players ID  ONE per line\nV_000000009\n".toByteArray())
}

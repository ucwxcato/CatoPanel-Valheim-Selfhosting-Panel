package dev.catopanel.daemon

import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.servers.HostSystem
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.system.exitProcess

private const val EXIT_CONFIG = 78 // EX_CONFIG, so systemd logs show the cause

fun main(args: Array<String>) {
    val log = LoggerFactory.getLogger("dev.catopanel.daemon")
    if (args.size != 2 || args[0] != "--config") {
        System.err.println("Usage: daemon --config <file>")
        exitProcess(64)
    }
    val (config, key) = try {
        loadConfig(Path.of(args[1])).let { it to PanelKey.load(Path.of(it.security.keyFile)) }
    } catch (e: ConfigException) {
        System.err.println(e.message)
        exitProcess(EXIT_CONFIG)
    }
    if (config.server.allowInsecureBind) log.warn("allowInsecureBind is on. Anyone who can reach {} can reach the panel without HTTPS", config.server.bind)

    val database = try {
        PanelDatabase.open(config.database)
    } catch (e: ConfigException) {
        System.err.println(e.message)
        exitProcess(EXIT_CONFIG)
    }
    log.info("CatoPanel {}", VERSION)
    val services = Services(database, key, HostSystem.linux(config), sftpConfig = config.sftp.withHost(config.server), retention = config.retention)
    // The servers go on without the panel. Only its own work stops, and unfinished operations continue next time.
    Runtime.getRuntime().addShutdownHook(Thread { services.close(); database.close() })
    services.start()
    embeddedServer(Netty, host = config.server.bind, port = config.server.port) {
        panel(config, database, services)
    }.start(wait = true)
}

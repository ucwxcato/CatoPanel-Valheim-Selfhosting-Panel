package dev.catopanel.daemon

import dev.catopanel.daemon.db.PanelDatabase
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
    val config = try {
        loadConfig(Path.of(args[1]))
    } catch (e: ConfigException) {
        System.err.println(e.message)
        exitProcess(EXIT_CONFIG)
    }
    if (config.server.allowInsecureBind) log.warn("allowInsecureBind is on. Anyone who can reach {} can reach the panel without HTTPS", config.server.bind)

    val database = PanelDatabase.open(config.database)
    Runtime.getRuntime().addShutdownHook(Thread(database::close))
    embeddedServer(Netty, host = config.server.bind, port = config.server.port) {
        panel(config, database)
    }.start(wait = true)
}

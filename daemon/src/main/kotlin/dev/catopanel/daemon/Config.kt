package dev.catopanel.daemon

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlException
import kotlinx.serialization.Serializable
import java.net.InetAddress
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

@Serializable
data class PanelConfig(
    val server: ServerConfig,
    val database: DatabaseConfig,
    val web: WebConfig,
    val security: SecurityConfig,
    val sftp: SftpConfig = SftpConfig(),
    val paths: PathsConfig = PathsConfig(),
    val limits: LimitsConfig = LimitsConfig(),
    val retention: RetentionConfig = RetentionConfig(),
    val thunderstore: ThunderstoreConfig = ThunderstoreConfig(),
    val hexium: HexiumConfig = HexiumConfig(),
)

@Serializable
data class ServerConfig(
    val bind: String = "127.0.0.1",
    val port: Int = 8420,
    val publicOrigin: String,
    val trustedProxies: List<String> = listOf("127.0.0.1"),
    val allowInsecureBind: Boolean = false,
)

@Serializable
data class DatabaseConfig(val url: String, val username: String? = null, val password: String? = null) {
    // Config objects end up in logs and error messages.
    override fun toString() = "DatabaseConfig(url=${url.substringBefore('?')}, username=$username, password=********)"
}

@Serializable
data class WebConfig(val root: String)

/** [keyFile] encrypts stored secrets. It is not in the database, so a leaked database alone does not reveal them. */
@Serializable
data class SecurityConfig(val keyFile: String)

/**
 * On by default, as the owner decided. Its port faces the internet without the HTTPS proxy in between, and accepts
 * only passwords that the panel makes, so nobody can sign in until someone makes one.
 *
 * @property publicHost what people connect to. Without it, the panel's own host name
 */
@Serializable
data class SftpConfig(
    val enabled: Boolean = true,
    val bind: String = "0.0.0.0",
    val port: Int = 5658,
    val publicHost: String? = null,
    val hostKeyFile: String = "/var/lib/catopanel/sftp_host_key",
)

/**
 * The units in `deploy/` have these paths written in them, so changing them only makes sense for development.
 *
 * @property reservedPorts one port on each line, for games that something else runs here, also while they are stopped
 */
@Serializable
data class PathsConfig(
    val root: String = "/srv/catopanel",
    val logs: String = "/var/log/catopanel",
    val reservedPorts: String = "/etc/catopanel/reserved-ports",
)

@Serializable
data class LimitsConfig(val minFreeDiskGb: Int = 5)

@Serializable
data class RetentionConfig(val auditDays: Int = 180, val consoleRotations: Int = 5)

@Serializable
data class ThunderstoreConfig(val enabled: Boolean = true)

@Serializable
data class HexiumConfig(val enabled: Boolean = true)

/** With what people connect to filled in. */
fun SftpConfig.withHost(server: ServerConfig) = copy(publicHost = publicHost ?: URI(server.publicOrigin).host)

class ConfigException(message: String) : Exception(message)

fun loadConfig(path: Path): PanelConfig {
    if (!path.exists()) throw ConfigException("Config file not found: $path")
    val config = try {
        Yaml.default.decodeFromString(PanelConfig.serializer(), path.readText())
    } catch (e: YamlException) {
        // The exception text can quote the file, which may hold a password.
        throw ConfigException("Config file $path is not valid near line ${e.line} (${e.path.toHumanReadableString()})")
    }
    return config.also(::validate)
}

private val HOST = Regex("[A-Za-z0-9.:-]+")

fun validate(config: PanelConfig) {
    val server = config.server
    if (server.port !in 1..65535) throw ConfigException("server.port must be from 1 to 65535")
    if (!InetAddress.getByName(server.bind).isLoopbackAddress && !server.allowInsecureBind) {
        throw ConfigException("server.bind ${server.bind} is reachable from the network. Use 127.0.0.1 behind an HTTPS proxy, or set allowInsecureBind")
    }
    val origin = runCatching { URI(server.publicOrigin) }.getOrNull()
    val local = origin?.host == "localhost" || origin?.host == "127.0.0.1"
    val plain = origin != null && origin.rawPath.isNullOrEmpty() && origin.rawQuery == null && origin.host != null
    if (!plain || (origin.scheme != "https" && !(local && origin.scheme == "http"))) {
        throw ConfigException("server.publicOrigin must look like https://panel.example.com, with no path")
    }
    if (config.sftp.port !in 1..65535) throw ConfigException("sftp.port must be from 1 to 65535")
    if (config.sftp.publicHost?.matches(HOST) == false) throw ConfigException("sftp.publicHost must be a host name or address, without a port")
    if (config.limits.minFreeDiskGb !in 0..10_000) throw ConfigException("limits.minFreeDiskGb must be from 0 to 10000")
    if (config.retention.auditDays !in 1..3650) throw ConfigException("retention.auditDays must be from 1 to 3650")
    if (config.retention.consoleRotations !in 1..100) throw ConfigException("retention.consoleRotations must be from 1 to 100")
    if (config.database.url.let { !it.startsWith("jdbc:sqlite:") && !it.startsWith("jdbc:postgresql:") }) {
        throw ConfigException("database.url must start with jdbc:sqlite: or jdbc:postgresql:")
    }
}

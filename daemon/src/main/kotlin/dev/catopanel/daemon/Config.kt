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
    if (config.database.url.let { !it.startsWith("jdbc:sqlite:") && !it.startsWith("jdbc:postgresql:") }) {
        throw ConfigException("database.url must start with jdbc:sqlite: or jdbc:postgresql:")
    }
}

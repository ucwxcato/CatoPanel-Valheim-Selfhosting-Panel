package dev.catopanel.ctl

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

/**
 * Ports in the files that PufferPanel keeps for each server, whether it runs or not. Only reads. A game may also use the
 * next port, as Valheim does, so that one is kept free as well.
 */
fun reservedPorts(folder: Path): List<Int> {
    val files = try { Files.list(folder).use { all -> all.filter { it.extension == "json" }.toList() } } catch (_: IOException) { return emptyList() }
    return files.flatMap { file ->
        try { portsIn(Json.parseToJsonElement(file.readText()), false) } catch (_: IOException) { emptyList() } catch (_: SerializationException) { emptyList() }
    }.filter { it in 1024..65534 }.flatMap { listOf(it, it + 1) }.distinct().sorted()
}

/** [wanted] once a name above says that this is a port: `"port": {"value": 2456}`, or `"port": 2456`. */
private fun portsIn(json: JsonElement, wanted: Boolean): List<Int> = when (json) {
    is JsonObject -> json.flatMap { (name, value) -> portsIn(value, "port" in name.lowercase() || (wanted && name == "value")) }
    is JsonArray -> json.flatMap { portsIn(it, wanted) }
    is JsonPrimitive -> if (wanted) listOfNotNull(json.contentOrNull?.toIntOrNull()) else emptyList()
}

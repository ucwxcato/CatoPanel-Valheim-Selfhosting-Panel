package dev.catopanel.daemon

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Path
import kotlin.io.path.readText

object OpenApi {
    @Suppress("UNCHECKED_CAST")
    val document = Load(LoadSettings.builder().build())
        .loadFromString(Path.of(System.getProperty("catopanel.openapi")).readText()) as Map<String, Any>

    /** Problems found when [json] is checked against a schema from the contract. */
    fun errors(schema: String, json: String): List<String> {
        val root = mapOf("\$ref" to "#/components/schemas/$schema", "components" to document["components"])
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(JsonMapper().writeValueAsString(root), InputFormat.JSON)
            .validate(json, InputFormat.JSON).map { it.toString() }
    }
}

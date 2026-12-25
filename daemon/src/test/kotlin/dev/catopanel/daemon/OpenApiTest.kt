package dev.catopanel.daemon

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@Suppress("UNCHECKED_CAST")
class OpenApiTest {
    private val operations = (OpenApi.document["paths"] as Map<String, Map<String, Any>>).flatMap { (path, item) ->
        item.filterKeys { it in setOf("get", "post", "put", "patch", "delete") }
            .map { (method, operation) -> Triple(method, path, operation as Map<String, Any>) }
    }

    @Test
    fun `every operation declares who may call it`() {
        assertTrue(operations.size >= 18)
        assertEquals(emptyList<String>(), operations.filter { (_, _, op) -> op["x-scope"] == null }.map { "${it.first} ${it.second}" })
    }

    @Test
    fun `every change made with a session needs the CSRF token`() {
        val missing = operations.filter { (method, _, op) ->
            method != "get" && op["x-scope"] !in setOf("public", "challenge") &&
                (op["parameters"] as? List<Map<String, Any>>).orEmpty().none { it["\$ref"] == "#/components/parameters/Csrf" }
        }
        assertEquals(emptyList<String>(), missing.map { "${it.first} ${it.second}" })
    }

    @Test
    fun `the schema check notices a wrong body`() {
        assertTrue(OpenApi.errors("Problem", """{"title":"x"}""").isNotEmpty())
    }
}

package dev.catopanel.daemon

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.writeText

class ConfigTest {
    @TempDir
    lateinit var dir: Path

    private fun load(server: String, database: String = "url: 'jdbc:sqlite:x.db'"): PanelConfig {
        val file = dir.resolve("c.yaml")
        file.writeText("server: { $server }\ndatabase: { $database }\nweb: { root: dist }\nsecurity: { keyFile: k }\n")
        return loadConfig(file)
    }

    @Test
    fun `the example config loads`() {
        val config = loadConfig(Path.of(System.getProperty("catopanel.openapi")).resolve("../../deploy/config/dev.example.yaml").normalize())
        assertEquals("127.0.0.1", config.server.bind)
    }

    @Test
    fun `refuses a public address unless told otherwise`() {
        val origin = "publicOrigin: 'https://panel.example.com'"
        assertThrows(ConfigException::class.java) { load("bind: 0.0.0.0, $origin") }
        assertEquals("0.0.0.0", load("bind: 0.0.0.0, allowInsecureBind: true, $origin").server.bind)
    }

    @ParameterizedTest
    @ValueSource(strings = ["http://panel.example.com", "https://panel.example.com/", "https://panel.example.com/x", "https://p.example?x", "panel.example.com", "ftp://localhost", "", "http://localhost.evil.example"])
    fun `refuses an unusable public origin`(origin: String) {
        assertThrows(ConfigException::class.java) { load("publicOrigin: '$origin'") }
    }

    @Test
    fun `refuses an unknown key without quoting the file`() {
        val e = assertThrows(ConfigException::class.java) {
            load("publicOrigin: 'http://localhost:1'", "url: 'jdbc:postgresql://h/d', passwrod: hunter2-secret")
        }
        assertFalse("hunter2" in e.message!!)
        assertEquals(null, e.cause)
    }

    @Test
    fun `never prints the database password`() {
        val text = load("publicOrigin: 'http://localhost:1'", "url: 'jdbc:postgresql://h/d?password=alsosecret', password: hunter2").toString()
        assertFalse("hunter2" in text || "alsosecret" in text, text)
        assertTrue("jdbc:postgresql://h/d" in text)
    }
}

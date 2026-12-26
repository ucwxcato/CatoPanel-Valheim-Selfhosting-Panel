package dev.catopanel.ctl

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CtlTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `makes a key once, an owner, and resets`() {
        val key = dir.resolve("sub/panel.key")
        val config = dir.resolve("c.yaml")
        fun quoted(path: Path) = "'" + path.toString().replace('\\', '/') + "'"
        config.writeText("server: { publicOrigin: 'http://localhost:1' }\ndatabase: { url: 'jdbc:sqlite:${dir.resolve("p.db").toString().replace('\\', '/')}' }\nweb: { root: x }\nsecurity: { keyFile: ${quoted(key)} }\n")
        fun ctl(vararg args: String, password: String = "seven quiet ravens") = run(listOf("--config", config.toString()) + args) { password }

        assertEquals(0, ctl("create-key"))
        val first = key.readText()
        assertEquals(1, ctl("create-key"))
        assertEquals(first, key.readText())

        assertEquals(1, ctl("create-owner", "Owner", password = "password"))
        assertEquals(0, ctl("create-owner", "Owner"))
        assertEquals(1, ctl("create-owner", "OWNER"))
        assertEquals(0, ctl("reset-password", "owner", password = "four grey longships"))
        assertEquals(1, ctl("reset-password", "nobody"))
        assertEquals(0, ctl("reset-2fa", "Owner"))

        assertEquals(64, ctl("create-owner"))
        assertEquals(64, ctl("create-owner", "Owner", "password-as-argument"))
        assertEquals(78, run(listOf("--config", "missing.yaml", "create-key")) { "" })
    }
}

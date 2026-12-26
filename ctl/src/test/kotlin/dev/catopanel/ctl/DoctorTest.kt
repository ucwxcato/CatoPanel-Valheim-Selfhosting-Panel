package dev.catopanel.ctl

import dev.catopanel.daemon.DatabaseConfig
import dev.catopanel.daemon.PanelConfig
import dev.catopanel.daemon.PathsConfig
import dev.catopanel.daemon.SecurityConfig
import dev.catopanel.daemon.ServerConfig
import dev.catopanel.daemon.WebConfig
import dev.catopanel.daemon.db.PanelDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class DoctorTest {
    @TempDir lateinit var dir: Path

    private val libraries = "\tlibatomic.so.1 (libc6,x86-64) => /x\n\tlibpulse.so.0 (libc6) => /x\n\tlibstdc++.so.6 (libc6) => /x\n\tlibpulse-mainloop-glib.so.0 (libc6) => /x"

    private inner class Pretend(val libs: String = libraries, val answers: Map<String, Int> = emptyMap()) : Machine {
        override val root = dir
        override fun run(vararg command: String) = when (command[0]) { "ldconfig" -> libs; "systemctl" -> "enabled"; else -> null }
        override fun get(address: String) = answers[address]
    }

    private fun config(origin: String = "https://panel.example.com") = PanelConfig(
        ServerConfig(publicOrigin = origin), DatabaseConfig("jdbc:sqlite:${dir.resolve("p.db")}"), WebConfig("x"), SecurityConfig(dir.resolve("none.key").toString()), paths = PathsConfig("/srv", "/log"),
    )
    private fun doctor(machine: Machine, origin: String = "https://panel.example.com") = Doctor(config(origin), machine).run()
    private fun List<Finding>.has(level: Level, text: String) = any { it.level == level && text in it.text }

    @Test
    fun `names what is missing`() {
        val found = doctor(Pretend(libs = libraries.lines().dropLast(1).joinToString("\n")))
        assertTrue(found.has(Level.PROBLEM, "libpulse-mainloop-glib0"), "$found")
        assertFalse(found.has(Level.PROBLEM, "libatomic1"))
        for (text in listOf("lib32gcc-s1", "SteamCMD", "cato-launch", "catopanel-server@.service", "none.key", "no database", "does not answer at http://127.0.0.1:8420")) assertTrue(found.has(Level.PROBLEM, text), "$text in $found")
        assertTrue(found.has(Level.ADVICE, "does not answer from here"))
    }

    @Test
    fun `looks at the database without changing it, and wants an admin`() {
        PanelDatabase.open(config().database).close()
        val found = doctor(Pretend(answers = mapOf("http://127.0.0.1:8420/readyz" to 200, "https://panel.example.com/api/v1/auth/me" to 502)))
        assertTrue(found.has(Level.OK, "The database is in order"), "$found")
        assertTrue(found.has(Level.PROBLEM, "No account has full access"))
        assertTrue(found.has(Level.OK, "The panel answers"))
        assertTrue(found.has(Level.PROBLEM, "answers with 502"))
        assertTrue(doctor(Pretend(answers = mapOf("https://panel.example.com/api/v1/auth/me" to 401))).has(Level.OK, "leads to the panel"))
        assertTrue(doctor(Pretend(), "http://localhost:8420").has(Level.ADVICE, "SSH tunnel"))
    }

    @Test
    fun `ssh advice follows the first value, included files first`() {
        val folder = dir.resolve("etc/ssh/sshd_config.d").createDirectories()
        dir.resolve("etc/ssh/sshd_config").writeText("PermitRootLogin yes\n#PasswordAuthentication no\nPasswordAuthentication yes\n")
        assertTrue(doctor(Pretend()).has(Level.ADVICE, "SSH lets root sign in with a password"))
        folder.resolve("50-cloud.conf").writeText("PasswordAuthentication no\n")
        assertFalse(doctor(Pretend()).any { "SSH" in it.text && "password" in it.text.lowercase() })
    }

    @Test
    fun `finds the ports of PufferPanel's servers`() {
        val folder = dir.resolve("servers").createDirectories()
        folder.resolve("a.json").writeText("""{"id":"a","data":{"port":{"value":2456,"type":"integer"},"name":{"value":"9999"}}}""")
        folder.resolve("b.json").writeText("""{"data":{"rconport":{"value":"25575"},"ip":{"value":"0.0.0.0"}},"port":25565}""")
        folder.resolve("broken.json").writeText("{")
        assertEquals(listOf(2456, 2457, 25565, 25566, 25575, 25576), reservedPorts(folder))
        assertEquals(emptyList<Int>(), reservedPorts(dir.resolve("nothing")))
    }
}

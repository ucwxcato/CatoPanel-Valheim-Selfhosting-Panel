package dev.catopanel.daemon

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.PanelState
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.security.passwordProblem
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.writeText

class SecurityTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `password hashes are salted Argon2id, and old settings are noticed`() = runBlocking {
        val hasher = PasswordHasher()
        val hash = hasher.hash("blå fjord væren")
        assertTrue(hash.startsWith("\$argon2id\$v=19\$m=65536,t=3,p=1$"), hash)
        assertNotEquals(hash, hasher.hash("blå fjord væren"))
        assertTrue(hasher.verify("bl\u0061\u030A fjord væren", hash), "the same letter typed another way")
        assertFalse(hasher.verify("blå fjord være", hash))
        assertFalse(hasher.verify("anything", null))
        assertFalse(hasher.isOutdated(hash))
        assertTrue(PasswordHasher(memoryKb = 32_768).isOutdated(hash))
    }

    /** The value from the reference implementation (password, somesalt, t=2, 64 MB), also confirmed with Node. */
    @Test
    fun `reads a hash made by the reference implementation`() = runBlocking {
        val known = "\$argon2id\$v=19\$m=65536,t=2,p=1\$c29tZXNhbHQ\$CTFhFdXPJO1aFaMaO6Mm5c8y7cJHAph8ArZWb2GRPPc"
        assertTrue(PasswordHasher().verify("password", known))
    }

    @Test
    fun `good passwords are not refused`() {
        for (good in listOf("seven quiet ravens", "correct-horse-battery", "Tr7!kk0pq_zzL9", "dragon-boat-in-the-fog", "мой длинный пароль", "raven", "mjod42")) assertNull(passwordProblem(good, "Astrid"), good)
        for (bad in listOf("Password1234", "abcdefghijkl", "999999999999", "xx-ASTRID-longer", "catopanel2024")) assertTrue(passwordProblem(bad, "Astrid") != null, bad)
    }

    @Test
    fun `a stored secret opens only with the same key and in its own place`() {
        val key = PanelKey(ByteArray(32) { 1 })
        val stored = key.encrypt("secret".toByteArray(), "totp a")
        assertArrayEquals("secret".toByteArray(), key.decrypt(stored, "totp a"))
        assertNotEquals(stored, key.encrypt("secret".toByteArray(), "totp a"))
        assertThrows(IllegalStateException::class.java) { key.decrypt(stored, "totp b") }
        assertThrows(IllegalStateException::class.java) { PanelKey(ByteArray(32) { 2 }).decrypt(stored, "totp a") }
        assertThrows(ConfigException::class.java) { PanelKey.load(dir.resolve("none")) }
        val file = dir.resolve("k").also { it.writeText("c2hvcnQ=") }
        assertThrows(ConfigException::class.java) { PanelKey.load(file) }
        file.writeText(PanelKey.generate())
        PanelKey.load(file)
    }

    @Test
    fun `errors reach the log without the values in them`() {
        val captured = ByteArrayOutputStream()
        val original = System.out
        System.setOut(PrintStream(captured, true))
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        try {
            // The console appender holds on to System.out, so set logging up again.
            context.reset()
            ch.qos.logback.classic.joran.JoranConfigurator().also { it.context = context }.doConfigure(javaClass.getResource("/logback.xml"))
            (context.getLogger("Exposed") as Logger).let { assertEquals(Level.OFF, it.effectiveLevel) }
            PanelDatabase.open(DatabaseConfig("jdbc:sqlite:${dir.resolve("log.db")}")).use { db ->
                runBlocking { db.query { PanelState.insert { it[PanelState.key] = "a"; it[value] = "1" } } }
                val e = assertThrows(Exception::class.java) { runBlocking { db.query { PanelState.insert { it[PanelState.key] = "a"; it[value] = "hunter2-secret" } } } }
                LoggerFactory.getLogger("test").error("Unhandled error", IllegalStateException("password=hunter2-secret", e))
            }
        } finally {
            System.setOut(original)
            context.reset()
            ch.qos.logback.classic.joran.JoranConfigurator().also { it.context = context }.doConfigure(javaClass.getResource("/logback.xml"))
        }
        val log = captured.toString()
        assertTrue("Unhandled error" in log && "IllegalStateException" in log && "SQLSTATE" in log && "SecurityTest" in log, log)
        assertFalse("hunter2" in log, log)
    }
}

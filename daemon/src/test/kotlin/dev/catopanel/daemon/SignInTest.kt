package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.security.Totp
import dev.catopanel.daemon.db.RecoveryCodes
import dev.catopanel.daemon.db.Sessions
import dev.catopanel.daemon.db.UserTotp
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SignInTest {
    @TempDir
    lateinit var dir: Path
    private lateinit var panel: TestPanel

    @BeforeEach fun open() { panel = TestPanel(dir) }
    @AfterEach fun close() = panel.close()

    private fun owner(block: suspend TestPanel.() -> Unit) = panel.test {
        user("Owner", setOf(Scope.ADMIN))
        block()
    }

    @Test
    fun `signs in, stays signed in, and signs out`() = owner {
        val browser = Browser(this)
        val response = browser.login(" OWNER ")
        assertEquals(emptyList<String>(), OpenApi.errors("LoginResult", response.bodyAsText()))
        val header = response.headers["Set-Cookie"].orEmpty()
        for (part in listOf("__Host-cato=", "Secure", "HttpOnly", "SameSite=Strict", "Path=/")) assertTrue(part in header, "$part missing: $header")
        assertFalse("Domain" in header)

        val me = browser.send("GET", "/auth/me")
        assertEquals(emptyList<String>(), OpenApi.errors("Me", me.bodyAsText()))
        assertEquals("no-store", me.headers["Cache-Control"])
        assertEquals(browser.csrf, me.json().text("csrfToken"), "the same after a reload")

        val old = browser.cookie
        assertEquals("204 ", browser.send("POST", "/auth/logout").code())
        assertNull(browser.cookie)
        browser.cookie = old
        assertEquals("401 SIGNED_OUT", browser.send("GET", "/auth/me").code())
    }

    @Test
    fun `wrong name, wrong password and disabled account look the same`() = owner {
        val id = user("Bjorn")
        user("Second", setOf(Scope.ADMIN))
        signedIn("Second").send("PATCH", "/users/$id", """{"disabled":true}""").let { assertEquals("204 ", it.code()) }
        now += 61_000
        val answers = listOf("nobody" to PASSWORD, "Owner" to "wrong", "Bjorn" to PASSWORD).map { (name, password) ->
            Browser(this).login(name, password).let { "${it.code()} ${it.json().text("title")} ${it.headers["Set-Cookie"]}" }
        }
        assertEquals(1, answers.toSet().size, "$answers")
        assertTrue(answers.first().startsWith("401 SIGN_IN_FAILED"))
        assertFalse("nobody" in auditText(), "an unknown name may be a mistyped password")
    }

    @Test
    fun `nothing readable is stored`() = owner {
        val browser = signedIn("Owner")
        val rows = db.query { Sessions.selectAll().joinToString("\n") }
        assertFalse(browser.cookie!! in rows || browser.csrf!! in rows)
        assertFalse(PASSWORD in auditText())
    }

    @Test
    fun `limits tries per address, and slows down tries at one account without locking it`() = owner {
        val browser = Browser(this)
        repeat(5) { assertEquals("401 SIGN_IN_FAILED", browser.login("Owner", "wrong").code()) }
        val limited = browser.login("Owner")
        assertEquals("429 RATE_LIMITED", limited.code())
        assertEquals("60", limited.headers["Retry-After"])
        assertEquals(listOf(1000L, 2000L), slept)
        // Another address is not limited, and the right password still works, only later.
        val elsewhere = browser.send("POST", "/auth/login", """{"username":"Owner","password":"$PASSWORD"}""", mapOf("X-Forwarded-For" to "203.0.113.9"))
        assertEquals("200 ", elsewhere.code())
        assertEquals(4000L, slept.last())
    }

    @Test
    fun `a visitor cannot pretend to be another address`() = owner {
        val browser = Browser(this)
        var limited = 0
        repeat(8) { i ->
            // Caddy adds the real address last. Whatever comes before it was sent by the visitor.
            val response = browser.send("POST", "/auth/login", """{"username":"x","password":"y"}""", mapOf("X-Forwarded-For" to "198.51.100.$i, 203.0.113.9"))
            if (response.status.value == 429) limited++
        }
        assertEquals(3, limited)
    }

    @Test
    fun `one IPv6 network counts as one address`() = owner {
        val codes = (1..6).map { Browser(this).send("POST", "/auth/login", """{"username":"x","password":"y"}""", mapOf("X-Forwarded-For" to "2001:db8:1:2::$it")).status.value }
        assertEquals(429, codes.last())
    }

    @Test
    fun `sessions end after 12 idle hours and after 7 days`() = owner {
        val hour = 3_600_000L
        val browser = signedIn("Owner")
        repeat(3) { now += 11 * hour; assertEquals("200 ", browser.send("GET", "/auth/me").code()) }
        now += 12 * hour
        assertEquals("401 SIGNED_OUT", browser.send("GET", "/auth/me").code())

        val busy = signedIn("Owner")
        repeat(15) { now += 11 * hour; busy.send("GET", "/auth/me") }
        now += 4 * hour
        assertEquals("401 SIGNED_OUT", busy.send("GET", "/auth/me").code())
    }

    @Test
    fun `changing the password ends other sessions and refuses weak ones`() = owner {
        val here = signedIn("Owner")
        val there = signedIn("Owner")
        fun body(current: String, new: String) = """{"currentPassword":"$current","newPassword":"$new"}"""
        assertEquals("""{"currentPassword":"This is not your current password."}""", here.send("POST", "/auth/password", body("nope", "a much better one")).json().at("fieldErrors").toString())
        for (weak in listOf("short", "password123456", "P4ssw0rd!2024", "123456789012", "qwertyuiopas", "aaaaaaaaaaaaaa", "my-owner-pass-1", "valheim-2024")) {
            now += 61_000
            assertEquals("400 INVALID_INPUT", here.send("POST", "/auth/password", body(PASSWORD, weak)).code(), weak)
        }
        now += 61_000
        assertEquals("204 ", here.send("POST", "/auth/password", body(PASSWORD, "four grey longships")).code())
        assertEquals("200 ", here.send("GET", "/auth/me").code())
        assertEquals("401 SIGNED_OUT", there.send("GET", "/auth/me").code())
        now += 61_000
        assertEquals("401 SIGN_IN_FAILED", there.login("Owner").code())
        assertEquals("200 ", there.login("Owner", "four grey longships").code())
    }

    @Test
    fun `lists own sessions only, and can end one`() = owner {
        val here = signedIn("Owner")
        val there = signedIn("Owner")
        user("Bjorn")
        val bjorn = signedIn("Bjorn")
        val list = here.send("GET", "/auth/sessions").json() as JsonArray
        assertEquals(2, list.size)
        for (item in list) assertEquals(emptyList<String>(), OpenApi.errors("Session", item.toString()))
        val other = list.single { it.text("current") == "false" }.text("id")
        assertEquals("404 NOT_FOUND", bjorn.send("DELETE", "/auth/sessions/$other").code())
        assertEquals("204 ", here.send("DELETE", "/auth/sessions/$other").code())
        assertEquals("401 SIGNED_OUT", there.send("GET", "/auth/me").code())
    }

    @Nested
    inner class CsrfTest {
        @Test
        fun `changes need the token and the panel's own origin`() = owner {
            val browser = signedIn("Owner")
            for (token in listOf(null, "", "x", browser.csrf!!.dropLast(1))) {
                assertEquals("403 BAD_CSRF", browser.send("POST", "/auth/logout", headers = mapOf("X-CSRF-Token" to token)).code())
            }
            for (origin in listOf(null, "null", "https://evil.example", "http://localhost.evil.example", "http://localhost:81", "https://localhost")) {
                assertEquals("403 BAD_ORIGIN", browser.send("POST", "/auth/logout", headers = mapOf("Origin" to origin)).code(), "$origin")
                assertEquals("403 BAD_ORIGIN", browser.send("POST", "/auth/login", "{}", mapOf("Origin" to origin)).code(), "$origin")
                assertEquals("403 BAD_ORIGIN", browser.send("POST", "/invites/accept", "{}", mapOf("Origin" to origin)).code(), "$origin")
            }
            assertEquals("200 ", browser.send("GET", "/auth/me").code(), "still signed in")
        }

        @Test
        fun `one session's token does not work for another`() = owner {
            val a = signedIn("Owner")
            val b = signedIn("Owner")
            assertNotEquals(a.csrf, b.csrf)
            assertEquals("403 BAD_CSRF", a.send("POST", "/auth/logout", headers = mapOf("X-CSRF-Token" to b.csrf)).code())
        }

        @Test
        fun `bodies must be small, strict JSON`() = owner {
            val browser = Browser(this)
            for (body in listOf("", "[]", "{", """{"username":"a"}""", """{"username":"a","password":"b","extra":1}""")) {
                assertEquals("400 BAD_REQUEST", browser.send("POST", "/auth/login", body).code(), body)
            }
            assertEquals("413 TOO_LARGE", browser.send("POST", "/auth/login", " ".repeat(70_000)).code())
        }
    }

    @Nested
    inner class TwoFactorTest {
        private lateinit var secret: ByteArray
        private lateinit var recovery: List<String>
        private fun TestPanel.code(steps: Int = 0) = Totp.codeAt(secret, now / 30_000 + steps)

        private suspend fun TestPanel.turnOn(): Browser {
            val browser = signedIn("Owner")
            val enrolled = browser.send("POST", "/auth/2fa/enroll").json()
            secret = enrolled.text("secret").let { text -> // base32
                val bits = text.map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(it).toString(2).padStart(5, '0') }.joinToString("")
                bits.chunked(8).filter { it.length == 8 }.map { it.toInt(2).toByte() }.toByteArray()
            }
            assertTrue(enrolled.text("otpauthUri").startsWith("otpauth://totp/CatoPanel:Owner?secret=${enrolled.text("secret")}&issuer=CatoPanel"))
            assertEquals("400 INVALID_INPUT", browser.send("POST", "/auth/2fa/confirm", """{"code":"${wrong()}"}""").code())
            assertEquals("false", browser.send("GET", "/auth/me").json().text("twoFactorEnabled"), "not on until confirmed")
            val confirmed = browser.send("POST", "/auth/2fa/confirm", """{"code":"${code()}"}""")
            assertEquals("200 ", confirmed.code())
            recovery = (confirmed.json().at("recoveryCodes") as JsonArray).map { it.jsonPrimitive.content }
            now += 61_000
            return browser
        }

        private fun TestPanel.wrong(): String {
            val right = (-2..2).map { code(it) }
            return (100_000..999_999).first { "$it" !in right }.toString()
        }

        private suspend fun Browser.challenge(): String {
            val response = login("Owner")
            assertEquals(emptyList<String>(), OpenApi.errors("LoginResult", response.bodyAsText()))
            assertNull(response.headers["Set-Cookie"])
            return response.json().text("challenge")
        }

        private suspend fun Browser.verify(challenge: String, code: String) = send("POST", "/auth/2fa/verify", """{"challenge":"$challenge","code":"$code"}""")

        @Test
        fun `RFC 6238 test values`() {
            val key = "12345678901234567890".toByteArray()
            for ((time, code) in mapOf(59L to "287082", 1111111109L to "081804", 1234567890L to "005924", 20000000000L to "353130")) {
                assertEquals(code, Totp.codeAt(key, time / 30))
            }
        }

        @Test
        fun `no session exists before the code is accepted`() = owner {
            turnOn()
            val sessions = db.query { Sessions.selectAll().count() }
            val browser = Browser(this)
            val challenge = browser.challenge()
            assertEquals("401 SIGNED_OUT", browser.send("GET", "/auth/me").code())
            assertEquals(sessions, db.query { Sessions.selectAll().count() })
            val answer = browser.verify(challenge, code())
            assertEquals("200 ", answer.code())
            assertEquals(emptyList<String>(), OpenApi.errors("Me", answer.bodyAsText()))
            assertEquals("200 ", browser.send("GET", "/auth/me").code())
            assertEquals("401 CODE_REFUSED", browser.verify(challenge, code(1)).code(), "a challenge works once")
        }

        @Test
        fun `a code works once, and a step early or late`() = owner {
            turnOn()
            val browser = Browser(this)
            assertEquals("200 ", browser.verify(browser.challenge(), code(-1)).code())
            assertEquals("401 CODE_REFUSED", browser.verify(browser.challenge(), code(-1)).code())
            assertEquals("200 ", browser.verify(browser.challenge(), code(1)).code())
            assertEquals("401 CODE_REFUSED", browser.verify(browser.challenge(), code(0)).code(), "older than one already used")
        }

        @Test
        fun `a challenge ends after five wrong codes or five minutes`() = owner {
            turnOn()
            val browser = Browser(this)
            val guessed = browser.challenge()
            repeat(5) { assertEquals("401 CODE_REFUSED", browser.verify(guessed, wrong()).code()) }
            now += 61_000
            assertEquals("401 CODE_REFUSED", browser.verify(guessed, code()).code())
            val late = browser.challenge()
            now += 5 * 60_000 + 1
            assertEquals("401 CODE_REFUSED", browser.verify(late, code()).code())
            assertTrue(audit().count { it.startsWith("auth.code FAILED") } == 5)
        }

        @Test
        fun `new challenges do not give more guesses`() = owner {
            turnOn()
            val results = (1..12).map { i ->
                val browser = Browser(this)
                now += 13_000
                val from = mapOf("X-Forwarded-For" to "203.0.113.$i")
                val challenge = browser.send("POST", "/auth/login", """{"username":"Owner","password":"$PASSWORD"}""", from).json().text("challenge")
                browser.send("POST", "/auth/2fa/verify", """{"challenge":"$challenge","code":"${wrong()}"}""", from).status.value
            }
            assertEquals(429, results.last(), "$results")
        }

        @Test
        fun `recovery codes work once each, however they are typed`() = owner {
            turnOn()
            assertEquals(10, recovery.toSet().size)
            val browser = Browser(this)
            assertEquals("200 ", browser.verify(browser.challenge(), recovery[0].lowercase().replace("-", " ")).code())
            assertEquals("401 CODE_REFUSED", browser.verify(browser.challenge(), recovery[0]).code())
            val stored = db.query { RecoveryCodes.selectAll().joinToString() + UserTotp.selectAll().joinToString() }
            assertFalse(recovery.any { it in stored || it.replace("-", "") in stored } || Totp.base32(secret) in stored)
        }

        @Test
        fun `entering the password again needs the code too`() = owner {
            val browser = turnOn()
            assertEquals("400 INVALID_INPUT", browser.send("POST", "/auth/reauth", """{"password":"$PASSWORD"}""").code())
            assertEquals("204 ", browser.send("POST", "/auth/reauth", """{"password":"$PASSWORD","code":"${code()}"}""").code())
        }

        @Test
        fun `can be turned off, and then the password is enough`() = owner {
            val browser = turnOn()
            assertEquals("409 ALREADY_ON", browser.send("POST", "/auth/2fa/enroll").code())
            assertEquals("204 ", browser.send("POST", "/auth/2fa/disable").code())
            assertEquals("SIGNED_IN", Browser(this).login("Owner").json().text("status"))
        }

        @Test
        fun `an admin can reset someone else's, but not another admin's`() = owner {
            turnOn()
            val boss = user("Boss", setOf(Scope.ADMIN))
            val ownerId = db.query { UserTotp.selectAll().single()[UserTotp.userId] }
            val admin = signedIn("Boss")
            assertEquals("403 TARGET_IS_ADMIN", admin.send("POST", "/users/$ownerId/reset-2fa").code())
            assertEquals("403 OWN_ACCOUNT", admin.send("POST", "/users/$boss/reset-2fa").code())
            // Once the owner is no longer an admin, the reset works and ends their sessions.
            val version = (admin.send("GET", "/users").json() as JsonArray).single { it.text("id") == ownerId }.text("version")
            assertEquals("204 ", admin.send("PUT", "/users/$ownerId/grants", """{"scopes":[]}""", mapOf("If-Match" to version)).code())
            assertEquals("204 ", admin.send("POST", "/users/$ownerId/reset-2fa").code())
            now += 61_000
            assertEquals("SIGNED_IN", Browser(this).login("Owner").json().text("status"))
        }
    }
}

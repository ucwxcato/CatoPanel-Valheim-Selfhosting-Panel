package dev.catopanel.daemon.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64

/** Argon2id, stored in the usual `$argon2id$v=19$m=..,t=..,p=..$salt$hash` form. */
class PasswordHasher(private val memoryKb: Int = 65_536, private val iterations: Int = 3) {
    // Each hash needs memoryKb. Without a limit, many sign-ins at once could use up the memory.
    private val slots = Semaphore(2)

    suspend fun hash(password: String): String {
        val salt = randomBytes(16)
        return "${prefix()}${encode(salt)}$${encode(run(password, salt, memoryKb, iterations, 32))}"
    }

    /** With no stored hash it does the same work and fails, so timing does not show which names exist. */
    suspend fun verify(password: String, stored: String?): Boolean {
        val match = stored?.let(FORMAT::matchEntire)
        if (match == null) {
            hash(password)
            return false
        }
        val (memory, passes, salt, hash) = match.destructured
        val expected = Base64.getDecoder().decode(hash)
        return MessageDigest.isEqual(expected, run(password, Base64.getDecoder().decode(salt), memory.toInt(), passes.toInt(), expected.size))
    }

    fun isOutdated(stored: String) = !stored.startsWith(prefix())

    private fun prefix() = "\$argon2id\$v=19\$m=$memoryKb,t=$iterations,p=1$"

    private suspend fun run(password: String, salt: ByteArray, memory: Int, passes: Int, size: Int): ByteArray = slots.withPermit {
        withContext(Dispatchers.Default) {
            val generator = Argon2BytesGenerator()
            generator.init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(memory).withIterations(passes).withParallelism(1).withSalt(salt).build(),
            )
            // Keyboards can send the same accented letter in two ways.
            val text = Normalizer.normalize(password, Normalizer.Form.NFC)
            ByteArray(size).also { generator.generateBytes(text.toByteArray(), it) }
        }
    }

    private companion object {
        val FORMAT = Regex("""\${'$'}argon2id\${'$'}v=19\${'$'}m=(\d+),t=(\d+),p=1\${'$'}([A-Za-z0-9+/]+)\${'$'}([A-Za-z0-9+/]+)""")
        fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }
}

/** Why a new password is refused, or null if it is fine. */
fun passwordProblem(password: String, username: String): String? {
    val lower = password.lowercase()
    // "P4ssw0rd!2024" is still "password" with little added.
    val readings = listOf(lower, lower.map { LOOKALIKES[it] ?: it }.joinToString(""))
    val common = isSequence(lower) || readings.any { text ->
        text.filter(Char::isLetter) in COMMON || COMMON.any { text.replace(it, "").length <= 5 }
    }
    return when {
        password.codePointCount(0, password.length) < 12 -> "Use at least 12 characters."
        password.length > 256 -> "Use at most 256 characters."
        username.length >= 3 && username.lowercase() in lower -> "Do not use your user name in the password."
        lower.toSet().size < 5 -> "Use more different characters."
        common -> "This password is too common. Try a few unrelated words."
        else -> null
    }
}

private val LOOKALIKES = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's', '!' to 'i')
private val RUNS = listOf("01234567890123456789", "abcdefghijklmnopqrstuvwxyz", "qwertyuiopasdfghjklzxcvbnm").flatMap { listOf(it, it.reversed()) }
private val COMMON = setOf(
    "password", "passwordpassword", "passwort", "passord", "salasana", "qwerty", "qwertyqwerty", "qwertyuiop", "asdfghjkl", "letmein", "welcome",
    "admin", "administrator", "adminadmin", "iloveyou", "changeme", "changemenow", "trustno", "trustnoone", "football", "baseball", "superman",
    "princess", "sunshine", "whatever", "dragon", "monkey", "minecraft", "valheim", "valheimserver", "catopanel", "server", "gameserver", "viking",
)

private fun isSequence(text: String) = RUNS.any { run -> text.filter(Char::isLetterOrDigit).let { it.length >= 6 && it in run } }

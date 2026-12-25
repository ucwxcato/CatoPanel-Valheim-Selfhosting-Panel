package dev.catopanel.daemon.security

import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 6238 with the settings every authenticator app supports: SHA-1, 6 digits, 30 seconds. */
object Totp {
    private const val STEP_MS = 30_000L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun newSecret(): ByteArray = randomBytes(20)

    /** The step [code] belongs to, or null. A step up to [lastUsed] is refused, so a seen code cannot be used again. */
    fun match(secret: ByteArray, code: String, now: Long, lastUsed: Long): Long? {
        val current = now / STEP_MS
        return (current - 1..current + 1).firstOrNull { it > lastUsed && sameText(codeAt(secret, it), code) }
    }

    fun codeAt(secret: ByteArray, step: Long): String {
        val message = ByteArray(8) { (step ushr (56 - 8 * it)).toByte() }
        val hash = Mac.getInstance("HmacSHA1").run { init(SecretKeySpec(secret, "HmacSHA1")); doFinal(message) }
        val offset = hash.last().toInt() and 0xf
        val number = (0..3).fold(0) { sum, i -> (sum shl 8) or (hash[offset + i].toInt() and 0xff) } and 0x7fffffff
        return (number % 1_000_000).toString().padStart(6, '0')
    }

    fun uri(secret: ByteArray, username: String): String {
        val name = URLEncoder.encode(username, Charsets.UTF_8).replace("+", "%20")
        return "otpauth://totp/CatoPanel:$name?secret=${base32(secret)}&issuer=CatoPanel"
    }

    fun base32(bytes: ByteArray): String {
        val bits = bytes.joinToString("") { (it.toInt() and 0xff).toString(2).padStart(8, '0') }
        return bits.chunked(5).joinToString("") { ALPHABET[it.padEnd(5, '0').toInt(2)].toString() }
    }

    fun newRecoveryCode(): String = base32(randomBytes(10)).take(16).chunked(4).joinToString("-")

    /** People type these by hand, so ignore case, spaces and dashes. */
    fun normalizeRecoveryCode(text: String) = text.uppercase().filter { it in ALPHABET }
}

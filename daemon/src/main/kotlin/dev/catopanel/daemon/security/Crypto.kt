package dev.catopanel.daemon.security

import dev.catopanel.daemon.ConfigException
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val random = SecureRandom()

fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

/** 256 random bits, safe in URLs and cookies. */
fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32))

/** Enough for tokens with 256 random bits. Anything a person could guess needs [PanelKey.hmac] or Argon2id. */
fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).toHex()

fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

fun sameText(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

/** The key from `security.keyFile`. A leaked database alone does not reveal what it protects. */
class PanelKey(key: ByteArray) {
    init { require(key.size == SIZE) }

    // One key per purpose, so a value made for one can never be used for the other.
    private val encryption = SecretKeySpec(mac(key, "catopanel encryption v1"), "AES")
    private val hashing = mac(key, "catopanel hashing v1")

    /** [context] must be given again to decrypt, so a value copied to another row does not open. */
    fun encrypt(plain: ByteArray, context: String): String {
        val nonce = randomBytes(NONCE)
        val cipher = cipher(Cipher.ENCRYPT_MODE, nonce, context)
        return "v1:" + Base64.getEncoder().encodeToString(nonce + cipher.doFinal(plain))
    }

    fun decrypt(stored: String, context: String): ByteArray {
        try {
            val bytes = Base64.getDecoder().decode(stored.removePrefix("v1:"))
            return cipher(Cipher.DECRYPT_MODE, bytes.copyOf(NONCE), context).doFinal(bytes, NONCE, bytes.size - NONCE)
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException("A stored secret does not match security.keyFile", e)
        }
    }

    fun hmac(text: String): String = mac(hashing, text).toHex()

    private fun cipher(mode: Int, nonce: ByteArray, context: String) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, encryption, GCMParameterSpec(128, nonce))
        updateAAD(context.toByteArray())
    }

    companion object {
        const val SIZE = 32
        private const val NONCE = 12

        fun load(file: Path): PanelKey {
            if (!Files.isRegularFile(file)) throw ConfigException("Key file not found: $file. Create it with: ctl create-key")
            val key = runCatching { Base64.getDecoder().decode(Files.readString(file).trim()) }.getOrNull()
            if (key?.size != SIZE) throw ConfigException("Key file $file is damaged. Restore it from your copy; a new one cannot read existing secrets")
            return PanelKey(key)
        }

        fun generate(): String = Base64.getEncoder().encodeToString(randomBytes(SIZE)) + "\n"

        private fun mac(key: ByteArray, text: String): ByteArray =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(text.toByteArray()) }
    }
}

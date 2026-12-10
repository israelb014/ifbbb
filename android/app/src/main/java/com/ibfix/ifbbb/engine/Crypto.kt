package com.ibfix.ifbbb.engine

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * SPEC "Encryption": AES-256-GCM, random 12-byte IV, 128-bit tag.
 * Wire = "E1." + base64url_nopad(iv || ciphertext || tag). Pure JVM (unit-testable).
 */
object Crypto {
    const val PREFIX = "E1."
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val rnd = SecureRandom()

    fun isValidKey(keyHex: String) = keyHex.length == 64 && keyHex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "bad hex" }
        return ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun encrypt(plain: String, keyHex: String): String {
        val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hexToBytes(keyHex), "AES"), GCMParameterSpec(TAG_BITS, iv))
        val ctTag = c.doFinal(plain.toByteArray(Charsets.UTF_8)) // JCE appends the tag
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(iv + ctTag)
    }

    /** Returns plaintext, or throws on bad prefix / auth failure. */
    fun decrypt(wire: String, keyHex: String): String {
        val s = wire.trim()
        require(s.startsWith(PREFIX)) { "not E1" }
        val raw = Base64.getUrlDecoder().decode(s.substring(PREFIX.length).trimEnd('='))
        require(raw.size > IV_LEN + 16) { "too short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(hexToBytes(keyHex), "AES"), GCMParameterSpec(TAG_BITS, raw, 0, IV_LEN))
        return String(c.doFinal(raw, IV_LEN, raw.size - IV_LEN), Charsets.UTF_8)
    }

    fun b64urlNoPad(s: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))
}

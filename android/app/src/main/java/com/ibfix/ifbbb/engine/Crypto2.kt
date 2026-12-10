package com.ibfix.ifbbb.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Raw 32-byte key pair as base64url (no padding) strings, same shape as crypto2.mjs {priv, pub}. */
data class KeyPair25519(val priv: String, val pub: String) {
    override fun toString() = "KeyPair25519(pub=$pub)" // never print the private key
}

sealed class OpenResult {
    data class Ok(val obj: JsonObject, val signerKid: String) : OpenResult()
    data class Fail(val reason: String) : OpenResult()
}

/**
 * SPEC "Security v2" primitives — a byte-for-byte port of cloud/worker/crypto2.mjs.
 * Pure JVM (BouncyCastle + javax.crypto), no Android dependencies, so it runs in unit tests.
 */
object Crypto2 {
    const val SEALED = "E2."
    const val SELF = "S2."
    private val AAD = "ifbbb2".toByteArray(Charsets.US_ASCII)
    private val WRAP_INFO = "ifbbb2-wrap".toByteArray(Charsets.US_ASCII)
    private val rnd = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    fun b64u(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64u(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trimEnd('='))

    fun kidOfRaw(rawPub: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(rawPub).copyOf(8).joinToString("") { "%02x".format(it) }

    /** kid = hex of first 8 bytes of SHA-256(raw 32-byte public key). */
    fun kidOf(pubB64: String): String = kidOfRaw(unb64u(pubB64))

    /** Device fingerprint = lowercase hex SHA-256 of the raw Ed25519 SIGN public key (64 hex chars). */
    fun fingerprintOf(signPubB64: String): String =
        MessageDigest.getInstance("SHA-256").digest(unb64u(signPubB64)).joinToString("") { "%02x".format(it) }

    /** Display form: 16 groups of 4 hex separated by single spaces. */
    fun formatFingerprint(fp: String): String = fp.lowercase().chunked(4).joinToString(" ")

    fun randomBytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    fun genEd25519(): KeyPair25519 {
        val k = Ed25519PrivateKeyParameters(rnd)
        return KeyPair25519(b64u(k.encoded), b64u(k.generatePublicKey().encoded))
    }

    fun genX25519(): KeyPair25519 {
        val k = X25519PrivateKeyParameters(rnd)
        return KeyPair25519(b64u(k.encoded), b64u(k.generatePublicKey().encoded))
    }

    fun edPubFromPriv(priv: String): String = b64u(Ed25519PrivateKeyParameters(unb64u(priv), 0).generatePublicKey().encoded)
    fun xPubFromPriv(priv: String): String = b64u(X25519PrivateKeyParameters(unb64u(priv), 0).generatePublicKey().encoded)

    fun sign(edPriv: String, bytes: ByteArray): String {
        val s = Ed25519Signer()
        s.init(true, Ed25519PrivateKeyParameters(unb64u(edPriv), 0))
        s.update(bytes, 0, bytes.size)
        return b64u(s.generateSignature())
    }

    fun verify(edPub: String, bytes: ByteArray, sig: String): Boolean = try {
        val raw = unb64u(edPub)
        val sigRaw = unb64u(sig)
        if (raw.size != 32 || sigRaw.size != 64) false else {
            val v = Ed25519Signer()
            v.init(false, Ed25519PublicKeyParameters(raw, 0))
            v.update(bytes, 0, bytes.size)
            v.verifySignature(sigRaw)
        }
    } catch (e: Exception) { false }

    private fun gcmEnc(key: ByteArray, iv: ByteArray, pt: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(AAD)
        return c.doFinal(pt) // ct || tag16
    }

    private fun gcmDec(key: ByteArray, iv: ByteArray, ctTag: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(AAD)
        return c.doFinal(ctTag)
    }

    private fun x25519(privRaw: ByteArray, pubRaw: ByteArray): ByteArray {
        val a = X25519Agreement()
        a.init(X25519PrivateKeyParameters(privRaw, 0))
        val out = ByteArray(a.agreementSize)
        a.calculateAgreement(X25519PublicKeyParameters(pubRaw, 0), out, 0) // throws on all-zero secret
        return out
    }

    private fun kek(shared: ByteArray, epkRaw: ByteArray, rcptRaw: ByteArray): ByteArray {
        val g = HKDFBytesGenerator(SHA256Digest())
        g.init(HKDFParameters(shared, epkRaw + rcptRaw, WRAP_INFO))
        return ByteArray(32).also { g.generateBytes(it, 0, 32) }
    }

    /** Deterministic inputs for tests only (mirrors opts.fixed of crypto2.mjs). */
    class Fixed(val k: ByteArray? = null, val iv: ByteArray? = null, val eph: List<KeyPair25519> = emptyList(), val riv: List<ByteArray> = emptyList())

    /**
     * Encrypt [obj] to every X25519 recipient pub (deduplicated, order kept) and sign with [signer] (Ed25519).
     * Wire: "E2." + b64u(JSON body) + "." + b64u(sig over ASCII of the part before the last dot).
     */
    fun seal(obj: JsonObject, signer: KeyPair25519, recipients: List<String>, fixed: Fixed? = null): String {
        val k = fixed?.k ?: randomBytes(32)
        val iv = fixed?.iv ?: randomBytes(12)
        val ct = gcmEnc(k, iv, obj.toString().toByteArray(Charsets.UTF_8))
        val rcpt = buildJsonArray {
            recipients.distinct().forEachIndexed { i, r ->
                val e = fixed?.eph?.getOrNull(i) ?: genX25519()
                val rRaw = unb64u(r)
                val eRaw = unb64u(e.pub)
                val s = x25519(unb64u(e.priv), rRaw)
                val riv = fixed?.riv?.getOrNull(i) ?: randomBytes(12)
                val wk = gcmEnc(kek(s, eRaw, rRaw), riv, k)
                add(buildJsonObject { put("kid", kidOfRaw(rRaw)); put("epk", e.pub); put("iv", b64u(riv)); put("wk", b64u(wk)) })
            }
        }
        val body = buildJsonObject {
            put("v", 2); put("kid", kidOf(signer.pub)); put("iv", b64u(iv)); put("ct", b64u(ct)); put("rcpt", rcpt)
        }
        val head = SEALED + b64u(body.toString().toByteArray(Charsets.UTF_8))
        return head + "." + sign(signer.priv, head.toByteArray(Charsets.US_ASCII))
    }

    private class Parsed(val head: String, val sig: String, val body: JsonObject)

    private fun parse(wire: String): Parsed? {
        if (!wire.startsWith(SEALED)) return null
        val last = wire.lastIndexOf('.')
        if (last <= 3) return null
        val head = wire.substring(0, last)
        val sig = wire.substring(last + 1)
        return try {
            Parsed(head, sig, json.parseToJsonElement(String(unb64u(head.substring(3)), Charsets.UTF_8)).jsonObject)
        } catch (e: Exception) { null }
    }

    private fun JsonObject.s(k: String): String? = try { this[k]?.jsonPrimitive?.contentOrNull } catch (e: Exception) { null }

    /** Signer kid claimed by a sealed message, without verifying anything (for logging/routing only). */
    fun claimedKid(wire: String): String? = parse(wire.trim())?.body?.s("kid")

    /**
     * Open: look up the signer by kid in [trusted] (kid -> Ed25519 pub), verify the signature FIRST,
     * then find my recipient entry by the kid of [me].pub (X25519) and decrypt.
     */
    fun open(wire: String, trusted: Map<String, String>, me: KeyPair25519): OpenResult {
        val p = parse(wire.trim()) ?: return OpenResult.Fail("format")
        val body = p.body
        val v = try { body["v"]?.jsonPrimitive?.intOrNull } catch (e: Exception) { null }
        if (v != 2) return OpenResult.Fail("version")
        val kid = body.s("kid") ?: return OpenResult.Fail("untrusted-signer")
        val signerPub = trusted[kid] ?: return OpenResult.Fail("untrusted-signer")
        val kidOk = try { kidOf(signerPub) == kid } catch (e: Exception) { false }
        if (!kidOk) return OpenResult.Fail("kid-mismatch")
        if (!verify(signerPub, p.head.toByteArray(Charsets.US_ASCII), p.sig)) return OpenResult.Fail("bad-signature")
        val myKid = kidOf(me.pub)
        val rcpt = (body["rcpt"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val r = rcpt.firstOrNull { it.s("kid") == myKid } ?: return OpenResult.Fail("not-recipient")
        return try {
            val epk = unb64u(r.s("epk")!!)
            val s = x25519(unb64u(me.priv), epk)
            val k = gcmDec(kek(s, epk, unb64u(me.pub)), unb64u(r.s("iv")!!), unb64u(r.s("wk")!!))
            val pt = gcmDec(k, unb64u(body.s("iv")!!), unb64u(body.s("ct")!!))
            OpenResult.Ok(json.parseToJsonElement(String(pt, Charsets.UTF_8)).jsonObject, kid)
        } catch (e: Exception) { OpenResult.Fail("decrypt") }
    }

    /** Self-signed plain message: "S2." + b64u(JSON) + "." + b64u(sig by the key in obj.sign). */
    fun selfSigned(obj: JsonObject, signer: KeyPair25519): String {
        val head = SELF + b64u(obj.toString().toByteArray(Charsets.UTF_8))
        return head + "." + sign(signer.priv, head.toByteArray(Charsets.US_ASCII))
    }

    /** Verify a self-signed message with the `sign` key it carries; null when invalid. */
    fun openSelfSigned(wire: String): JsonObject? {
        val w = wire.trim()
        if (!w.startsWith(SELF)) return null
        val last = w.lastIndexOf('.')
        if (last <= 3) return null
        val head = w.substring(0, last)
        val sig = w.substring(last + 1)
        return try {
            val obj = json.parseToJsonElement(String(unb64u(head.substring(3)), Charsets.UTF_8)).jsonObject
            val signPub = obj.s("sign") ?: return null
            if (!verify(signPub, head.toByteArray(Charsets.US_ASCII), sig)) null else obj
        } catch (e: Exception) { null }
    }
}

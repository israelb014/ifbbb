package com.ibfix.ifbbb.engine

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.ibfix.ifbbb.data.Repo
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The phone's own identity (SPEC Security v2 "device"): Ed25519 signing + X25519 encryption. */
class DeviceIdentity(val sign: KeyPair25519, val enc: KeyPair25519) {
    val kid: String get() = Crypto2.kidOf(sign.pub)
    /** Lowercase hex SHA-256 of the raw sign public key (what the owner gives the "reset-pairing" workflow). */
    val fingerprint: String get() = Crypto2.fingerprintOf(sign.pub)
    override fun toString() = "DeviceIdentity(kid=$kid)"
}

/**
 * Generates the device keys on first launch with BouncyCastle (Curve25519 is not in AndroidKeyStore below API 33)
 * and stores them wrapped with a non-exportable AES-256-GCM key from AndroidKeyStore (alias "ifbbb_wrap").
 * Private keys are never logged or exported; the unwrapped copy lives only in memory.
 */
class DeviceKeys(private val repo: Repo) {
    private val mutex = Mutex()
    @Volatile private var cached: DeviceIdentity? = null

    fun cachedOrNull(): DeviceIdentity? = cached

    /** This phone's device-key fingerprint (64 lowercase hex). */
    suspend fun fingerprint(): String = get().fingerprint

    suspend fun get(): DeviceIdentity = cached ?: mutex.withLock {
        cached ?: (load() ?: create()).also { cached = it }
    }

    private suspend fun load(): DeviceIdentity? {
        val wrapped = repo.kv(KV_KEY)?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val parts = wrapped.split('.')
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, wrapKey(create = false) ?: return null, GCMParameterSpec(128, Crypto2.unb64u(parts[0])))
            val o = kotlinx.serialization.json.Json.parseToJsonElement(String(c.doFinal(Crypto2.unb64u(parts[1])), Charsets.UTF_8)).jsonObject
            val ss = o["ss"]!!.jsonPrimitive.content
            val es = o["es"]!!.jsonPrimitive.content
            // Derive the pubs from the privates so a damaged record cannot pair a wrong public key.
            DeviceIdentity(KeyPair25519(ss, Crypto2.edPubFromPriv(ss)), KeyPair25519(es, Crypto2.xPubFromPriv(es)))
        } catch (e: Exception) {
            // Keystore key gone (restored backup / new phone) or corrupted record: a new identity is created;
            // the repo owner then re-pairs it with the "reset-pairing" workflow and its fingerprint.
            Log.w("ifbbb", "device keys unreadable, creating new identity (${e.javaClass.simpleName})")
            null
        }
    }

    private suspend fun create(): DeviceIdentity {
        val id = DeviceIdentity(Crypto2.genEd25519(), Crypto2.genX25519())
        val plain = buildJsonObject { put("ss", id.sign.priv); put("es", id.enc.priv) }.toString()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey(create = true)!!)
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        repo.kv(KV_KEY, Crypto2.b64u(c.iv) + "." + Crypto2.b64u(ct))
        repo.kv(KV_PUB, buildJsonObject { put("sign", id.sign.pub); put("enc", id.enc.pub) }.toString())
        // New identity: never registered yet.
        repo.kv("reg_status", "")
        return id
    }

    private fun wrapKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        const val ALIAS = "ifbbb_wrap"
        private const val KV_KEY = "device_keys_wrapped"
        private const val KV_PUB = "device_keys_pub"
    }
}

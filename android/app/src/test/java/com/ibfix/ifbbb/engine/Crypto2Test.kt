package com.ibfix.ifbbb.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Crypto2Test {
    private fun trustMap(names: List<String>) = names.associate { Vectors.kid(it) to Vectors.key(it).pub }

    @Test fun kidsMatchVectors() {
        val kids = Vectors.root["kids"]!!.jsonObject
        assertTrue(kids.isNotEmpty())
        for ((name, kid) in kids) {
            assertEquals(name, kid.jsonPrimitive.content, Crypto2.kidOf(Vectors.key(name).pub))
        }
    }

    @Test fun fingerprintMatchesVectors() {
        val fps = Vectors.root["fingerprints"]!!.jsonObject.filterKeys { !it.startsWith("_") }
        assertTrue(fps.isNotEmpty())
        for ((name, fp) in fps) {
            val got = Crypto2.fingerprintOf(Vectors.key(name).pub)
            assertEquals(name, fp.jsonPrimitive.content, got)
            assertTrue(got.matches(Regex("^[0-9a-f]{64}$")))
        }
        assertEquals(Vectors.root["fingerprints"]!!.jsonObject["deviceSign"]!!.jsonPrimitive.content,
            DeviceIdentity(Vectors.key("deviceSign"), Vectors.key("deviceEnc")).fingerprint)
    }

    @Test fun fingerprintFormatting() {
        val fp = Vectors.root["fingerprints"]!!.jsonObject["deviceSign"]!!.jsonPrimitive.content
        val shown = Crypto2.formatFingerprint(fp)
        val groups = shown.split(' ')
        assertEquals(16, groups.size)
        assertTrue(groups.all { it.length == 4 && it.matches(Regex("^[0-9a-f]{4}$")) })
        assertEquals(64 + 15, shown.length)
        assertEquals(fp, shown.replace(" ", ""))
        assertEquals("aeab dd1f d5ed 9cca", shown.substring(0, 19))
        assertEquals(shown, Crypto2.formatFingerprint(fp.uppercase()))
    }

    @Test fun publicKeysDeriveFromPrivate() {
        for (n in listOf("cloudSign", "deviceSign", "webSign", "attackerSign")) assertEquals(Vectors.key(n).pub, Crypto2.edPubFromPriv(Vectors.key(n).priv))
        for (n in listOf("cloudEnc", "deviceEnc", "webEnc", "attackerEnc")) assertEquals(Vectors.key(n).pub, Crypto2.xPubFromPriv(Vectors.key(n).priv))
    }

    /** Every vector in shared/testvectors/v2.json. */
    @Test fun allSharedVectors() {
        var count = 0
        for ((name, el) in Vectors.vectors) {
            val v = el.jsonObject
            val wire = v["wire"]!!.jsonPrimitive.content
            val expect = v["expect"]!!.jsonPrimitive.content
            if (wire.startsWith("S2.")) {
                val o = Crypto2.openSelfSigned(wire)
                if (expect == "ok") {
                    assertNotNull(name, o)
                    (v["plaintext"] as? JsonObject)?.let { assertEquals(name, it, o) }
                } else assertNull(name, o)
            } else {
                val trust = trustMap(v["trust"]!!.jsonArray.map { it.jsonPrimitive.content })
                val me = Vectors.key(v["openAs"]!!.jsonPrimitive.content)
                val r = Crypto2.open(wire, trust, me)
                if (expect == "ok") {
                    assertTrue("$name: $r", r is OpenResult.Ok)
                    assertEquals(name, v["plaintext"]!!.jsonObject, (r as OpenResult.Ok).obj)
                } else {
                    assertEquals(name, OpenResult.Fail(expect), r)
                }
            }
            count++
        }
        assertTrue("vectors found", count >= 9)
    }

    @Test fun selfSignedVectorTamperRejected() {
        val w = Vectors.wire("register_self_signed")
        assertNotNull(Crypto2.openSelfSigned(w))
        val i = w.length / 2
        val bad = w.substring(0, i) + (if (w[i] == 'A') 'B' else 'A') + w.substring(i + 1)
        assertNull(Crypto2.openSelfSigned(bad))
        assertNull(Crypto2.openSelfSigned("hello"))
    }

    @Test fun roundTripMultipleRecipients() {
        val signer = Crypto2.genEd25519()
        val rs = List(4) { Crypto2.genX25519() }
        val obj = buildJsonObject { put("type", "history"); put("id", "x1"); put("ts", 1L); put("text", "שלום עולם / \"quoted\"") }
        val wire = Crypto2.seal(obj, signer, rs.map { it.pub } + rs[0].pub) // duplicate deduped
        assertTrue(wire.startsWith("E2."))
        assertTrue(!wire.contains('=') && !wire.contains('+') && !wire.contains('/'))
        val trust = mapOf(Crypto2.kidOf(signer.pub) to signer.pub)
        for (r in rs) assertEquals(OpenResult.Ok(obj, Crypto2.kidOf(signer.pub)), Crypto2.open(wire, trust, r))
        assertEquals(OpenResult.Fail("not-recipient"), Crypto2.open(wire, trust, Crypto2.genX25519()))
        assertEquals(OpenResult.Fail("untrusted-signer"), Crypto2.open(wire, emptyMap(), rs[0]))
        assertNotEquals(wire, Crypto2.seal(obj, signer, rs.map { it.pub })) // random K / iv / ephemerals
        // body format: exactly as the reference (v, kid, iv, ct, rcpt[kid, epk, iv, wk]), rcpt deduped
        val body = kotlinx.serialization.json.Json.parseToJsonElement(
            String(Crypto2.unb64u(wire.substring(3, wire.lastIndexOf('.'))))).jsonObject
        assertEquals(listOf("v", "kid", "iv", "ct", "rcpt"), body.keys.toList())
        assertEquals(4, body["rcpt"]!!.jsonArray.size)
        assertEquals(listOf("kid", "epk", "iv", "wk"), body["rcpt"]!!.jsonArray[0].jsonObject.keys.toList())
        assertEquals(12, Crypto2.unb64u(body["iv"]!!.jsonPrimitive.content).size)
    }

    /** Kotlin-produced messages with the vector keys open exactly like the Node vectors (same format, same keys). */
    @Test fun kotlinSealedOpensWithVectorKeys() {
        val plain = Vectors.vectors["fire_valid"]!!.jsonObject["plaintext"]!!.jsonObject
        val wire = Crypto2.seal(plain, Vectors.key("cloudSign"), listOf(Vectors.key("deviceEnc").pub, Vectors.key("webEnc").pub))
        val trust = trustMap(listOf("cloudSign"))
        assertEquals(OpenResult.Ok(plain, Vectors.kid("cloudSign")), Crypto2.open(wire, trust, Vectors.key("deviceEnc")))
        assertEquals(OpenResult.Ok(plain, Vectors.kid("cloudSign")), Crypto2.open(wire, trust, Vectors.key("webEnc")))
        assertEquals(OpenResult.Fail("not-recipient"), Crypto2.open(wire, trust, Vectors.key("attackerEnc")))
        // Same body structure as the Node vector
        fun keys(w: String) = kotlinx.serialization.json.Json.parseToJsonElement(String(Crypto2.unb64u(w.substring(3, w.lastIndexOf('.'))))).jsonObject.keys
        assertEquals(keys(Vectors.wire("fire_valid")), keys(wire))

        val reg = buildJsonObject {
            put("type", "register"); put("id", "r"); put("ts", 1L); put("sign", Vectors.key("deviceSign").pub); put("enc", Vectors.key("deviceEnc").pub)
        }
        val s2 = Crypto2.selfSigned(reg, Vectors.key("deviceSign"))
        assertEquals(reg, Crypto2.openSelfSigned(s2))
        // signed by a key other than the one it carries → rejected
        assertNull(Crypto2.openSelfSigned(Crypto2.selfSigned(reg, Vectors.key("attackerSign"))))
    }

    @Test fun deterministicSealIsStable() {
        val fixed = Crypto2.Fixed(k = ByteArray(32) { it.toByte() }, iv = ByteArray(12) { 1 },
            eph = listOf(Vectors.key("attackerEnc")), riv = listOf(ByteArray(12) { 2 }))
        val obj = buildJsonObject { put("a", 1) }
        val a = Crypto2.seal(obj, Vectors.key("deviceSign"), listOf(Vectors.key("cloudEnc").pub), fixed)
        val b = Crypto2.seal(obj, Vectors.key("deviceSign"), listOf(Vectors.key("cloudEnc").pub), fixed)
        assertEquals(a, b) // Ed25519 is deterministic too
        val r = Crypto2.open(a, trustMap(listOf("deviceSign")), Vectors.key("cloudEnc"))
        if (r !is OpenResult.Ok) fail("$r")
    }
}

package com.ibfix.ifbbb.engine

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class EventGateTest {
    private val cloud = Vectors.key("cloudSign")
    private val device = Vectors.key("deviceEnc")
    private val deviceSign = Vectors.key("deviceSign")
    private val web = Vectors.key("webSign")
    private val webEnc = Vectors.key("webEnc")
    private val attacker = Vectors.key("attackerSign")
    private val now = Vectors.now

    private fun trusted(webs: List<String> = listOf(web.pub)) = TrustedSigners(cloud.pub, webs)

    private fun fire(ts: Long = now, id: String = UUID.randomUUID().toString()) = buildJsonObject {
        put("type", "fire"); put("id", id); put("ts", ts); put("ruleId", "r1"); put("ruleName", "בדיקה")
        put("trigger", "cloud_schedule"); put("ingredients", buildJsonObject { put("time", "08:00") })
        put("actions", buildJsonArray { add(buildJsonObject { put("type", "notify") }) })
    }

    private fun button(ts: Long = now, id: String = UUID.randomUUID().toString()) = buildJsonObject {
        put("type", "button"); put("id", id); put("ts", ts); put("ruleId", "b1"); put("from", "web")
    }

    private fun sealed(obj: JsonObject, signer: KeyPair25519) = Crypto2.seal(obj, signer, listOf(device.pub, webEnc.pub))

    private fun accept(wire: String, t: TrustedSigners = trusted(), seen: SeenStore = MemorySeenStore(), at: Long = now) =
        runBlocking { EventGate.accept(wire, t, device, seen, at) }

    private fun reason(r: GateResult) = (r as? GateResult.Rejected)?.reason

    @Test fun validCloudFireAccepted() {
        val r = accept(sealed(fire(), cloud))
        assertTrue("$r", r is GateResult.Accepted)
        assertEquals("fire", (r as GateResult.Accepted).type)
        // and the Node-produced vector (its ts == vectors.now)
        val v = accept(Vectors.wire("fire_valid"))
        assertTrue("$v", v is GateResult.Accepted)
    }

    @Test fun forgedEventRejected() {
        // attacker-signed with its own kid
        assertEquals("untrusted-signer", reason(accept(sealed(fire(), attacker))))
        assertEquals("untrusted-signer", reason(accept(Vectors.wire("fire_untrusted_signer"))))
        // kid spoofed as the cloud's, signed by the attacker
        assertEquals("bad-signature", reason(accept(Vectors.wire("fire_forged_kid"))))
        // tampered
        assertEquals("bad-signature", reason(accept(Vectors.wire("fire_tampered"))))
        val w = sealed(fire(), cloud)
        val i = w.lastIndexOf('.') - 10
        val tampered = w.substring(0, i) + (if (w[i] == 'A') 'B' else 'A') + w.substring(i + 1)
        assertTrue(reason(accept(tampered)) in setOf("bad-signature", "format"))
        // fire signed by a web (valid web, wrong role) and by the device itself
        assertEquals("wrong-signer", reason(accept(sealed(fire(), web))))
        assertEquals("untrusted-signer", reason(accept(sealed(fire(), deviceSign))))
        // button signed by the cloud is not a web
        assertEquals("wrong-signer", reason(accept(sealed(button(), cloud))))
        // sealed to someone else
        assertEquals("not-recipient", reason(accept(Crypto2.seal(fire(), cloud, listOf(Vectors.key("attackerEnc").pub)))))
    }

    @Test fun staleEventRejected() {
        assertEquals("stale", reason(accept(sealed(fire(ts = now - 31 * 60_000L), cloud))))
        assertEquals("stale", reason(accept(sealed(button(ts = now - 31 * 60_000L), web))))
        assertTrue(accept(sealed(fire(ts = now - 29 * 60_000L), cloud)) is GateResult.Accepted)
        // future skew: 2 min allowed, 3 min not
        assertTrue(accept(sealed(fire(ts = now + 60_000L), cloud)) is GateResult.Accepted)
        assertEquals("future", reason(accept(sealed(fire(ts = now + 3 * 60_000L), cloud))))
    }

    @Test fun replayedEventRejected() {
        val seen = MemorySeenStore()
        val w = sealed(fire(), cloud)
        assertTrue(accept(w, seen = seen) is GateResult.Accepted)
        assertEquals("replay", reason(accept(w, seen = seen)))
        // same id, re-sealed (new wire) is still a replay
        val id = UUID.randomUUID().toString()
        assertTrue(accept(sealed(button(id = id), web), seen = seen) is GateResult.Accepted)
        assertEquals("replay", reason(accept(sealed(button(id = id), web), seen = seen, at = now + 60_000L)))
    }

    @Test fun seenStoreKeepsEntriesAtLeast24h() {
        val seen = MemorySeenStore(max = 10)
        runBlocking {
            seen.add("a", now)
            seen.add("b", now + 23 * 3600_000L)
            assertTrue(seen.contains("a"))
            seen.add("c", now + 27 * 3600_000L)
            assertTrue(!seen.contains("a"))
            assertTrue(seen.contains("b"))
            repeat(20) { seen.add("x$it", now + 27 * 3600_000L) }
            assertEquals(10, seen.map.size)
        }
    }

    @Test fun buttonFromRevokedWebRejected() {
        // revoked webs are simply not in the active list
        val r = accept(sealed(button(), web), t = trusted(webs = emptyList()))
        assertEquals("untrusted-signer", reason(r))
        val other = Crypto2.genEd25519()
        assertEquals("untrusted-signer", reason(accept(sealed(button(), web), t = trusted(webs = listOf(other.pub)))))
    }

    @Test fun buttonFromActiveWebAccepted() {
        val r = accept(sealed(button(), web))
        assertTrue("$r", r is GateResult.Accepted)
        assertEquals("button", (r as GateResult.Accepted).type)
        assertEquals(Vectors.kid("webSign"), r.signerKid)
    }

    @Test fun historyIsNeverAnAction() {
        val h = buildJsonObject { put("type", "history"); put("id", "h1"); put("ts", now) }
        assertEquals("not-action", reason(accept(sealed(h, cloud))))
        assertEquals("not-action", reason(accept(sealed(h, web))))
    }

    @Test fun plainPushNeverExecutes() {
        val plain = listOf(
            "hello", "", "{\"type\":\"fire\",\"id\":\"1\",\"ts\":$now,\"actions\":[{\"type\":\"notify\"}]}",
            "E1.1Y6tdO3ZrJMRdNB7YyQnzQjmxRNfcon90hiKJ7W2i5Qgrwk", "e2.abc", " fire ",
        )
        for (p in plain) {
            assertEquals(p, MessageClass.DISPLAY_ONLY, EventGate.classify(p))
            assertEquals(p, "display-only", reason(accept(p)))
        }
        assertEquals(MessageClass.SEALED, EventGate.classify(Vectors.wire("fire_valid")))
        assertEquals(MessageClass.SELF_SIGNED, EventGate.classify(Vectors.wire("register_self_signed")))
        // S2 (self-signed) is never an action either
        assertEquals("display-only", reason(accept(Vectors.wire("register_self_signed"))))
    }

    private fun rules(ts: Long = now) = buildJsonObject {
        put("v", 2); put("type", "rules"); put("id", UUID.randomUUID().toString()); put("ts", ts); put("from", "web")
        put("rules", buildJsonArray { }); put("buttons", buildJsonArray { })
    }

    @Test fun unsignedRulesNotAdopted() {
        val active = listOf(web.pub)
        // plain JSON, self-signed, device-signed, attacker-signed, cloud-signed: never adopted
        assertNull(EventGate.openRules(rules().toString(), active, device))
        val s2 = Crypto2.selfSigned(buildJsonObject {
            put("v", 2); put("type", "rules"); put("id", "x"); put("ts", now); put("sign", attacker.pub)
        }, attacker)
        assertNull(EventGate.openRules(s2, active, device))
        assertNull(EventGate.openRules(sealed(rules(), deviceSign), active, device))
        assertNull(EventGate.openRules(sealed(rules(), attacker), active, device))
        assertNull(EventGate.openRules(sealed(rules(), cloud), active, device))
        assertNull(EventGate.openRules(Vectors.wire("rules_by_device"), active, device))
        // signed by a web that was revoked
        assertNull(EventGate.openRules(sealed(rules(), web), emptyList(), device))
        // non-rules type from an active web
        assertNull(EventGate.openRules(sealed(fire(), web), active, device))
        // active web: adopted
        assertNotNull(EventGate.openRules(sealed(rules(), web), active, device))
    }
}

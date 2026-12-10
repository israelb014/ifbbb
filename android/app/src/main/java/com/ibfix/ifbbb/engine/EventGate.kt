package com.ibfix.ifbbb.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Persisted set of accepted event ids (replay protection). Entries must be kept >= 24 h. */
interface SeenStore {
    /** true if [id] was already recorded. */
    suspend fun contains(id: String): Boolean
    /** Record [id] as seen at [now]. */
    suspend fun add(id: String, now: Long)
}

/** In-memory store with the same retention rules as the persisted one (tests, fallback). */
class MemorySeenStore(private val max: Int = EventGate.SEEN_MAX) : SeenStore {
    val map = LinkedHashMap<String, Long>()
    override suspend fun contains(id: String) = synchronized(map) { id in map }
    override suspend fun add(id: String, now: Long) = synchronized(map) {
        map[id] = now
        EventGate.prune(map, now, max)
    }
}

/** Who may sign what: the cloud signing key, and the Ed25519 sign keys of the ACTIVE (not revoked) webs. */
data class TrustedSigners(val cloudSign: String, val activeWebSigns: List<String>) {
    val cloudKid: String = Crypto2.kidOf(cloudSign)
    val webKids: Map<String, String> = activeWebSigns.associateBy { Crypto2.kidOf(it) }
    val all: Map<String, String> = webKids + (cloudKid to cloudSign)
}

enum class MessageClass { SEALED, SELF_SIGNED, DISPLAY_ONLY }

sealed class GateResult {
    data class Accepted(val type: String, val obj: JsonObject, val signerKid: String) : GateResult()
    data class Rejected(val reason: String) : GateResult()
}

/**
 * The ONLY door from the network to action execution (SPEC Security v2 "Events topic messages").
 * fire → signer must be the cloud key; button → signer must be an active web;
 * |now − ts| ≤ 30 min (2 min future skew); id never seen before.
 */
object EventGate {
    const val MAX_AGE_MS = 30 * 60_000L
    const val MAX_FUTURE_MS = 2 * 60_000L
    const val SEEN_KEEP_MS = 26 * 3600_000L // >= 24 h
    const val SEEN_MAX = 5000

    /** How an incoming ntfy body is treated. Anything that is not E2/S2 is a readable push and never parsed for actions. */
    fun classify(body: String): MessageClass {
        val b = body.trim()
        return when {
            b.startsWith(Crypto2.SEALED) -> MessageClass.SEALED
            b.startsWith(Crypto2.SELF) -> MessageClass.SELF_SIGNED
            else -> MessageClass.DISPLAY_ONLY
        }
    }

    private fun JsonObject.s(k: String): String? = try { this[k]?.jsonPrimitive?.contentOrNull } catch (e: Exception) { null }
    private fun JsonObject.l(k: String): Long? = try { this[k]?.jsonPrimitive?.longOrNull } catch (e: Exception) { null }

    /** Validate an events-topic message that may lead to action execution. Marks the id seen only when accepted. */
    suspend fun accept(wire: String, trusted: TrustedSigners, me: KeyPair25519, seen: SeenStore, now: Long): GateResult {
        if (classify(wire) != MessageClass.SEALED) return GateResult.Rejected("display-only")
        val opened = when (val r = Crypto2.open(wire, trusted.all, me)) {
            is OpenResult.Fail -> return GateResult.Rejected(r.reason)
            is OpenResult.Ok -> r
        }
        val o = opened.obj
        val type = o.s("type") ?: return GateResult.Rejected("format")
        when (type) {
            "fire" -> if (opened.signerKid != trusted.cloudKid) return GateResult.Rejected("wrong-signer")
            "button" -> if (opened.signerKid !in trusted.webKids) return GateResult.Rejected("wrong-signer")
            else -> return GateResult.Rejected("not-action")
        }
        val ts = o.l("ts") ?: return GateResult.Rejected("format")
        if (now - ts > MAX_AGE_MS) return GateResult.Rejected("stale")
        if (ts - now > MAX_FUTURE_MS) return GateResult.Rejected("future")
        val id = o.s("id")?.takeIf { it.isNotBlank() } ?: return GateResult.Rejected("format")
        if (seen.contains(id)) return GateResult.Rejected("replay")
        seen.add(id, now)
        return GateResult.Accepted(type, o, opened.signerKid)
    }

    /**
     * Rules-topic `rules` message: adopt ONLY if sealed to us and signed by an ACTIVE web (SPEC: the phone adopts
     * sets signed by a web it registered itself). Returns the plaintext or null.
     */
    fun openRules(wire: String, activeWebSigns: List<String>, me: KeyPair25519): JsonObject? {
        if (classify(wire) != MessageClass.SEALED || activeWebSigns.isEmpty()) return null
        val trusted = activeWebSigns.associateBy { Crypto2.kidOf(it) }
        val r = Crypto2.open(wire, trusted, me) as? OpenResult.Ok ?: return null
        if (r.obj.s("type") != "rules" || r.obj.l("ts") == null) return null
        return r.obj
    }

    /** Drop entries older than [SEEN_KEEP_MS]; then, only if still over [max], the oldest ones. */
    fun prune(map: LinkedHashMap<String, Long>, now: Long, max: Int) {
        val it = map.entries.iterator()
        while (it.hasNext()) if (now - it.next().value > SEEN_KEEP_MS) it.remove()
        while (map.size > max) map.remove(map.keys.first())
    }
}

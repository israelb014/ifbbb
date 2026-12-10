package com.ibfix.ifbbb.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/** Mirrors the Rule JSON in SPEC.md. All param values are strings. */
@Serializable
data class Trigger(val type: String, val params: Map<String, String> = emptyMap())

@Serializable
data class Action(val type: String, val params: Map<String, String> = emptyMap())

@Serializable
data class Conditions(
    val hoursFrom: String? = null,
    val hoursTo: String? = null,
    val weekdays: List<Int>? = null, // 1 = Sunday .. 7 = Saturday
    val wifiSsid: String? = null,
    val batteryAbove: Int? = null,
    val cooldownMin: Int? = null,
)

@Serializable
data class Rule(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val enabled: Boolean = true,
    val trigger: Trigger,
    val conditions: Conditions = Conditions(),
    val actions: List<Action> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastRunAt: Long? = null,
    val runCount: Int = 0,
) {
    val isCloud: Boolean get() = Catalog.isCloudTrigger(trigger.type)
}

@Serializable
data class HistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val ts: Long = System.currentTimeMillis(),
    val ruleId: String = "",
    val ruleName: String = "",
    val device: String = "android",
    val trigger: String = "",
    val triggerLabel: String = "",
    val actions: List<String> = emptyList(),
    val ok: Boolean = true,
    val error: String? = null,
    val test: Boolean = false,
)

@Serializable
data class ExportFile(val app: String = "ifbbb", val v: Int = 1, val rules: List<Rule>)

@Serializable
data class ButtonRef(val id: String, val name: String)

@Serializable
data class RulesEnvelope(
    val v: Int = 2,
    val type: String = "rules",
    val id: String = UUID.randomUUID().toString(),
    val ts: Long,
    val from: String = "android",
    val rules: List<Rule>,
    val buttons: List<ButtonRef> = emptyList(),
)

/** A paired web/desktop (SPEC Security v2 `webs`). The phone keeps only the PUBLIC keys. */
@Serializable
data class WebEntry(
    val kid: String,          // kid of the web's Ed25519 sign key
    val sign: String,         // Ed25519 pub, base64url raw
    val enc: String,          // X25519 pub, base64url raw
    val name: String,
    val addedAt: Long,
    val revoked: Boolean = false,
)

val IfJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true; isLenient = true }

package com.ibfix.ifbbb

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.ibfix.ifbbb.data.HistoryEntry
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.flow.StateFlow

/** Status of one permission/special access, for the "הרשאות" screen and onboarding. */
data class PermStatus(
    val id: String,            // ids from catalog permissionLabels (+ "battery_optimization", "samsung_never_sleeping", "exact_alarms", "install_packages")
    val label: String,         // Hebrew name
    val why: String,           // one Hebrew sentence
    val granted: Boolean,
    val required: Boolean,     // needed by at least one saved rule (or always-needed)
)

data class UpdateInfo(val version: String, val notes: String, val apkUrl: String)

data class CloudStatus(
    val configured: Boolean,   // BuildConfig topics + cloud public keys present
    val connected: Boolean,    // events stream currently connected
    val lastPublishAt: Long?,
    val lastEventAt: Long?,
    val registration: String = Registration.PENDING, // Registration.*: is this phone the device in cloud/device.pub
)

/** Values of [CloudStatus.registration]. */
object Registration {
    const val REGISTERED = "registered"
    const val PENDING = "pending"
    const val OTHER_DEVICE = "other_device"
}

/** A connected computer as shown in "חבר מכשיר". */
data class WebInfo(val kid: String, val name: String, val addedAt: Long, val revoked: Boolean)

/**
 * Contract between UI (ui/ package) and engine (engine/ package).
 * Implemented by engine.EngineServices; obtained via IfbbbApp.services.
 */
interface AppServices {
    // Rules
    suspend fun saveRule(rule: Rule)                 // persists, re-arms triggers, republishes cloud set if needed
    suspend fun deleteRule(id: String)
    suspend fun setEnabled(id: String, enabled: Boolean)
    suspend fun testRun(rule: Rule): HistoryEntry    // runs actions now with sample ingredients, ignores conditions, logs history with test=true
    suspend fun fireButton(ruleId: String, source: String) // "app" | "widget" | "tile" | "web"

    // Export / import (SAF uris)
    suspend fun exportRules(uri: Uri): Int
    suspend fun importRules(uri: Uri): Int

    // Permissions
    fun permissions(): List<PermStatus>
    /** Permissions needed by a rule that are not granted yet (ids). */
    fun missingFor(rule: Rule): List<String>
    /** Request/open settings for one permission id. Runtime ones use the activity's launcher. */
    fun requestPermission(activity: Activity, id: String)

    // Cloud / pairing (SPEC Security v2)
    val cloudStatus: StateFlow<CloudStatus>
    /** Creates a NEW web keypair, adds it to the connected list, publishes `webs`; returns "IFBBB2-..." or "" if not configured. */
    suspend fun createPairingCode(): String
    val webs: StateFlow<List<WebInfo>>
    suspend fun revokeWeb(kid: String)
    suspend fun republishCloud()
    /** kid of this phone's signing key (shown in "אפס זיווג"). */
    suspend fun deviceKid(): String
    /** Publishes `reset_request` (self-signed with the current device keys). */
    suspend fun requestPairingReset(): Boolean
    /** Publishes `reset_confirm` with the code from the GitHub workflow log. */
    suspend fun confirmPairingReset(code: String): Boolean
    /** Re-reads cloud/device.pub now; returns a Registration.* value. */
    suspend fun refreshRegistration(): String

    // Updates
    val update: StateFlow<UpdateInfo?>
    suspend fun checkUpdate(): UpdateInfo?
    fun installUpdate(activity: Activity, info: UpdateInfo)
    val updateProgress: StateFlow<Float?>           // null = idle, 0..1 downloading

    // Service
    fun ensureServiceRunning(context: Context)

    // Pickers (engine additions). Both hit PackageManager/Bluetooth: call off the main thread.
    /** Launchable apps as (label, packageName), sorted by label. */
    fun installedApps(): List<Pair<String, String>>
    /** Paired Bluetooth devices as (name, address); empty if BLUETOOTH_CONNECT is not granted. */
    fun pairedDevices(): List<Pair<String, String>>
    /** User confirmed they added ifbbb to Samsung "Never sleeping apps" (cannot be detected). */
    fun confirmSamsungNeverSleeping()
}

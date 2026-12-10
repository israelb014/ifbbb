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
    val configured: Boolean,   // BuildConfig key/topics present
    val connected: Boolean,    // events stream currently connected
    val lastPublishAt: Long?,
    val lastEventAt: Long?,
)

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

    // Cloud / pairing
    val cloudStatus: StateFlow<CloudStatus>
    fun pairingCode(): String                        // "IFBBB1-..." or "" if not configured
    suspend fun republishCloud()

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

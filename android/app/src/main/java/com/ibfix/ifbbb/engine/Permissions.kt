package com.ibfix.ifbbb.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.PermStatus
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Rule
import java.lang.ref.WeakReference

/** Step-by-step text for Samsung "Never sleeping apps". English menu names are separate elements. */
object SamsungGuide {
    /** Each inner list is one step; elements are rendered in order, English menu names on their own line. */
    val STEPS: List<List<String>> = listOf(
        listOf("פתח את", "Settings"),
        listOf("היכנס אל", "Battery"),
        listOf("בחר", "Background usage limits"),
        listOf("היכנס אל", "Never sleeping apps"),
        listOf("לחץ על", "+"),
        listOf("סמן את", "ifbbb", "ולחץ", "Add"),
    )
    /** Flat version: each element is either a Hebrew phrase or an English menu name. */
    val FLAT: List<String> get() = STEPS.flatten()
    const val PATH = "Settings > Battery > Background usage limits > Never sleeping apps > + > ifbbb"
}

object Perms {
    const val SAMSUNG = "samsung_never_sleeping"
    const val OVERLAY = "overlay"
    val isSamsung: Boolean get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** Actions that start an activity (benefit from "display over other apps"). */
    val ACTIVITY_ACTIONS = setOf("open_app", "open_url", "waze", "dialer", "whatsapp", "alarm", "timer", "calendar", "wifi_panel", "bluetooth_panel")

    private val extraLabels = mapOf(
        SAMSUNG to ("Samsung — אפליקציות שלא נרדמות לעולם" to "כדי שסמסונג לא תרדים את ifbbb ברקע"),
        OVERLAY to ("הצגה מעל אפליקציות אחרות" to "כדי לפתוח אפליקציות וקישורים ישירות כשהיישומון פועל ברקע"),
    )

    /** id -> runtime manifest permissions (empty = special access). */
    fun runtimeFor(id: String): List<String> = when (id) {
        "location_fine" -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        "location_background" -> listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        "bluetooth_connect" -> if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
        "receive_sms" -> listOf(Manifest.permission.RECEIVE_SMS)
        "send_sms" -> listOf(Manifest.permission.SEND_SMS)
        "phone_state" -> listOf(Manifest.permission.READ_PHONE_STATE)
        "call_log" -> listOf(Manifest.permission.READ_CALL_LOG)
        "post_notifications" -> if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        else -> emptyList()
    }

    private fun has(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun usageGranted(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return if (mode == AppOpsManager.MODE_DEFAULT) has(ctx, Manifest.permission.PACKAGE_USAGE_STATS) else mode == AppOpsManager.MODE_ALLOWED
    }

    fun granted(ctx: Context, id: String, samsungConfirmed: Boolean): Boolean = when (id) {
        "location_fine" -> has(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        "location_background" -> has(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        "bluetooth_connect" -> Build.VERSION.SDK_INT < 31 || has(ctx, Manifest.permission.BLUETOOTH_CONNECT)
        "notification_listener" -> NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
        "receive_sms" -> has(ctx, Manifest.permission.RECEIVE_SMS)
        "send_sms" -> has(ctx, Manifest.permission.SEND_SMS)
        "phone_state" -> has(ctx, Manifest.permission.READ_PHONE_STATE)
        "call_log" -> has(ctx, Manifest.permission.READ_CALL_LOG)
        "usage_stats" -> usageGranted(ctx)
        "post_notifications" -> Notif.canPost(ctx)
        "dnd_access" -> ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        "write_settings" -> Settings.System.canWrite(ctx)
        "exact_alarms" -> Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        "battery_optimization" -> ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        "install_packages" -> ctx.packageManager.canRequestPackageInstalls()
        SAMSUNG -> !isSamsung || samsungConfirmed
        OVERLAY -> Settings.canDrawOverlays(ctx)
        else -> true
    }

    /** Permission ids a rule needs (catalog + derived). */
    fun neededBy(rule: Rule): Set<String> {
        val s = linkedSetOf<String>()
        Catalog.trigger(rule.trigger.type)?.permissions?.let { s += it }
        rule.actions.forEach { a -> Catalog.action(a.type)?.permissions?.let { s += it } }
        if (rule.trigger.type == "time") s += "exact_alarms"
        if (!rule.conditions.wifiSsid.isNullOrBlank()) { s += "location_fine"; s += "location_background" }
        return s
    }

    fun all(ctx: Context, rules: List<Rule>, samsungConfirmed: Boolean): List<PermStatus> {
        val needed = rules.flatMap { neededBy(it) }.toMutableSet()
        needed += listOf("post_notifications", "battery_optimization", "install_packages")
        if (isSamsung) needed += SAMSUNG
        if (rules.any { r -> r.actions.any { it.type in ACTIVITY_ACTIONS } }) needed += OVERLAY
        val ids = Catalog.permissionLabels.keys.toList() + listOf(SAMSUNG, OVERLAY)
        return ids.map { id ->
            val (label, why) = extraLabels[id] ?: Catalog.permissionLabels[id].orEmpty().let { full ->
                val i = full.indexOf(" — ")
                if (i > 0) full.substring(0, i).trim() to full.substring(i + 3).trim() else full to ""
            }
            PermStatus(id, label, why, granted(ctx, id, samsungConfirmed), required = id in needed)
        }
    }

    // ---------- special-access screens ----------
    private fun tryStart(a: Activity, vararg intents: Intent): Boolean {
        for (i in intents) {
            try { a.startActivity(i); return true } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
        return false
    }

    fun appDetails(ctx: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    @SuppressLint("BatteryLife")
    fun openSpecial(a: Activity, id: String): Boolean {
        val pkgUri = Uri.parse("package:${a.packageName}")
        return when (id) {
            "battery_optimization" -> tryStart(a,
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails(a))
            "notification_listener" -> {
                val cn = ComponentName(a, NotifListener::class.java)
                val detail = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString()) else null
                tryStart(a, *listOfNotNull(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)).toTypedArray())
            }
            "dnd_access" -> tryStart(a, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            "write_settings" -> tryStart(a, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri), Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS))
            "usage_stats" -> tryStart(a, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, pkgUri), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            "exact_alarms" -> if (Build.VERSION.SDK_INT >= 31) tryStart(a, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri), appDetails(a)) else true
            "install_packages" -> tryStart(a, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
            OVERLAY -> tryStart(a, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri), Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            "post_notifications" -> tryStart(a, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName), appDetails(a))
            SAMSUNG -> tryStart(a,
                Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
                Intent("com.samsung.android.sm.ACTION_BATTERY"),
                appDetails(a))
            else -> tryStart(a, appDetails(a))
        }
    }
}

/**
 * Runtime-permission helper. Call [register] from MainActivity.onCreate (before STARTED).
 * Usable both as `PermissionRequester.register(this)` and via an instance.
 */
class PermissionRequester {
    fun register(activity: ComponentActivity) = Companion.register(activity)
    fun request(id: String): Boolean = Companion.request(id)

    companion object {
        private var activityRef: WeakReference<ComponentActivity>? = null
        private var launcher: ActivityResultLauncher<Array<String>>? = null
        private var pendingId: String? = null

        fun register(activity: ComponentActivity) {
            activityRef = WeakReference(activity)
            launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
                val id = pendingId
                pendingId = null
                val a = activityRef?.get()
                // Chain: fine location granted -> continue with background location.
                if (id == "location_background" && res[Manifest.permission.ACCESS_FINE_LOCATION] == true && a != null) {
                    a.window?.decorView?.post { request("location_background") }
                } else if (a != null && id != null && res.isNotEmpty() && res.values.none { it }) {
                    // Permanently denied (no dialog shown): send the user to app settings.
                    val perms = res.keys
                    val noRationale = perms.none { ActivityCompat.shouldShowRequestPermissionRationale(a, it) }
                    val sp = a.getSharedPreferences("ifbbb_perm", Context.MODE_PRIVATE)
                    if (noRationale && perms.all { sp.getBoolean("asked_$it", false) && sp.getBoolean("denied_$it", false) }) {
                        runCatching { a.startActivity(Perms.appDetails(a)) }
                    }
                    sp.edit().apply { perms.forEach { putBoolean("denied_$it", true) } }.apply()
                }
                Engine.get()?.onPermissionsChanged()
            }
        }

        /** Returns true if something was shown (dialog or settings screen). */
        fun request(id: String): Boolean {
            val a = activityRef?.get() ?: return false
            return requestFrom(a, id)
        }

        fun requestFrom(a: Activity, id: String): Boolean {
            val runtime = Perms.runtimeFor(id)
            if (runtime.isEmpty()) return Perms.openSpecial(a, id)
            val l = launcher?.takeIf { activityRef?.get() === a }
            if (id == "location_background") {
                val fine = ContextCompat.checkSelfPermission(a, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (!fine) return launch(a, l, id, Perms.runtimeFor("location_fine"))
                // Android 11+: the system shows the "Allow all the time" settings page for this request.
            }
            return launch(a, l, id, runtime)
        }

        private fun launch(a: Activity, l: ActivityResultLauncher<Array<String>>?, id: String, perms: List<String>): Boolean {
            val sp = a.getSharedPreferences("ifbbb_perm", Context.MODE_PRIVATE)
            sp.edit().apply { perms.forEach { putBoolean("asked_$it", true) } }.apply()
            if (l != null) {
                pendingId = id
                return try { l.launch(perms.toTypedArray()); true } catch (e: Exception) { false }
            }
            // No registered launcher (activity not registered): fall back to the framework API.
            ActivityCompat.requestPermissions(a, perms.toTypedArray(), 4711)
            return true
        }
    }
}

package com.ibfix.ifbbb.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.IfbbbApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Small adapters between UI and engine. Everything here only uses the stable AppServices contract
 * or plain Android APIs, so the UI never blocks on engine additions.
 */
object EngineBridge {
    val services get() = IfbbbApp.instance.services
    val repo get() = IfbbbApp.instance.repo

    data class AppEntry(val label: String, val pkg: String, val icon: Drawable?)

    /** Launchable installed apps, sorted by label. Requires <queries> LAUNCHER intent in manifest on API 30+. */
    suspend fun installedApps(ctx: Context): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName, runCatching { it.loadIcon(pm) }.getOrNull()) }
            .sortedBy { it.label.lowercase() }
    }

    fun hasBtPermission(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Paired (bonded) Bluetooth devices: (name, address). Empty when permission missing / BT unavailable. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(ctx: Context): List<Pair<String, String>> {
        if (!hasBtPermission(ctx)) return emptyList()
        val bm = ctx.getSystemService(BluetoothManager::class.java) ?: return emptyList()
        return runCatching { bm.adapter?.bondedDevices?.map { (it.name ?: it.address) to it.address } ?: emptyList() }
            .getOrDefault(emptyList()).sortedBy { it.first }
    }

    /** Current Wi-Fi SSID if readable (needs location permission), else null. */
    @Suppress("DEPRECATION")
    fun currentSsid(ctx: Context): String? = runCatching {
        val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val s = wm?.connectionInfo?.ssid?.trim('"')
        s?.takeIf { it.isNotBlank() && it != "<unknown ssid>" && it != "0x" }
    }.getOrNull()

    fun request(activity: Activity, id: String) = runCatching { services.requestPermission(activity, id) }

    /** Samsung "Never sleeping apps" can't be detected; the user confirms. */
    suspend fun confirmSamsung() { runCatching { services.confirmSamsungNeverSleeping() }; repo.kv("samsung_confirmed", "1") }
    suspend fun samsungConfirmed(): Boolean = repo.kv("samsung_confirmed") == "1"
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

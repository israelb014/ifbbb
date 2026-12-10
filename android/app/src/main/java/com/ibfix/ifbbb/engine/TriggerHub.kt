package com.ibfix.ifbbb.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.data.Repo
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns all dynamic receivers/callbacks (registered while the foreground service runs).
 * Each event is turned into engine.dispatch(type) with a matcher that returns ingredients or null.
 */
class TriggerHub(
    private val ctx: Context,
    private val repo: Repo,
    private val scope: CoroutineScope,
    private val engine: EngineServices,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var currentSsid: String? = null; private set
    private var started = false

    private fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    // ---------------- broadcast receiver ----------------
    private var lastBattery = -1
    private var lastPlugged: Boolean? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> charging(true)
                Intent.ACTION_POWER_DISCONNECTED -> charging(false)
                Intent.ACTION_BATTERY_CHANGED -> battery(i)
                Intent.ACTION_SCREEN_ON -> { screen("on"); updateUsagePolling() }
                Intent.ACTION_SCREEN_OFF -> updateUsagePolling()
                Intent.ACTION_USER_PRESENT -> screen("unlocked")
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                    val on = i.getBooleanExtra("state", false)
                    engine.dispatch("airplane") { r -> if ((r.trigger.params["event"] ?: "on") == (if (on) "on" else "off")) emptyMap() else null }
                }
                AudioManager.ACTION_HEADSET_PLUG -> if (!isInitialStickyBroadcast) headphonesCheck()
                BluetoothDevice.ACTION_ACL_CONNECTED -> bt(i, true)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> bt(i, false)
            }
        }
    }

    private fun charging(on: Boolean) {
        val lvl = engine.runner.batteryLevel().toString()
        engine.dispatch("charging") { r ->
            if ((r.trigger.params["event"] ?: "started") == (if (on) "started" else "stopped")) mapOf("battery" to lvl) else null
        }
    }

    private fun battery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale
        val prev = lastBattery
        if (pct == prev) return
        lastBattery = pct
        scope.launch {
            val before = if (prev >= 0) prev else repo.kv("battery_last")?.toIntOrNull() ?: -1
            repo.kv("battery_last", pct.toString())
            if (before < 0 || before == pct) return@launch
            engine.dispatch("battery") { r ->
                val x = r.trigger.params["level"]?.trim()?.toDoubleOrNull()?.toInt() ?: 20
                val hit = if ((r.trigger.params["op"] ?: "below") == "below") before >= x && pct < x else before <= x && pct > x
                if (hit) mapOf("battery" to pct.toString()) else null
            }
        }
    }

    private fun screen(ev: String) {
        val t = TimeUtil.hm()
        engine.dispatch("screen") { r -> if ((r.trigger.params["event"] ?: "unlocked") == ev) mapOf("time" to t) else null }
    }

    @SuppressLint("MissingPermission")
    private fun bt(i: Intent, connected: Boolean) {
        val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        dev ?: return
        val addr = runCatching { dev.address }.getOrNull().orEmpty()
        val name = if (Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT)) runCatching { dev.name }.getOrNull().orEmpty() else ""
        engine.dispatch("bluetooth") { r ->
            val p = r.trigger.params
            if ((p["event"] ?: "connected") != (if (connected) "connected" else "disconnected")) return@dispatch null
            val wantAddr = p["device_addr"].orEmpty().trim()
            val wantName = p["device"].orEmpty().trim()
            val ok = when {
                wantAddr.isNotEmpty() -> wantAddr.equals(addr, true)
                wantName.isNotEmpty() -> wantName.equals(name, true)
                else -> true
            }
            if (ok) mapOf("device" to name.ifEmpty { wantName.ifEmpty { addr } }) else null
        }
    }

    // ---------------- headphones ----------------
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val headTypes = buildSet {
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES); add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP); add(AudioDeviceInfo.TYPE_USB_HEADSET)
        if (Build.VERSION.SDK_INT >= 31) { add(AudioDeviceInfo.TYPE_BLE_HEADSET); add(AudioDeviceInfo.TYPE_BLE_SPEAKER) }
    }
    private fun headphonesNow() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headTypes }
    private val audioCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = headphonesCheck()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = headphonesCheck()
    }
    private fun headphonesCheck() {
        val now = headphonesNow()
        val prev = lastPlugged
        lastPlugged = now
        if (prev == null || prev == now) return
        engine.dispatch("headphones") { r -> if ((r.trigger.params["event"] ?: "plugged") == (if (now) "plugged" else "unplugged")) emptyMap() else null }
    }

    // ---------------- wifi ----------------
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wifiNets = ConcurrentHashMap<Network, String>()
    private val wifiCb: ConnectivityManager.NetworkCallback =
        if (Build.VERSION.SDK_INT >= 31) object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = wifiCaps(n, caps)
            override fun onLost(n: Network) = wifiLost(n)
        } else object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = wifiCaps(n, caps)
            override fun onLost(n: Network) = wifiLost(n)
        }

    private fun wifiCaps(n: Network, caps: NetworkCapabilities) {
        val fromCaps = if (Build.VERSION.SDK_INT >= 29) (caps.transportInfo as? WifiInfo)?.ssid else null
        val ssid = Runner.cleanSsid(fromCaps) ?: run {
            @Suppress("DEPRECATION")
            Runner.cleanSsid(runCatching { ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo?.ssid }.getOrNull())
        } ?: return
        if (wifiNets[n] == ssid) return
        wifiNets[n] = ssid
        currentSsid = ssid
        scope.launch {
            val last = repo.kv("wifi_last").orEmpty()
            if (last == ssid) return@launch
            repo.kv("wifi_last", ssid)
            if (last.isNotEmpty()) wifiEvent(false, last)
            wifiEvent(true, ssid)
        }
    }

    private fun wifiLost(n: Network) {
        val ssid = wifiNets.remove(n) ?: return
        if (currentSsid == ssid) currentSsid = wifiNets.values.firstOrNull()
        scope.launch {
            delay(1500) // roaming between APs of the same SSID
            if (wifiNets.values.contains(ssid)) return@launch
            if (repo.kv("wifi_last") == ssid) repo.kv("wifi_last", "")
            wifiEvent(false, ssid)
        }
    }

    private fun wifiEvent(connected: Boolean, ssid: String) {
        engine.dispatch("wifi") { r ->
            val p = r.trigger.params
            if ((p["event"] ?: "connected") != (if (connected) "connected" else "disconnected")) return@dispatch null
            val want = p["ssid"].orEmpty().trim()
            if (want.isEmpty() || want.equals(ssid, true)) mapOf("ssid" to ssid) else null
        }
    }

    // ---------------- geofence ----------------
    private val lm = ctx.getSystemService(LocationManager::class.java)
    private var locOn = false
    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) = onLocation(l)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    @SuppressLint("MissingPermission")
    private fun setLocation(want: Boolean) {
        val can = has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)
        val on = want && can
        if (on == locOn) return
        try {
            if (on) {
                val providers = lm.allProviders
                if (LocationManager.PASSIVE_PROVIDER in providers)
                    lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 20_000L, 0f, locListener, Looper.getMainLooper())
                if (LocationManager.NETWORK_PROVIDER in providers)
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 90_000L, 30f, locListener, Looper.getMainLooper())
                if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers)
                    lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 90_000L, 30f, locListener, Looper.getMainLooper())
                if (LocationManager.NETWORK_PROVIDER !in providers && LocationManager.GPS_PROVIDER in providers && has(Manifest.permission.ACCESS_FINE_LOCATION))
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 180_000L, 50f, locListener, Looper.getMainLooper())
                listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER).forEach { pr ->
                    runCatching { lm.getLastKnownLocation(pr) }.getOrNull()?.takeIf { System.currentTimeMillis() - it.time < 10 * 60_000 }?.let(::onLocation)
                }
            } else lm.removeUpdates(locListener)
            locOn = on
        } catch (e: SecurityException) {
            locOn = false
        } catch (e: IllegalArgumentException) {
            locOn = false
        }
    }

    private fun onLocation(l: Location) {
        if (l.hasAccuracy() && l.accuracy > 1000f) return
        scope.launch {
            val acc = if (l.hasAccuracy()) l.accuracy else 100f
            for (r in repo.all().filter { it.enabled && it.trigger.type == "geofence" }) {
                val place = parsePlace(r.trigger.params["place"]) ?: continue
                val res = FloatArray(1)
                Location.distanceBetween(l.latitude, l.longitude, place.lat, place.lon, res)
                val d = res[0]
                val key = "geo_${r.id}_${place.hashCode()}"
                val prev = repo.kv(key)
                val inside = when {
                    d <= place.radius -> true
                    d > place.radius + maxOf(25f, minOf(acc, 150f)) -> false
                    else -> prev == "in" // hysteresis band: keep state
                }
                val now = if (inside) "in" else "out"
                if (prev == now) continue
                repo.kv(key, now)
                if (prev == null || prev.isEmpty()) continue // first fix only establishes state
                val ev = r.trigger.params["event"] ?: "exit"
                if ((ev == "enter" && inside) || (ev == "exit" && !inside)) {
                    engine.fireRule(r, mapOf("place" to place.label, "time" to TimeUtil.hm()))
                }
            }
        }
    }

    data class Place(val lat: Double, val lon: Double, val radius: Float, val label: String)

    // ---------------- app opened (usage stats polling) ----------------
    private var usageJob: Job? = null
    private var wantUsage = false
    private var lastFgPkg: String? = null

    private fun usageGranted(): Boolean = Perms.usageGranted(ctx)

    private fun updateUsagePolling() {
        val screenOn = ctx.getSystemService(PowerManager::class.java).isInteractive
        val run = wantUsage && screenOn && usageGranted()
        if (run && usageJob?.isActive != true) {
            usageJob = scope.launch {
                val usm = ctx.getSystemService(UsageStatsManager::class.java)
                var since = System.currentTimeMillis() - 5_000
                while (isActive) {
                    val now = System.currentTimeMillis()
                    try {
                        val ev = usm.queryEvents(since, now)
                        val e = UsageEvents.Event()
                        var newest: String? = null
                        while (ev.hasNextEvent()) {
                            ev.getNextEvent(e)
                            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) newest = e.packageName
                        }
                        since = now
                        if (newest != null && newest != lastFgPkg) {
                            lastFgPkg = newest
                            val pkg = newest
                            if (pkg != ctx.packageName) engine.dispatch("app_opened") { r ->
                                if (r.trigger.params["app"].orEmpty().trim() == pkg)
                                    mapOf("app" to r.trigger.params["app_label"].orEmpty().ifBlank { engine.appLabel(pkg) }) else null
                            }
                        }
                    } catch (_: SecurityException) { break } catch (_: Exception) {}
                    delay(3_000)
                }
            }
        } else if (!run) {
            usageJob?.cancel(); usageJob = null
        }
    }

    // ---------------- lifecycle ----------------
    fun start() {
        if (started) return
        started = true
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        ContextCompat.registerReceiver(ctx, receiver, f, ContextCompat.RECEIVER_EXPORTED)
        lastPlugged = runCatching { headphonesNow() }.getOrNull()
        audio.registerAudioDeviceCallback(audioCb, main)
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCb)
        } catch (e: Exception) { /* too many callbacks / no permission: wifi trigger unavailable */ }
        // Detect a disconnect that happened while we were not running.
        scope.launch {
            delay(6_000)
            val last = repo.kv("wifi_last").orEmpty()
            if (last.isNotEmpty() && wifiNets.isEmpty()) { repo.kv("wifi_last", ""); wifiEvent(false, last) }
        }
    }

    /** Re-evaluate which optional sources are needed (rules or permissions changed). */
    fun reconfigure(rules: List<Rule>) {
        main.post {
            if (!started) return@post
            val enabled = rules.filter { it.enabled }
            setLocation(enabled.any { it.trigger.type == "geofence" })
            wantUsage = enabled.any { it.trigger.type == "app_opened" }
            updateUsagePolling()
        }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { ctx.unregisterReceiver(receiver) }
        runCatching { audio.unregisterAudioDeviceCallback(audioCb) }
        runCatching { cm.unregisterNetworkCallback(wifiCb) }
        runCatching { lm.removeUpdates(locListener) }; locOn = false
        usageJob?.cancel()
    }

    companion object {
        fun parsePlace(s: String?): Place? {
            val parts = s.orEmpty().split(',')
            if (parts.size < 2) return null
            val lat = parts[0].trim().toDoubleOrNull() ?: return null
            val lon = parts[1].trim().toDoubleOrNull() ?: return null
            val rad = parts.getOrNull(2)?.trim()?.toFloatOrNull()?.takeIf { it > 0 } ?: 150f
            val label = parts.drop(3).joinToString(",").trim()
            return Place(lat, lon, rad.coerceAtLeast(50f), label)
        }
    }
}

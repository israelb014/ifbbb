package com.ibfix.ifbbb.engine

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.launch

/**
 * Persistent foreground service: owns dynamic trigger receivers (TriggerHub) and the ntfy events stream.
 * Type specialUse (plus location while geofence rules exist and background location is granted).
 */
class IfService : Service() {
    private var hub: TriggerHub? = null
    private var lastCount = -1
    private var lastType = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notif.ensureChannels(this)
        val e = Engine.get()
        goForeground(e?.rulesCache.orEmpty())
        if (e == null) { stopSelf(); return }
        e.service = this
        hub = TriggerHub(applicationContext, IfbbbRepo.of(), e.scope, e).also { h ->
            e.hub = h
            runCatching { h.start() }.onFailure { Log.w("ifbbb", "hub start", it) }
        }
        e.cloud.start()
        e.scope.launch {
            val all = IfbbbRepo.of().all()
            hub?.reconfigure(all)
            refresh(all)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(Engine.get()?.rulesCache.orEmpty())
        return START_STICKY
    }

    private fun needsLocationType(rules: List<Rule>): Boolean {
        fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        return rules.any { it.enabled && it.trigger.type == "geofence" } &&
            has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) &&
            (has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun build(count: Int): Notification = Notif.builder(this, Notif.CH_SERVICE)
        .setContentTitle("ifbbb פעיל")
        .setContentText(if (count == 1) "יישומון אחד פעיל" else "$count יישומונים פעילים")
        .setOngoing(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(Notif.appIntent(this, 1))
        .build()

    private fun goForeground(rules: List<Rule>) {
        val count = rules.count { it.enabled }
        var type = 0
        if (Build.VERSION.SDK_INT >= 34) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (needsLocationType(rules)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        val n = build(count)
        try {
            ServiceCompat.startForeground(this, Notif.ID_SERVICE, n, type)
        } catch (e: Exception) {
            // e.g. location type not allowed right now: fall back to specialUse only.
            try {
                ServiceCompat.startForeground(this, Notif.ID_SERVICE, n,
                    if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
                type = type and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION.inv()
            } catch (e2: Exception) {
                Log.w("ifbbb", "startForeground failed", e2); stopSelf(); return
            }
        }
        lastCount = count; lastType = type
    }

    /** Update notification text / service type after rule or permission changes. */
    fun refresh(rules: List<Rule>) {
        val count = rules.count { it.enabled }
        var type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        if (needsLocationType(rules)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (type != lastType) { android.os.Handler(mainLooper).post { goForeground(rules) }; return }
        if (count != lastCount) {
            lastCount = count
            runCatching { NotificationManagerCompat.from(this).notify(Notif.ID_SERVICE, build(count)) }
        }
    }

    override fun onDestroy() {
        val e = Engine.get()
        hub?.stop()
        if (e != null) {
            if (e.hub === hub) e.hub = null
            if (e.service === this) e.service = null
            e.cloud.stop()
        }
        hub = null
        super.onDestroy()
    }
}

/** Small accessor so engine classes don't depend on IfbbbApp directly. */
internal object IfbbbRepo {
    fun of() = com.ibfix.ifbbb.IfbbbApp.instance.repo
}

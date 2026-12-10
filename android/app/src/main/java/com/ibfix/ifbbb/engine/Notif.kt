package com.ibfix.ifbbb.engine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.R
import java.util.concurrent.atomic.AtomicInteger

/** Notification channels and small helpers. */
object Notif {
    const val CH_SERVICE = "service"
    const val CH_RULES = "rules"
    const val CH_RULES_SILENT = "rules_silent"
    const val CH_PUSH = "push"
    const val CH_OPEN = "open"
    const val CH_UPDATES = "updates"

    const val ID_SERVICE = 1
    const val ID_UPDATE = 2
    private val nextId = AtomicInteger(1000)
    fun newId() = nextId.incrementAndGet()

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val list = listOf(
            NotificationChannel(CH_SERVICE, "שירות ברקע", NotificationManager.IMPORTANCE_MIN).apply {
                description = "התראה קבועה שמראה ש־ifbbb פעיל"; setShowBadge(false)
            },
            NotificationChannel(CH_RULES, "התראות מיישומונים", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CH_RULES_SILENT, "התראות שקטות מיישומונים", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null); enableVibration(false)
            },
            NotificationChannel(CH_PUSH, "פושים מהמכשירים שלי", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CH_OPEN, "פתיחת אפליקציות וקישורים", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "כשאי אפשר לפתוח ישירות מהרקע, תופיע התראה שמקישים עליה"
            },
            NotificationChannel(CH_UPDATES, "עדכוני גרסה", NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannels(list)
    }

    fun canPost(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }

    fun appIntent(ctx: Context, req: Int = 0): PendingIntent {
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?: Intent().setPackage(ctx.packageName)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun builder(ctx: Context, channel: String) = NotificationCompat.Builder(ctx, channel)
        .setSmallIcon(R.drawable.ic_stat_ifbbb)

    /** Returns false (does not throw) when notifications are not allowed. */
    fun post(ctx: Context, id: Int, n: android.app.Notification): Boolean {
        if (!canPost(ctx)) return false
        return try { NotificationManagerCompat.from(ctx).notify(id, n); true } catch (_: SecurityException) { false }
    }
}

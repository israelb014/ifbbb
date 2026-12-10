package com.ibfix.ifbbb.engine

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * Starting activities from the background is blocked on Android 10+ unless the app is visible
 * or holds "display over other apps". In that case we post a high-priority notification
 * ("הקש כדי לפתוח") whose tap opens the target (notification taps are always allowed).
 */
object ActivityStarter : Application.ActivityLifecycleCallbacks {
    private val started = AtomicInteger(0)
    @Volatile var onAppForeground: (() -> Unit)? = null

    val isForeground: Boolean get() = started.get() > 0

    fun install(app: Application) = app.registerActivityLifecycleCallbacks(this)

    /** Result: null = opened directly, otherwise a Hebrew note/error. */
    fun start(ctx: Context, intent: Intent, what: String): String? {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val direct = isForeground || Settings.canDrawOverlays(ctx)
        if (direct) {
            return try { ctx.startActivity(intent); null } catch (e: ActivityNotFoundException) {
                "לא נמצאה אפליקציה שיכולה לפתוח: $what"
            } catch (e: SecurityException) {
                "המערכת חסמה את הפתיחה: $what"
            }
        }
        // Background: a notification tap is the reliable path. A direct attempt is silently
        // ignored by Android 10+ in most cases, so we only use the notification.
        val pi = PendingIntent.getActivity(
            ctx, Notif.newId(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notif.builder(ctx, Notif.CH_OPEN)
            .setContentTitle(what)
            .setContentText("הקש כדי לפתוח")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        return if (Notif.post(ctx, Notif.newId(), n)) null
        else "אי אפשר לפתוח מהרקע, וגם אין הרשאת התראות כדי להציע הקשה: $what"
    }

    override fun onActivityStarted(activity: Activity) {
        if (started.incrementAndGet() == 1) onAppForeground?.invoke()
    }
    override fun onActivityStopped(activity: Activity) { if (started.decrementAndGet() < 0) started.set(0) }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

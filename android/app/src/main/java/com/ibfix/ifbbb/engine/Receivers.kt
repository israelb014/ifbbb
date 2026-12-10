package com.ibfix.ifbbb.engine

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.Notification
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/** BOOT_COMPLETED, MY_PACKAGE_REPLACED, time/zone changes, exact-alarm permission changes. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Engine.async(this) { e ->
            e.ensureServiceRunning(context.applicationContext)
            e.scheduler.rescheduleAll()
        }
    }
}

/** Phone number match: compares the last 9 digits; alphanumeric senders compare as text. */
object PhoneMatch {
    fun matches(filter: String?, actual: String?): Boolean {
        val f = filter.orEmpty().trim()
        if (f.isEmpty()) return true
        val a = actual.orEmpty()
        val fd = f.filter { it.isDigit() }
        val ad = a.filter { it.isDigit() }
        if (fd.length >= 5 && ad.length >= 5) return fd.takeLast(9) == ad.takeLast(9)
        return a.contains(f, ignoreCase = true)
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        if (msgs.isEmpty()) return
        val sender = msgs[0].displayOriginatingAddress ?: msgs[0].originatingAddress ?: ""
        val text = msgs.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
        Engine.async(this) { e ->
            e.dispatchAndWait("sms") { r ->
                val p = r.trigger.params
                val c = p["contains"].orEmpty().trim()
                if (PhoneMatch.matches(p["from"], sender) && (c.isEmpty() || text.contains(c, true)))
                    mapOf("sender" to sender, "text" to text) else null
            }
        }
    }
}

/** Missed call = RINGING then IDLE without OFFHOOK. State survives process death via SharedPreferences. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION")
        val num = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        val sp = context.getSharedPreferences("ifbbb_call", Context.MODE_PRIVATE)
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                val ed = sp.edit().putString("state", "ringing")
                if (!num.isNullOrEmpty()) ed.putString("num", num)
                else if (sp.getString("state", "") != "ringing") ed.putString("num", "")
                ed.apply()
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> sp.edit().putString("state", "offhook").apply()
            TelephonyManager.EXTRA_STATE_IDLE -> {
                val prev = sp.getString("state", "")
                val n = sp.getString("num", "").orEmpty()
                sp.edit().putString("state", "idle").putString("num", "").apply()
                if (prev != "ringing") return
                val ctx = context.applicationContext
                Engine.async(this) { e ->
                    val caller = n.ifEmpty { delay(1500); lastMissedNumber(ctx) }
                    val t = TimeUtil.hm()
                    e.dispatchAndWait("missed_call") { r ->
                        if (PhoneMatch.matches(r.trigger.params["from"], caller)) mapOf("caller" to caller.ifEmpty { "מספר חסוי" }, "time" to t) else null
                    }
                }
            }
        }
    }

    private fun lastMissedNumber(ctx: Context): String {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return ""
        return try {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE),
                "${CallLog.Calls.TYPE} = ?", arrayOf(CallLog.Calls.MISSED_TYPE.toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                if (c.moveToFirst() && System.currentTimeMillis() - c.getLong(1) < 5 * 60_000) c.getString(0).orEmpty() else ""
            } ?: ""
        } catch (e: Exception) { "" }
    }
}

/** Notification-received trigger. */
class NotifListener : NotificationListenerService() {
    private val recent = LinkedHashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val key = "$pkg|$title|$text"
        val now = System.currentTimeMillis()
        synchronized(recent) {
            recent.entries.removeAll { now - it.value > 15_000 }
            if (recent.containsKey(key)) return
            recent[key] = now
        }
        val e = Engine.get() ?: return
        e.dispatch("notification") { r ->
            val p = r.trigger.params
            if (p["app"].orEmpty().trim() != pkg) return@dispatch null
            val c = p["contains"].orEmpty().trim()
            if (c.isNotEmpty() && !title.contains(c, true) && !text.contains(c, true)) return@dispatch null
            mapOf("app" to p["app_label"].orEmpty().ifBlank { e.appLabel(pkg) }, "title" to title, "text" to text)
        }
    }
}

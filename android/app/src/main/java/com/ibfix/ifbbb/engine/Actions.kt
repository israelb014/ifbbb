package com.ibfix.ifbbb.engine

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.BuildConfig
import com.ibfix.ifbbb.data.Action
import com.ibfix.ifbbb.data.Catalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Executes one action. Returns null on success or a Hebrew error text. Never throws. */
class ActionExecutor(private val ctx: Context, private val deviceId: suspend () -> String) {

    suspend fun execute(action: Action, ingredients: Map<String, String>): String? {
        val def = Catalog.action(action.type) ?: return "פעולה לא מוכרת: ${action.type}"
        // defaults first, then rule params; then ingredients fill on every text value
        val p = def.defaults.toMutableMap().apply { putAll(action.params) }
            .mapValues { Catalog.fill(it.value, ingredients) }
        return try {
            run(action.type, p, def.label)
        } catch (e: SecurityException) {
            "חסרה הרשאה לפעולה \"${def.label}\""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            "הפעולה \"${def.label}\" נכשלה: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun granted(perm: String) =
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun startActivity(i: Intent, what: String) = ActivityStarter.start(ctx, i, what)

    private suspend fun run(type: String, p: Map<String, String>, label: String): String? = when (type) {
        "notify" -> notify(p)
        "ntfy_push" -> ntfyPush(p)
        "sound_mode" -> soundMode(p["mode"] ?: "vibrate")
        "dnd" -> dnd(p["state"] == "on")
        "volume" -> volume(p["stream"] ?: "media", pct(p["level"], 50))
        "brightness" -> brightness(pct(p["level"], 40))
        "flashlight" -> flashlight(p["state"] != "off")
        "vibrate" -> vibrate(p["pattern"] ?: "short")
        "tts" -> tts(p["text"].orEmpty())
        "open_app" -> openApp(p["app"].orEmpty(), p["app_label"].orEmpty())
        "open_url" -> openUrl(p["url"].orEmpty())
        "waze" -> {
            val a = p["address"].orEmpty().trim()
            if (a.isEmpty()) "לא הוזנה כתובת לניווט"
            else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=${enc(a)}&navigate=yes")), "ניווט ב־Waze: $a")
        }
        "dialer" -> startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(p["number"].orEmpty().trim()))), "חייגן")
        "send_sms" -> sendSms(p["number"].orEmpty(), p["text"].orEmpty())
        "whatsapp" -> whatsapp(p["number"].orEmpty(), p["text"].orEmpty())
        "alarm" -> alarm(p["time"] ?: "07:00", p["label"].orEmpty())
        "timer" -> timer(p["minutes"]?.trim()?.toDoubleOrNull() ?: 10.0, p["label"].orEmpty())
        "calendar" -> calendar(p["title"].orEmpty(), p["when"] ?: "in1h", p["minutes"]?.trim()?.toIntOrNull() ?: 60)
        "clipboard" -> clipboard(p["text"].orEmpty())
        "webhook" -> webhook(p)
        "wifi_panel" -> startActivity(Intent(Settings.Panel.ACTION_WIFI), "לוח Wi-Fi")
        "bluetooth_panel" -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "הגדרות Bluetooth")
        else -> "הפעולה \"$label\" לא נתמכת בגרסה זו"
    }

    private fun pct(s: String?, def: Int) = (s?.trim()?.toDoubleOrNull()?.toInt() ?: def).coerceIn(0, 100)

    // ---- notifications ----
    private fun notify(p: Map<String, String>): String? {
        val sound = p["sound"] != "false"
        val title = p["title"].orEmpty().ifBlank { "ifbbb" }
        val text = p["text"].orEmpty()
        val n = Notif.builder(ctx, if (sound) Notif.CH_RULES else Notif.CH_RULES_SILENT)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(Notif.appIntent(ctx))
            .setAutoCancel(true)
            .apply { if (!sound) setSilent(true) }
            .build()
        return if (Notif.post(ctx, Notif.newId(), n)) null else "אין הרשאה להציג התראות"
    }

    private suspend fun ntfyPush(p: Map<String, String>): String? {
        val topic = BuildConfig.EVENTS_TOPIC
        if (topic.isBlank()) return "הענן לא מוגדר בגרסה הזו, אי אפשר לשלוח פוש"
        val title = p["title"].orEmpty()
        val text = p["text"].orEmpty().ifBlank { title.ifBlank { "ifbbb" } }
        val q = buildList {
            if (title.isNotBlank()) add("title=" + enc(title))
            add("tags=" + enc("src-" + deviceId()))
            p["image"]?.trim()?.takeIf { it.startsWith("http") }?.let { add("attach=" + enc(it)) }
            p["link"]?.trim()?.takeIf { it.isNotEmpty() }?.let { add("click=" + enc(it)) }
        }.joinToString("&")
        val req = Request.Builder().url("${Net.NTFY}/$topic?$q")
            .post(text.toRequestBody("text/plain; charset=utf-8".toMediaTypeOrNull())).build()
        return withContext(Dispatchers.IO) {
            try {
                Net.exec(req).use { r -> if (r.isSuccessful) null else "שרת הפוש החזיר שגיאה ${r.code}" }
            } catch (e: java.io.IOException) { "אין חיבור לאינטרנט, הפוש לא נשלח" }
        }
    }

    // ---- sound ----
    private fun soundMode(mode: String): String? {
        val am = ctx.getSystemService(AudioManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (mode != "normal" && !nm.isNotificationPolicyAccessGranted) return "חסרה גישת \"נא לא להפריע\" כדי לשנות מצב צלצול"
        am.ringerMode = when (mode) {
            "normal" -> AudioManager.RINGER_MODE_NORMAL
            "silent" -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_VIBRATE
        }
        return null
    }

    private fun dnd(on: Boolean): String? {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) return "חסרה גישת \"נא לא להפריע\""
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        return null
    }

    private fun volume(stream: String, pct: Int): String? {
        val am = ctx.getSystemService(AudioManager::class.java)
        val s = if (stream == "ring") AudioManager.STREAM_RING else AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(s)
        val min = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(s) else 0
        val idx = (min + Math.round((max - min) * pct / 100.0)).toInt().coerceIn(min, max)
        return try { am.setStreamVolume(s, idx, 0); null } catch (e: SecurityException) {
            "המערכת לא מאפשרת לשנות את עוצמת הצלצול כשמצב \"נא לא להפריע\" פעיל"
        }
    }

    private fun brightness(pct: Int): String? {
        if (!Settings.System.canWrite(ctx)) return "חסרה הרשאת \"שינוי הגדרות מערכת\""
        val cr = ctx.contentResolver
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (pct * 255 / 100).coerceIn(1, 255))
        return null
    }

    private fun flashlight(on: Boolean): String? {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "לא נמצא פנס במכשיר"
        return try { cm.setTorchMode(id, on); null } catch (e: Exception) { "הפנס תפוס או לא זמין כרגע" }
    }

    private fun vibrate(pattern: String): String? {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
            ctx.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Vibrator::class.java)
        if (!v.hasVibrator()) return "אין רטט במכשיר"
        val effect = when (pattern) {
            "long" -> VibrationEffect.createOneShot(1000, VibrationEffect.DEFAULT_AMPLITUDE)
            "triple" -> VibrationEffect.createWaveform(longArrayOf(0, 200, 150, 200, 150, 200), -1)
            else -> VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        v.vibrate(effect)
        return null
    }

    private suspend fun tts(text: String): String? {
        if (text.isBlank()) return "אין טקסט להקראה"
        var engine: TextToSpeech? = null
        try {
            val ok = withTimeoutOrNull(10_000) {
                withContext(Dispatchers.Main) { suspendCancellableCoroutine { cont ->
                    engine = TextToSpeech(ctx.applicationContext) { status -> if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS) }
                } }
            } ?: false
            val tts = engine ?: return "מנוע ההקראה לא זמין"
            if (!ok) return "מנוע ההקראה לא זמין במכשיר"
            val he = Locale.forLanguageTag("he-IL")
            val avail = tts.isLanguageAvailable(he)
            if (avail >= TextToSpeech.LANG_AVAILABLE) tts.language = he else tts.language = Locale.getDefault()
            val done = withTimeoutOrNull(120_000) {
                suspendCancellableCoroutine { cont ->
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { if (cont.isActive) cont.resume(true) }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { if (cont.isActive) cont.resume(false) }
                    })
                    val r = tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "ifbbb")
                    if (r != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
                }
            }
            return when (done) {
                true -> null
                false -> "ההקראה נכשלה"
                null -> "ההקראה נעצרה אחרי 2 דקות"
            }
        } finally {
            engine?.let { e -> withContext(Dispatchers.Main) { runCatching { e.shutdown() } } }
        }
    }

    // ---- open things ----
    private fun openApp(pkg: String, labelName: String): String? {
        if (pkg.isBlank()) return "לא נבחרה אפליקציה"
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg.trim())
            ?: return "האפליקציה ${labelName.ifBlank { pkg }} לא מותקנת"
        return startActivity(i, "פתיחת ${labelName.ifBlank { pkg }}")
    }

    private fun openUrl(raw: String): String? {
        var u = raw.trim()
        if (u.isEmpty()) return "לא הוזן קישור"
        if (!Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(u)) u = "https://$u"
        return startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)), "פתיחת קישור")
    }

    private fun sendSms(number: String, text: String): String? {
        if (!granted(Manifest.permission.SEND_SMS)) return "חסרה הרשאת שליחת SMS"
        val n = number.trim()
        if (n.isEmpty()) return "לא הוזן מספר"
        if (text.isEmpty()) return "אין טקסט לשליחה"
        val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = sms.divideMessage(text)
        if (parts.size > 1) sms.sendMultipartTextMessage(n, null, parts, null, null)
        else sms.sendTextMessage(n, null, text, null, null)
        return null
    }

    private fun whatsapp(number: String, text: String): String? {
        val digits = WaNumber.normalize(number)
        val url = if (digits.isEmpty()) "https://wa.me/?text=${enc(text)}" else "https://wa.me/$digits?text=${enc(text)}"
        return startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "הודעת WhatsApp")
    }

    private fun alarm(time: String, label: String): String? {
        val (h, m) = TimeUtil.parseHm(time) ?: return "שעה לא תקינה: $time"
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return startActivity(i, "קביעת שעון מעורר ל־$time")
    }

    private fun timer(minutes: Double, label: String): String? {
        val sec = (minutes * 60).toInt().coerceIn(1, 24 * 3600)
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, sec)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return startActivity(i, "הפעלת טיימר")
    }

    private fun calendar(title: String, whenS: String, minutes: Int): String? {
        val c = Calendar.getInstance()
        when (whenS) {
            "now" -> {}
            "tomorrow9" -> { c.add(Calendar.DAY_OF_YEAR, 1); c.set(Calendar.HOUR_OF_DAY, 9); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0) }
            else -> c.add(Calendar.HOUR_OF_DAY, 1)
        }
        val begin = c.timeInMillis
        val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title.ifBlank { "אירוע" })
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + TimeUnit.MINUTES.toMillis(minutes.coerceAtLeast(1).toLong()))
        return startActivity(i, "הוספת אירוע ליומן")
    }

    private suspend fun clipboard(text: String): String? = withContext(Dispatchers.Main) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("ifbbb", text))
        null
    }

    private suspend fun webhook(p: Map<String, String>): String? {
        val url = p["url"].orEmpty().trim()
        if (url.isEmpty()) return "לא הוזנה כתובת"
        val method = if (p["method"] == "GET") "GET" else "POST"
        val b = try { Request.Builder().url(url) } catch (e: IllegalArgumentException) { return "כתובת לא תקינה: $url" }
        var contentType = "text/plain; charset=utf-8"
        p["headers"].orEmpty().lines().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val name = line.substring(0, idx).trim(); val value = line.substring(idx + 1).trim()
                if (name.isNotEmpty()) {
                    if (name.equals("Content-Type", true)) contentType = value
                    runCatching { b.addHeader(name, value) }
                }
            }
        }
        if (method == "POST") {
            val body = p["body"].orEmpty()
            if (!p["headers"].orEmpty().contains("content-type", true) && body.trimStart().let { it.startsWith("{") || it.startsWith("[") })
                contentType = "application/json; charset=utf-8"
            b.post(body.toRequestBody(contentType.toMediaTypeOrNull()))
        } else b.get()
        val client = Net.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
        return withContext(Dispatchers.IO) {
            try {
                Net.exec(b.build(), client).use { r -> if (r.isSuccessful) null else "השרת החזיר שגיאה ${r.code}" }
            } catch (e: java.io.InterruptedIOException) { "תם הזמן (20 שניות) בלי תשובה מהשרת" }
            catch (e: java.io.IOException) { "הבקשה נכשלה: אין חיבור או שהשרת לא זמין" }
        }
    }
}

object WaNumber {
    /** "050-123 4567" -> "972501234567"; "+972..." kept; "00972..." -> "972...". */
    fun normalize(n: String): String {
        var d = n.filter { it.isDigit() }
        if (d.startsWith("00")) d = d.drop(2)
        if (d.startsWith("0")) d = "972" + d.drop(1)
        return d
    }
}

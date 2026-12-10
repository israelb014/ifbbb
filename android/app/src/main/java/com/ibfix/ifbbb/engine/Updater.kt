package com.ibfix.ifbbb.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ibfix.ifbbb.BuildConfig
import com.ibfix.ifbbb.UpdateInfo
import com.ibfix.ifbbb.data.IfJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.File
import java.io.IOException

/** GitHub-releases updater (SPEC "Version / auto update"). */
class Updater(private val ctx: Context, private val scope: CoroutineScope) {
    private val _update = MutableStateFlow<UpdateInfo?>(null)
    val update: StateFlow<UpdateInfo?> = _update
    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress
    private var downloadJob: Job? = null

    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
                .header("Accept", "application/vnd.github+json").build()
            val body = Net.exec(req).use { if (it.isSuccessful) it.body?.string() else null } ?: return@withContext _update.value
            val o = IfJson.parseToJsonElement(body).jsonObject
            val tag = o["tag_name"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
            val apk = o["assets"]?.jsonArray?.map { it.jsonObject }
                ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == "ifbbb.apk" }
                ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull
                ?: "https://github.com/${BuildConfig.GITHUB_REPO}/releases/download/$tag/ifbbb.apk"
            val info = if (Semver.newer(tag, BuildConfig.VERSION_NAME))
                UpdateInfo(tag.removePrefix("v"), o["body"]?.jsonPrimitive?.contentOrNull.orEmpty(), apk) else null
            _update.value = info
            info
        } catch (e: IOException) {
            _update.value
        } catch (e: Exception) {
            _update.value
        }
    }

    fun install(activity: Activity, info: UpdateInfo) {
        val pm = ctx.packageManager
        if (!pm.canRequestPackageInstalls()) {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            runCatching { activity.startActivity(i) }
            Toast.makeText(activity, "אשר התקנה מהמקור הזה, ואז לחץ שוב על עדכון", Toast.LENGTH_LONG).show()
            return
        }
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            _progress.value = 0f
            val file = try { download(info.apkUrl) } catch (e: Exception) { null }
            _progress.value = null
            withContext(Dispatchers.Main) {
                if (file == null) {
                    Toast.makeText(ctx, "ההורדה נכשלה. בדוק חיבור לאינטרנט ונסה שוב", Toast.LENGTH_LONG).show()
                    return@withContext
                }
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                try { ctx.startActivity(i) } catch (e: Exception) {
                    Toast.makeText(ctx, "לא הצלחתי לפתוח את מסך ההתקנה", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private suspend fun download(url: String): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val tmp = File(dir, "ifbbb.apk.part")
        val out = File(dir, "ifbbb.apk")
        Net.exec(Request.Builder().url(url).build(), Net.client.newBuilder().callTimeout(0, java.util.concurrent.TimeUnit.SECONDS).build()).use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("empty")
            val total = body.contentLength()
            var done = 0L
            body.byteStream().use { input ->
                tmp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (isActive) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) _progress.value = (done.toFloat() / total).coerceIn(0f, 1f)
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("incomplete")
        }
        out.delete()
        if (!tmp.renameTo(out)) throw IOException("rename")
        out
    }
}

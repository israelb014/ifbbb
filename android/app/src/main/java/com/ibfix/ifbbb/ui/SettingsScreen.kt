package com.ibfix.ifbbb.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.ibfix.ifbbb.BuildConfig
import com.ibfix.ifbbb.MainActivity
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.launch

const val WEB_APP_URL = "https://israelb014.github.io/ifbbb/app/"
const val DOWNLOAD_URL = "https://israelb014.github.io/ifbbb/"

@Composable
fun SettingsScreen(nav: NavController) {
    val c = LocalIf.current
    val ui = LocalUi.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val services = EngineBridge.services
    val cloud by services.cloudStatus.collectAsStateWithLifecycle()
    var checking by remember { mutableStateOf(false) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var permSummary by remember { mutableStateOf("") }
    OnResume {
        val l = runCatching { services.permissions() }.getOrDefault(emptyList())
        val miss = l.count { it.required && !it.granted }
        permSummary = if (l.isEmpty()) "" else if (miss == 0) "הכל תקין" else "$miss חסרות"
    }
    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch { runCatching { services.exportRules(uri) }.onSuccess { toast("יוצאו $it יישומונים") }.onFailure { toast("הייצוא נכשל") } }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch { runCatching { services.importRules(uri) }.onSuccess { toast("יובאו $it יישומונים") }.onFailure { toast("הקובץ לא תקין") } }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
            .padding(barPadding()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("הגדרות", style = T.title, color = c.text, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp))

        SectionLabel("מראה")
        IfCard(Modifier.fillMaxWidth()) {
            SettingRow(if (ui.dark) "moon" else "sun", "ערכת נושא כהה", if (ui.dark) "כהה" else "בהירה", trailing = {
                IfSwitch(ui.dark, { d ->
                    ui.dark = d
                    (ctx.findActivity() as? MainActivity)?.applyBars(d)
                    scope.launch { EngineBridge.repo.kv("theme", if (d) "dark" else "light") }
                })
            })
        }

        SectionLabel("חיבור ומכשירים")
        IfCard(Modifier.fillMaxWidth()) {
            SettingRow("device_link", "חבר מכשיר", "המחשב והדפדפן יראו וינהלו את היישומונים", onClick = { nav.navigate(Routes.PAIR) })
            Divider()
            SettingRow("cloudclock", "ענן", cloudText(cloud), trailing = { CloudChip(cloud.configured, cloud.connected) })
        }

        SectionLabel("אמינות")
        IfCard(Modifier.fillMaxWidth()) {
            SettingRow("shield", "הרשאות", permSummary.ifBlank { null }, onClick = { nav.navigate(Routes.PERMS) })
            Divider()
            SettingRow("battery", "פעולה ברקע", "מדריך שלב אחר שלב לטלפוני Samsung", onClick = { nav.navigate(Routes.ONBOARDING) })
        }

        SectionLabel("גיבוי")
        IfCard(Modifier.fillMaxWidth()) {
            SettingRow("upload", "ייצוא יישומונים", "שמירה לקובץ JSON", onClick = { exporter.launch("ifbbb-rules.json") })
            Divider()
            SettingRow("download", "ייבוא יישומונים", "טעינה מקובץ JSON", onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) })
        }

        SectionLabel("גרסה")
        IfCard(Modifier.fillMaxWidth()) {
            SettingRow("refresh", "בדוק עדכונים", updateMsg ?: "גרסה ${BuildConfig.VERSION_NAME}", onClick = {
                if (checking) return@SettingRow
                checking = true; updateMsg = "בודק…"
                scope.launch {
                    val u = runCatching { services.checkUpdate() }
                    checking = false
                    updateMsg = u.fold({ if (it != null) "גרסה ${it.version} זמינה — מופיעה במסך הבית" else "יש לך את הגרסה האחרונה" }, { "הבדיקה נכשלה — נסה שוב" })
                }
            })
            Divider()
            SettingRow("globe", "דף ההורדות", "ifbbb לכל המכשירים", onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))) }
            })
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            LogoMark(44.dp)
            Spacer(Modifier.height(6.dp))
            Text("ifbbb ${BuildConfig.VERSION_NAME}", style = T.smallBold.copy(textDirection = TextDirection.Ltr), color = c.muted)
        }
    }
}

private fun cloudText(s: com.ibfix.ifbbb.CloudStatus): String = when {
    !s.configured -> "לא מוגדר בגרסה הזו"
    else -> buildString {
        append(if (s.connected) "מחובר" else "מנותק")
        s.lastEventAt?.let { append(" · אירוע אחרון ").append(relativeTime(it)) }
        s.lastPublishAt?.let { append(" · סנכרון ").append(relativeTime(it)) }
    }
}

@Composable
private fun Divider() {
    val c = LocalIf.current
    Box(Modifier.fillMaxWidth().padding(start = 70.dp).height(1.dp).background(c.stroke))
}

@Composable
fun SettingRow(icon: String, title: String, sub: String?, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val c = LocalIf.current
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.tap(scale = 0.98f, onClick = onClick) else Modifier).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(c.accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            IfIcon(icon, c.accent, size = 21.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = T.bodyBold, color = c.text)
            if (!sub.isNullOrBlank()) MixedText(sub, T.small, c.muted)
        }
        if (trailing != null) trailing() else if (onClick != null) IfIcon("chevron", c.muted, size = 18.dp)
    }
}

fun qrBitmap(text: String, size: Int = 720, dark: Int = android.graphics.Color.BLACK): ImageBitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) dark else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
fun PairScreen(nav: NavController) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    val code = remember { runCatching { EngineBridge.services.pairingCode() }.getOrDefault("") }
    val qr = remember(code) { if (code.isBlank()) null else runCatching { qrBitmap(code) }.getOrNull() }
    var copied by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("חבר מכשיר", onBack = { nav.popBackStack() })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (code.isBlank()) {
                IfCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        IfIcon("alert", c.warning, size = 36.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("הענן לא מוגדר בגרסה הזו", style = T.h3, color = c.text)
                        Text("אין קוד חיבור. התקן את הגרסה הרשמית מדף ההורדות.", style = T.body, color = c.muted, textAlign = TextAlign.Center)
                    }
                }
                return@Column
            }
            IfCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    qr?.let {
                        Box(Modifier.clip(RoundedCornerShape(18.dp)).background(Color.White).padding(10.dp)) {
                            Image(it, "QR", Modifier.size(220.dp), filterQuality = FilterQuality.None)
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    Text("קוד החיבור שלך", style = T.label, color = c.muted)
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface2).padding(14.dp)) {
                        Text(code, style = T.mono.copy(textDirection = TextDirection.Ltr), color = c.text, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(12.dp))
                    PillButton(if (copied) "הועתק" else "העתק קוד", icon = if (copied) "check" else "copy", color = if (copied) c.success else c.accent, onClick = {
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ifbbb", code))
                        copied = true
                    }, modifier = Modifier.fillMaxWidth())
                }
            }
            IfCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("איך מחברים", style = T.h3, color = c.text)
                    Step(1, "פתח במחשב או בדפדפן את האתר")
                    Text(WEB_APP_URL, style = T.smallBold.copy(textDirection = TextDirection.Ltr), color = c.accent,
                        modifier = Modifier.padding(start = 40.dp).tap { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WEB_APP_URL))) } })
                    Step(2, "או את אפליקציית המחשב ifbbb")
                    Step(3, "הדבק את הקוד בשדה חיבור לטלפון")
                    Step(4, "זהו — היישומונים בענן וכפתורי הטלפון יופיעו שם")
                    Text("הקוד הוא מפתח ההצפנה שלך. אל תשתף אותו עם אחרים.", style = T.small, color = c.warning)
                }
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    val c = LocalIf.current
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(50)).background(c.accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Text("$n", style = T.smallBold, color = c.accent)
        }
        Spacer(Modifier.width(12.dp))
        MixedText(text, T.body, c.text)
    }
}

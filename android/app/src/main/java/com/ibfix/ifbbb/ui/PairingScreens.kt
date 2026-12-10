package com.ibfix.ifbbb.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.ibfix.ifbbb.Registration
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun NotConfiguredCard() {
    val c = LocalIf.current
    IfCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            IfIcon("alert", c.warning, size = 36.dp)
            Spacer(Modifier.height(10.dp))
            Text("הענן לא מוגדר בגרסה הזו", style = T.h3, color = c.text)
            Text("התקן את הגרסה הרשמית מדף ההורדות.", style = T.body, color = c.muted, textAlign = TextAlign.Center)
        }
    }
}

/** "חבר מכשיר": a fresh code (new web keypair) per generation, shown once; list of connected computers with revoke. */
@Composable
fun PairScreen(nav: NavController) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val services = EngineBridge.services
    val cloud by services.cloudStatus.collectAsStateWithLifecycle()
    val webs by services.webs.collectAsStateWithLifecycle()
    // Kept only in this composition: leaving the screen drops the code (it holds the new computer's private keys).
    var code by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val qr = remember(code) { code?.takeIf { it.isNotBlank() }?.let { runCatching { qrBitmap(it) }.getOrNull() } }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("חבר מכשיר", onBack = { nav.popBackStack() })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!cloud.configured) { NotConfiguredCard(); return@Column }
            DeviceFingerprintCard(cloud.registration)
            IfCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val cur = code
                    if (cur.isNullOrBlank()) {
                        IfIcon("device_link", c.accent, size = 36.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("כל קוד מחבר מחשב אחד", style = T.h3, color = c.text)
                        Text("הקוד מוצג פעם אחת בלבד. לכל מחשב או דפדפן צור קוד חדש.", style = T.body, color = c.muted, textAlign = TextAlign.Center)
                    } else {
                        qr?.let {
                            Box(Modifier.clip(RoundedCornerShape(18.dp)).background(Color.White).padding(10.dp)) {
                                Image(it, "QR", Modifier.size(240.dp), filterQuality = FilterQuality.None)
                            }
                            Spacer(Modifier.height(16.dp))
                        }
                        Text("קוד החיבור", style = T.label, color = c.muted)
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface2).padding(14.dp)) {
                            Text(cur, style = T.mono.copy(textDirection = TextDirection.Ltr), color = c.text, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(12.dp))
                        PillButton(if (copied) "הועתק" else "העתק קוד", icon = if (copied) "check" else "copy", color = if (copied) c.success else c.accent, onClick = {
                            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ifbbb", cur))
                            copied = true
                        }, modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(10.dp))
                    PillButton(if (busy) "יוצר…" else "צור קוד חדש", icon = "plus", filled = cur.isNullOrBlank(), enabled = !busy, onClick = {
                        busy = true; copied = false
                        scope.launch {
                            code = runCatching { services.createPairingCode() }.getOrDefault("")
                            busy = false
                        }
                    }, modifier = Modifier.fillMaxWidth())
                }
            }
            IfCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("איך מחברים", style = T.h3, color = c.text)
                    Step(1, "לחץ על צור קוד חדש")
                    Step(2, "פתח במחשב או בדפדפן את האתר")
                    Text(WEB_APP_URL, style = T.smallBold.copy(textDirection = TextDirection.Ltr), color = c.accent,
                        modifier = Modifier.padding(start = 40.dp).tap { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WEB_APP_URL))) } })
                    Step(3, "או את אפליקציית המחשב ifbbb")
                    Step(4, "הדבק את הקוד בשדה חיבור לטלפון")
                    Text("הקוד מכיל את המפתח הפרטי של המחשב החדש. הדבק אותו רק במחשב שלך ואל תשתף אותו.", style = T.small, color = c.warning)
                }
            }
            SectionLabel("מחשבים מחוברים")
            IfCard(Modifier.fillMaxWidth()) {
                val list = webs.sortedByDescending { it.addedAt }
                if (list.isEmpty()) {
                    Text("עדיין לא חיברת מחשב", style = T.body, color = c.muted, modifier = Modifier.padding(20.dp))
                }
                list.forEach { w ->
                    var confirm by remember(w.kid) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconTile("device_link", if (w.revoked) c.muted else c.accent, size = 40.dp, iconSize = 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(w.name, style = T.bodyBold, color = if (w.revoked) c.muted else c.text)
                            Text((if (w.revoked) "בוטל · " else "") + "נוסף " + relativeTime(w.addedAt), style = T.small, color = c.muted)
                        }
                        if (!w.revoked) PillButton(if (confirm) "לבטל?" else "בטל", color = c.error, filled = confirm, onClick = {
                            if (!confirm) confirm = true else scope.launch { services.revokeWeb(w.kid) }
                        })
                    }
                }
            }
        }
    }
}

/** Grouped fingerprint, 4 groups per line (LTR). */
internal fun fingerprintLines(fp: String): List<String> =
    com.ibfix.ifbbb.engine.Crypto2.formatFingerprint(fp).split(' ').chunked(4).map { it.joinToString(" ") }

/**
 * "טביעת האצבע של המכשיר": always shown in "חבר מכשיר" and "זיווג מחדש". When this phone is not the registered device
 * it explains how to re-pair: the repo owner runs the "reset-pairing" workflow with this fingerprint.
 */
@Composable
fun DeviceFingerprintCard(registration: String) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    val services = EngineBridge.services
    var fp by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { fp = runCatching { services.deviceFingerprint() }.getOrDefault("") }
    IfCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("טביעת האצבע של המכשיר", style = T.label, color = c.muted)
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface2).padding(14.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (fp.isEmpty()) Text("…", style = T.mono, color = c.muted)
                    fingerprintLines(fp).forEach {
                        Text(it, style = T.mono.copy(textDirection = TextDirection.Ltr), color = c.text, textAlign = TextAlign.Center)
                    }
                }
            }
            PillButton(if (copied) "הועתק" else "העתק", icon = if (copied) "check" else "copy", color = if (copied) c.success else c.accent,
                enabled = fp.isNotEmpty(), onClick = {
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ifbbb", fp))
                    copied = true
                }, modifier = Modifier.fillMaxWidth())
            val (regTxt, regCol) = when (registration) {
                Registration.REGISTERED -> "הטלפון הזה רשום בענן" to c.success
                Registration.OTHER_DEVICE -> "מכשיר אחר רשום בענן" to c.error
                else -> "ממתין לרישום בענן" to c.warning
            }
            Text(regTxt, style = T.smallBold, color = regCol)
            if (registration != Registration.REGISTERED) {
                if (registration == Registration.PENDING) Text("בהתקנה ראשונה הרישום מסתיים לבד תוך כמה דקות.", style = T.small, color = c.muted)
                MixedText("לחיבור מחדש אחרי התקנה מחדש, שלח את טביעת האצבע למי שמנהל את המאגר (העוזר שלך). הוא יריץ את reset-pairing באתר GitHub והטלפון יירשם לבד.",
                    T.small, c.text)
            }
        }
    }
}

/** "זיווג מחדש": the fingerprint + how the owner re-pairs this phone. No actions besides copy. */
@Composable
fun RepairScreen(nav: NavController) {
    val services = EngineBridge.services
    val cloud by services.cloudStatus.collectAsStateWithLifecycle()
    LaunchedEffect(cloud.registration == Registration.REGISTERED) {
        while (cloud.configured && cloud.registration != Registration.REGISTERED) {
            runCatching { services.refreshRegistration() }
            delay(60_000)
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("זיווג מחדש", onBack = { nav.popBackStack() })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!cloud.configured) { NotConfiguredCard(); return@Column }
            DeviceFingerprintCard(cloud.registration)
        }
    }
}

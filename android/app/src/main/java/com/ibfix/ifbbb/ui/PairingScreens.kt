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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.ibfix.ifbbb.Registration
import com.ibfix.ifbbb.ui.builder.IfTextBox
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val RESET_ACTIONS_URL = "https://github.com/israelb014/ifbbb/actions"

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

private sealed class ResetState {
    data object Idle : ResetState()
    data object Waiting : ResetState()
    data object Done : ResetState()
    data object TimedOut : ResetState()
}

/** "אפס זיווג": reset_request → GitHub workflow code → reset_confirm → poll cloud/device.pub. */
@Composable
fun ResetPairingScreen(nav: NavController) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val services = EngineBridge.services
    val cloud by services.cloudStatus.collectAsStateWithLifecycle()
    var kid by remember { mutableStateOf("") }
    var requestMsg by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var inputMsg by remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<ResetState>(ResetState.Idle) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { kid = runCatching { services.deviceKid() }.getOrDefault("") }
    LaunchedEffect(state) {
        if (state != ResetState.Waiting) return@LaunchedEffect
        val until = System.currentTimeMillis() + 20 * 60_000L
        while (System.currentTimeMillis() < until) {
            if (runCatching { services.refreshRegistration() }.getOrNull() == Registration.REGISTERED) { state = ResetState.Done; return@LaunchedEffect }
            delay(20_000)
        }
        state = ResetState.TimedOut
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("אפס זיווג", onBack = { nav.popBackStack() })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!cloud.configured) { NotConfiguredCard(); return@Column }
            IfCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("המזהה של הטלפון הזה", style = T.label, color = c.muted)
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface2).padding(14.dp)) {
                        Text(kid, style = T.mono.copy(textDirection = TextDirection.Ltr), color = c.text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    }
                    val (regTxt, regCol) = when (cloud.registration) {
                        Registration.REGISTERED -> "הטלפון הזה רשום בענן — בדרך כלל אין צורך באיפוס" to c.success
                        Registration.OTHER_DEVICE -> "מכשיר אחר רשום בענן — צריך לאפס את הזיווג" to c.error
                        else -> "ממתין לרישום בענן" to c.warning
                    }
                    Text(regTxt, style = T.smallBold, color = regCol)
                }
            }
            when (state) {
                ResetState.Done -> IfCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        IfIcon("check", c.success, size = 40.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("הזיווג אופס בהצלחה", style = T.h3, color = c.text)
                        Text("הטלפון רשום בענן. המחשבים הקודמים בוטלו — חבר אותם מחדש במסך חבר מכשיר.", style = T.body, color = c.muted, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(12.dp))
                        PillButton("חבר מכשיר", icon = "device_link", onClick = { nav.navigate(Routes.PAIR) }, modifier = Modifier.fillMaxWidth())
                    }
                }
                ResetState.Waiting -> IfCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        IfIcon("refresh", c.accent, size = 36.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("ממתין לאישור הענן…", style = T.h3, color = c.text)
                        Text("זה יכול לקחת כמה דקות. אפשר להשאיר את המסך פתוח.", style = T.body, color = c.muted, textAlign = TextAlign.Center)
                    }
                }
                else -> {
                    IfCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("שלב 1: בקשת איפוס", style = T.h3, color = c.text)
                            PillButton(if (busy) "שולח…" else "שלח בקשת איפוס", icon = "send", enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    val ok = runCatching { services.requestPairingReset() }.getOrDefault(false)
                                    requestMsg = if (ok) "הבקשה נשלחה ב־${hhmm(System.currentTimeMillis())}. המשך לשלב 2 תוך 30 דקות." else "השליחה נכשלה — בדוק חיבור לאינטרנט ונסה שוב"
                                    busy = false
                                }
                            }, modifier = Modifier.fillMaxWidth())
                            requestMsg?.let { Text(it, style = T.small, color = c.muted) }
                        }
                    }
                    IfCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("שלב 2: קבלת קוד במחשב", style = T.h3, color = c.text)
                            Step(1, "במחשב, היכנס לחשבון שלך ב־GitHub ופתח את הלשונית Actions של המאגר")
                            Text(RESET_ACTIONS_URL, style = T.smallBold.copy(textDirection = TextDirection.Ltr), color = c.accent,
                                modifier = Modifier.padding(start = 40.dp).tap { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RESET_ACTIONS_URL))) } })
                            Step(2, "ברשימה בצד, בחר את pairing-reset")
                            Step(3, "לחץ על Run workflow ואשר")
                            Step(4, "פתח את הריצה החדשה שנוצרה ואת השלב שרץ בה")
                            Step(5, "חפש את המזהה של הטלפון שמופיע למעלה")
                            Step(6, "העתק את הקוד שמופיע לידו והדבק אותו למטה")
                        }
                    }
                    IfCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("שלב 3: אישור", style = T.h3, color = c.text)
                            IfTextBox {
                                if (input.isEmpty()) Text("XXXX-XXXX", style = T.mono.copy(textDirection = TextDirection.Ltr), color = c.muted.copy(alpha = 0.6f))
                                BasicTextField(
                                    input, { input = it.take(16); inputMsg = null }, singleLine = true,
                                    textStyle = T.mono.copy(color = c.text, textDirection = TextDirection.Ltr),
                                    cursorBrush = SolidColor(c.accent),
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            PillButton(if (busy) "שולח…" else "אשר איפוס", icon = "check", enabled = !busy && input.isNotBlank(), onClick = {
                                busy = true
                                scope.launch {
                                    val ok = runCatching { services.confirmPairingReset(input) }.getOrDefault(false)
                                    busy = false
                                    if (ok) state = ResetState.Waiting
                                    else inputMsg = "הקוד לא תקין או שהשליחה נכשלה — הקוד בנוי משמונה תווים"
                                }
                            }, modifier = Modifier.fillMaxWidth())
                            inputMsg?.let { Text(it, style = T.small, color = c.error) }
                            if (state == ResetState.TimedOut) Text("הענן עדיין לא אישר. ודא שהקוד נכון ושעברו פחות מ־30 דקות מהבקשה, ונסה שוב.", style = T.small, color = c.warning)
                        }
                    }
                }
            }
        }
    }
}

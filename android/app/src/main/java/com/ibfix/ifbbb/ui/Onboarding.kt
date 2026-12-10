package com.ibfix.ifbbb.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.launch

/** Samsung "Never sleeping apps" path; each English menu name is its own line. */
val SamsungSteps: List<List<String>> = listOf(
    listOf("פתח את ההגדרות", "Settings"),
    listOf("היכנס אל", "Battery"),
    listOf("היכנס אל", "Background usage limits"),
    listOf("בחר", "Never sleeping apps"),
    listOf("לחץ על", "+ (Add)"),
    listOf("סמן את", "ifbbb", "ולחץ", "Add"),
)

private data class OnbItem(val id: String, val title: String, val why: String)

@Composable
fun OnboardingScreen(nav: NavController) {
    val c = LocalIf.current
    val ui = LocalUi.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items = listOf(
        OnbItem("post_notifications", "התראות", "כדי שיישומונים יוכלו להציג לך הודעות ושהשירות יישאר פעיל."),
        OnbItem("battery_optimization", "ללא חיסכון בסוללה", "כדי שהמערכת לא תעצור את השירות ברקע."),
        OnbItem("samsung_never_sleeping", "אף פעם לא במצב שינה", "בטלפוני Samsung צריך גם להוסיף את האפליקציה לרשימה הזו."),
        OnbItem("exact_alarms", "התראות מדויקות", "כדי שיישומוני זמן יפעלו בדיוק בשעה שקבעת."),
    )
    var granted by remember { mutableStateOf(setOf<String>()) }
    var samsung by remember { mutableStateOf(false) }
    OnResume {
        val l = runCatching { EngineBridge.services.permissions() }.getOrDefault(emptyList())
        granted = l.filter { it.granted }.map { it.id }.toSet()
        scope.launch { samsung = EngineBridge.samsungConfirmed() }
    }
    fun isDone(id: String) = id in granted || (id == "samsung_never_sleeping" && samsung)
    val done = items.count { isDone(it.id) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.padding(top = 20.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                LogoMark(52.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("ברוך הבא", style = T.display, color = c.text)
                    Text("4 צעדים כדי שהיישומונים יפעלו תמיד, גם ברקע", style = T.body, color = c.muted)
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
                Ring(done / items.size.toFloat(), if (done == items.size) c.success else c.accent, size = 110.dp, stroke = 11.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$done/${items.size}", style = T.h2, color = c.text)
                        Text("הושלמו", style = T.label, color = c.muted)
                    }
                }
            }
            items.forEachIndexed { i, it ->
                val ok = isDone(it.id)
                IfCard(Modifier.fillMaxWidth().animateContentSize()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Ring(if (ok) 1f else 0f, c.success, size = 46.dp, stroke = 5.dp) {
                                if (ok) IfIcon("check", c.success, size = 20.dp, stroke = 2.8f) else Text("${i + 1}", style = T.bodyBold, color = c.muted)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(it.title, style = T.bodyBold, color = c.text)
                                MixedText(it.why, T.small, c.muted)
                            }
                            if (!ok && it.id != "samsung_never_sleeping") {
                                Spacer(Modifier.width(8.dp))
                                PillButton("אשר", onClick = { ctx.findActivity()?.let { a -> EngineBridge.request(a, it.id) } })
                            }
                        }
                        if (it.id == "samsung_never_sleeping") {
                            Spacer(Modifier.height(12.dp))
                            SamsungStepsView()
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PillButton("פתח הגדרות", icon = "settings", modifier = Modifier.weight(1f), onClick = {
                                    ctx.findActivity()?.let { a -> EngineBridge.request(a, "samsung_never_sleeping") }
                                })
                                PillButton(if (ok) "בוצע" else "עשיתי את זה", icon = "check", filled = ok, color = c.success, modifier = Modifier.weight(1f), onClick = {
                                    scope.launch { EngineBridge.confirmSamsung(); samsung = true }
                                })
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            PillButton("סיימתי", big = true, icon = "check", modifier = Modifier.fillMaxWidth(), color = if (done == items.size) c.success else c.accent, onClick = {
                scope.launch { EngineBridge.repo.kv("onboarded", "1") }
                ui.onboarded = true
                if (nav.previousBackStackEntry != null) nav.popBackStack()
                else nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
            })
        }
    }
}

@Composable
fun SamsungStepsView() {
    val c = LocalIf.current
    Column(Modifier.fillMaxWidth().clip(com.ibfix.ifbbb.ui.theme.CardShape).background(c.surface2).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SamsungSteps.forEachIndexed { i, parts ->
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.size(24.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = T.label, color = c.accent)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    parts.forEach { p ->
                        val en = p.any { it in 'A'..'Z' || it in 'a'..'z' }
                        Text(p, style = if (en) T.bodyBold.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr) else T.body, color = if (en) c.text else c.muted)
                    }
                }
            }
        }
    }
}

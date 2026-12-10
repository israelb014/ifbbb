package com.ibfix.ifbbb.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.HistoryEntry
import com.ibfix.ifbbb.data.Rule
import com.ibfix.ifbbb.ui.theme.CardShape
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun HomeScreen(nav: NavController) {
    val c = LocalIf.current
    val services = EngineBridge.services
    val repo = EngineBridge.repo
    val rules by remember { repo.rules }.collectAsStateWithLifecycle(null)
    val today by remember { repo.runsSince(dayStart(0)) }.collectAsStateWithLifecycle(0)
    val sinceYesterday by remember { repo.runsSince(dayStart(-1)) }.collectAsStateWithLifecycle(0)
    val cloud by services.cloudStatus.collectAsStateWithLifecycle()
    val update by services.update.collectAsStateWithLifecycle()
    val progress by services.updateProgress.collectAsStateWithLifecycle()
    var permHealth by remember { mutableFloatStateOf(1f) }
    var permMissing by remember { mutableIntStateOf(0) }
    OnResume {
        val l = runCatching { services.permissions() }.getOrDefault(emptyList())
        val req = l.filter { it.required }
        permMissing = req.count { !it.granted }
        permHealth = if (req.isEmpty()) 1f else req.count { it.granted }.toFloat() / req.size
    }
    val yesterday = (sinceYesterday - today).coerceAtLeast(0)
    val goal = maxOf(yesterday, 5)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf<Rule?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp,
                bottom = barPadding().calculateBottomPadding() + 76.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hdr") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LogoMark(40.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("היישומונים שלי", style = T.title, color = c.text, modifier = Modifier.weight(1f))
                }
            }
            update?.let { u ->
                item(key = "upd") { UpdateBanner(u.version, progress) { services.installUpdate(it, u) } }
            }
            item(key = "stats") {
                StatsCard(today, goal, yesterday, permHealth, permMissing, cloud.configured, cloud.connected, cloud.registration,
                    onPerms = { nav.navigate(Routes.PERMS) })
            }
            val list = rules
            if (list != null && list.isEmpty()) {
                item(key = "empty") { EmptyState { nav.navigate(Routes.GALLERY) { launchSingleTop = true } } }
            } else if (list != null) {
                item(key = "lbl") {
                    SectionLabel("${list.size} יישומונים · ${list.count { it.enabled }} פעילים", Modifier.padding(horizontal = 20.dp))
                }
                items(list, key = { it.id }) { r ->
                    RuleCard(
                        r, expanded = expanded == r.id,
                        onToggleExpand = { expanded = if (expanded == r.id) null else r.id },
                        onEnabled = { v -> scope.launch { services.setEnabled(r.id, v) } },
                        onEdit = { nav.navigate(Routes.builder(rule = r.id)) },
                        onDuplicate = {
                            scope.launch {
                                val now = System.currentTimeMillis()
                                services.saveRule(r.copy(id = UUID.randomUUID().toString(), name = r.name + " (עותק)", createdAt = now, updatedAt = now, lastRunAt = null, runCount = 0))
                            }
                        },
                        onDelete = { confirmDelete = r },
                        modifier = Modifier.padding(horizontal = 16.dp).animateItem(),
                    )
                }
            }
        }
        // FAB
        Box(
            Modifier.align(Alignment.BottomCenter).padding(bottom = barPadding().calculateBottomPadding() - 4.dp),
        ) {
            val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Row(
                Modifier.pressScale(src, 0.93f)
                    .shadow(20.dp, CircleShape, spotColor = c.accent, ambientColor = c.accent)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(c.accent, c.accent.copy(red = (c.accent.red + 0.15f).coerceAtMost(1f)))))
                    .clickable(src, null) { nav.navigate(Routes.builder()) }
                    .padding(horizontal = 26.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IfIcon("plus", Color.White, size = 24.dp, stroke = 2.6f)
                Spacer(Modifier.width(8.dp))
                Text("יישומון חדש", style = T.h3, color = Color.White)
            }
        }
    }

    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null }, containerColor = c.surface,
            title = { Text("למחוק את היישומון?", style = T.h2, color = c.text) },
            text = { Text("“${r.name}” יימחק לצמיתות.", style = T.body, color = c.muted) },
            confirmButton = { TextButton({ scope.launch { services.deleteRule(r.id) }; confirmDelete = null }) { Text("מחק", style = T.bodyBold, color = c.error) } },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("ביטול", style = T.bodyBold, color = c.muted) } },
        )
    }
}

/** "if" monogram on accent gradient (app logo). */
@Composable
fun LogoMark(size: androidx.compose.ui.unit.Dp) {
    val c = LocalIf.current
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.3f))
            .background(Brush.linearGradient(listOf(c.accent, Color(0xFF9B6CFF)))),
        contentAlignment = Alignment.Center,
    ) { IfIcon("if_logo", Color.White, size = size * 0.72f, stroke = 2.8f) }
}

@Composable
private fun StatsCard(today: Int, goal: Int, yesterday: Int, health: Float, missing: Int, cloudConf: Boolean, cloudConn: Boolean, cloudReg: String, onPerms: () -> Unit) {
    val c = LocalIf.current
    IfCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Ring(today.toFloat() / goal, c.accent, size = 86.dp, stroke = 9.dp) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$today", style = T.h2, color = c.text)
                    Text("היום", style = T.label, color = c.muted)
                }
            }
            Spacer(Modifier.width(14.dp))
            val hc = if (health >= 0.999f) c.success else if (health >= 0.5f) c.warning else c.error
            Box(Modifier.tap(onClick = onPerms)) {
                Ring(health, hc, size = 86.dp, stroke = 9.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${(health * 100).toInt()}%", style = T.h3, color = c.text)
                        Text("הרשאות", style = T.label, color = c.muted)
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (yesterday > 0) "אתמול: ${runsLabel(yesterday)}" else "יעד יומי: $goal", style = T.small, color = c.muted)
                Text(if (missing == 0) "כל ההרשאות תקינות" else "$missing הרשאות חסרות", style = T.smallBold, color = if (missing == 0) c.success else c.error)
                CloudChip(cloudConf, cloudConn, cloudReg)
            }
        }
    }
}

@Composable
fun CloudChip(configured: Boolean, connected: Boolean, registration: String = com.ibfix.ifbbb.Registration.REGISTERED) {
    val c = LocalIf.current
    val (txt, col) = when {
        !configured -> "ענן לא מוגדר" to c.muted
        registration == com.ibfix.ifbbb.Registration.OTHER_DEVICE -> "מכשיר אחר רשום — אפס זיווג" to c.error
        registration != com.ibfix.ifbbb.Registration.REGISTERED -> "ממתין לרישום" to c.warning
        connected -> "רשום בענן" to c.success
        else -> "ענן מנותק" to c.warning
    }
    val pulse = rememberInfiniteTransition(label = "cloud")
    val a by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "dot")
    Row(
        Modifier.clip(CircleShape).background(col.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(col.copy(alpha = if (connected) a else 1f)))
        Spacer(Modifier.width(6.dp))
        Text(txt, style = T.label, color = col)
    }
}

@Composable
private fun UpdateBanner(version: String, progress: Float?, onInstall: (android.app.Activity) -> Unit) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    IfCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = c.accent.copy(alpha = 0.14f)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile("download", c.accent, size = 44.dp, iconSize = 22.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("גרסה $version זמינה", style = T.bodyBold, color = c.text)
                Text(if (progress != null) "מוריד… ${(progress * 100).toInt()}%" else "עדכון מהיר, היישומונים נשמרים", style = T.small, color = c.muted)
            }
            if (progress == null) PillButton("עדכן", onClick = { ctx.findActivity()?.let(onInstall) })
        }
        AnimatedVisibility(progress != null) {
            val p by animateFloatAsState(progress ?: 0f, label = "up")
            Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp).height(6.dp).clip(CircleShape).background(c.surface2)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p).clip(CircleShape).background(c.accent))
            }
        }
    }
}

@Composable
private fun EmptyState(onGallery: () -> Unit) {
    val c = LocalIf.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val inf = rememberInfiniteTransition(label = "empty")
        val s by inf.animateFloat(0.94f, 1.06f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "s")
        Box(Modifier.scale(s)) { LogoMark(88.dp) }
        Spacer(Modifier.height(20.dp))
        Text("עוד אין יישומונים", style = T.h2, color = c.text)
        Spacer(Modifier.height(6.dp))
        Text("התחל מתבנית מוכנה בגלריה — לחיצה אחת והיא פועלת", style = T.body, color = c.muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        PillButton("לגלריה", onClick = onGallery, icon = "sparkle")
    }
}

@Composable
private fun RuleCard(
    r: Rule, expanded: Boolean, onToggleExpand: () -> Unit, onEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier,
) {
    val c = LocalIf.current
    val scope = rememberCoroutineScope()
    val cat = triggerCat(r.trigger)
    val col = catColor(cat)
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<HistoryEntry?>(null) }
    val pulse = remember { Animatable(0f) }
    val alpha by animateFloatAsState(if (r.enabled) 1f else 0.55f, label = "en")

    Box(modifier.fillMaxWidth()) {
        IfCard(Modifier.fillMaxWidth().animateContentSize(spring(stiffness = 500f)), onClick = onToggleExpand) {
            Row {
                Column(Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.alpha(alpha)) { IconTile(cat?.icon ?: "zap", col, size = 46.dp) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.name.ifBlank { ruleSummary(r) }, style = T.h3, color = c.text.copy(alpha = alpha), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(ruleSummary(r), style = T.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(10.dp))
                        IfSwitch(r.enabled, onEnabled, color = col)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        r.actions.take(5).forEach { a ->
                            val ac = actionCat(a)
                            Box(
                                Modifier.padding(end = 6.dp).size(28.dp).clip(RoundedCornerShape(9.dp)).background(catColor(ac).copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) { IfIcon(ac?.icon ?: "zap", catColor(ac), size = 16.dp) }
                        }
                        Spacer(Modifier.weight(1f))
                        if (r.isCloud) { Badge("ענן", c.accent, icon = "cloudclock"); Spacer(Modifier.width(6.dp)) }
                        Text(relativeTime(r.lastRunAt) + " · " + runsLabel(r.runCount), style = T.small, color = c.muted, maxLines = 1)
                    }
                    if (expanded) {
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            MenuBtn("edit", "ערוך", Modifier.weight(1f), onEdit)
                            MenuBtn("copy", "שכפל", Modifier.weight(1f), onDuplicate)
                            MenuBtn("trash", "מחק", Modifier.weight(1f), onDelete, tint = c.error)
                        }
                        Spacer(Modifier.height(8.dp))
                        val isButton = r.trigger.type == "button"
                        PillButton(
                            if (testing) "בודק…" else if (isButton) "לחץ על הכפתור" else "בדוק עכשיו",
                            icon = "play", color = col, modifier = Modifier.fillMaxWidth(), enabled = !testing,
                            onClick = {
                                testing = true; result = null
                                scope.launch {
                                    val res = runCatching {
                                        if (isButton) { EngineBridge.services.fireButton(r.id, "app"); HistoryEntry(ruleId = r.id, ok = true, trigger = "button-press") }
                                        else EngineBridge.services.testRun(r)
                                    }.getOrElse { HistoryEntry(ruleId = r.id, ok = false, error = it.message ?: "שגיאה") }
                                    result = res; testing = false
                                    pulse.snapTo(0f); pulse.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
                                    delay(5000); if (result === res) result = null
                                }
                            },
                        )
                    }
                    AnimatedVisibility(result != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                        val ok = result?.ok == true
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            IfIcon(if (ok) "check" else "alert", if (ok) c.success else c.error, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (ok && isButtonResult(result)) "הכפתור נלחץ — התוצאה תופיע בהיסטוריה" else if (ok) "בוצע בהצלחה" else "נכשל: " + (result?.error ?: "שגיאה לא ידועה"),
                                style = T.smallBold, color = if (ok) c.success else c.error,
                            )
                        }
                    }
                }
            }
        }
        // success / error pulse ring around the card
        val pv = pulse.value
        if (pv > 0f && pv < 1f && result != null) {
            val pc = if (result?.ok == true) c.success else c.error
            Box(Modifier.matchParentSize().drawBehind {
                val grow = 10.dp.toPx() * pv
                drawRoundRect(
                    pc.copy(alpha = (1f - pv) * 0.9f), topLeft = androidx.compose.ui.geometry.Offset(-grow, -grow),
                    size = androidx.compose.ui.geometry.Size(size.width + grow * 2, size.height + grow * 2),
                    cornerRadius = CornerRadius(22.dp.toPx() + grow), style = Stroke(3.dp.toPx()),
                )
            })
        }
    }
}


@Composable
private fun MenuBtn(icon: String, label: String, modifier: Modifier, onClick: () -> Unit, tint: Color = LocalIf.current.text) {
    val c = LocalIf.current
    Row(
        modifier.tap(onClick = onClick).clip(CircleShape).background(c.surface2).padding(vertical = 11.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        IfIcon(icon, tint, size = 18.dp)
        Spacer(Modifier.width(6.dp))
        Text(label, style = T.smallBold, color = tint)
    }
}

private fun isButtonResult(h: HistoryEntry?) = h?.trigger == "button-press"

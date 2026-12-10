package com.ibfix.ifbbb.ui.builder

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.ibfix.ifbbb.data.*
import com.ibfix.ifbbb.ui.*
import com.ibfix.ifbbb.ui.theme.CardShape
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface Target { data object Trig : Target; data class Act(val index: Int) : Target } // index -1 = new
sealed interface Step {
    val depth: Int
    data object Main : Step { override val depth = 0 }
    data class Cats(val target: Target) : Step { override val depth = 1 }
    data class Items(val target: Target, val cat: String) : Step { override val depth = 2 }
    data class Form(val target: Target, val item: String, val fromCats: Boolean) : Step { override val depth = 3 }
}

class BuilderState {
    var loaded by mutableStateOf(false)
    var editing = false
    var id = UUID.randomUUID().toString()
    var createdAt = System.currentTimeMillis()
    var enabled = true
    var lastRunAt: Long? = null
    var runCount = 0
    var trigger by mutableStateOf<Trigger?>(null)
    val actions = mutableStateListOf<Action>()
    var cond by mutableStateOf(Conditions())
    var name by mutableStateOf("")
    var nameTouched by mutableStateOf(false)
    var hint by mutableStateOf<String?>(null)
    var draft by mutableStateOf<Map<String, String>>(emptyMap())
    var step by mutableStateOf<Step>(Step.Main)

    fun load(r: Rule, asNew: Boolean) {
        if (!asNew) { id = r.id; createdAt = r.createdAt; enabled = r.enabled; lastRunAt = r.lastRunAt; runCount = r.runCount; editing = true }
        trigger = r.trigger; actions.clear(); actions.addAll(r.actions); cond = r.conditions
        name = r.name; nameTouched = r.name.isNotBlank()
    }

    val autoName get() = suggestName(trigger, actions)
    val effectiveName get() = if (nameTouched && name.isNotBlank()) name else autoName

    fun toRule(): Rule = Rule(
        id = id, name = effectiveName, enabled = enabled, trigger = trigger!!, conditions = cond, actions = actions.toList(),
        createdAt = createdAt, updatedAt = System.currentTimeMillis(), lastRunAt = lastRunAt, runCount = runCount,
    )
}

private fun templateHint(r: Rule): String? = when {
    r.trigger.type == "geofence" -> "בחר על המפה את המקום שלך (למשל הבית) — המיקום בתבנית הוא רק דוגמה"
    r.trigger.type == "bluetooth" -> "בחר את מכשיר ה־Bluetooth (למשל הרכב) מתוך המכשירים המוצמדים"
    r.trigger.type == "wifi" -> "הקלד את שם רשת ה־Wi-Fi של הבית, או לחץ על רשת נוכחית"
    r.actions.any { it.type in setOf("whatsapp", "send_sms", "dialer") && it.params["number"].isNullOrBlank() } -> "הוסף את מספר הטלפון בפעולה"
    else -> null
}

fun templateNeedsSetup(r: Rule) = templateHint(r) != null

@Composable
fun BuilderScreen(nav: NavController, ruleId: String?, templateId: String?) {
    val c = LocalIf.current
    val st = remember { BuilderState() }
    val scope = rememberCoroutineScope()
    val gate = rememberPermGate()
    LaunchedEffect(ruleId, templateId) {
        if (st.loaded) return@LaunchedEffect
        when {
            ruleId != null -> EngineBridge.repo.get(ruleId)?.let { st.load(it, asNew = false) }
            templateId != null -> Catalog.templates.firstOrNull { it.id == templateId }?.let { st.load(it.rule, asNew = true); st.hint = templateHint(it.rule) }
        }
        st.loaded = true
    }
    BackHandler(st.step != Step.Main) { st.step = up(st.step) }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        val step = st.step
        Header(
            title = when (step) {
                Step.Main -> if (st.editing) "עריכת יישומון" else "יישומון חדש"
                is Step.Cats -> if (step.target == Target.Trig) "אם…" else "אז…"
                is Step.Items -> if (step.target == Target.Trig) "בחר טריגר" else "בחר פעולה"
                is Step.Form -> (if (step.target == Target.Trig) Catalog.trigger(step.item) else Catalog.action(step.item))?.label ?: ""
            },
            onBack = { if (st.step == Step.Main) nav.popBackStack() else st.step = up(st.step) },
        )
        if (!st.loaded) return@Column
        AnimatedContent(
            step, Modifier.weight(1f),
            transitionSpec = {
                val fwd = targetState.depth > initialState.depth
                // RTL: forward slides in from the left
                (slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { if (fwd) -it / 2 else it / 2 } + fadeIn(tween(260))) togetherWith
                    (slideOutHorizontally(tween(260)) { if (fwd) it / 3 else -it / 3 } + fadeOut(tween(200)))
            },
            contentKey = { it.toString() }, label = "step",
        ) { s ->
            val pad = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            when (s) {
                Step.Main -> MainStep(st, onSave = {
                    val rule = st.toRule()
                    gate.run(rule) { scope.launch { EngineBridge.services.saveRule(rule); nav.popBackStack() } }
                })
                is Step.Cats -> CategoryGrid(
                    forTrigger = s.target == Target.Trig, cloudTrigger = st.trigger?.let { Catalog.isCloudTrigger(it.type) } == true, contentPadding = pad,
                ) { cat -> st.step = Step.Items(s.target, cat.id) }
                is Step.Items -> {
                    val cat = Catalog.category(s.cat)
                    val list = (if (s.target == Target.Trig) Catalog.triggers else Catalog.actions).filter { it.cat == s.cat }
                    ItemList(cat, list, s.target == Target.Trig, pad) { item ->
                        val existing = when (val t = s.target) {
                            Target.Trig -> st.trigger?.takeIf { it.type == item.id }?.params
                            is Target.Act -> st.actions.getOrNull(t.index)?.takeIf { it.type == item.id }?.params
                        }
                        st.draft = item.defaults.filterValues { it.isNotEmpty() } + (existing ?: emptyMap())
                        st.step = Step.Form(s.target, item.id, fromCats = true)
                    }
                }
                is Step.Form -> FormStep(st, s, pad)
            }
        }
    }
}

private fun up(s: Step): Step = when (s) {
    Step.Main -> Step.Main
    is Step.Cats -> Step.Main
    is Step.Items -> Step.Cats(s.target)
    is Step.Form -> if (s.fromCats) Step.Items(s.target, (if (s.target == Target.Trig) Catalog.trigger(s.item) else Catalog.action(s.item))?.cat ?: "") else Step.Main
}

@Composable
private fun MainStep(st: BuilderState, onSave: () -> Unit) {
    val c = LocalIf.current
    val trig = st.trigger
    val trigItem = trig?.let { Catalog.trigger(it.type) }
    val cloud = trigItem?.where == "cloud"
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        ) {
            st.hint?.let { h ->
                IfCard(Modifier.fillMaxWidth(), color = c.warning.copy(alpha = 0.14f)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        IfIcon("info", c.warning, size = 22.dp)
                        Spacer(Modifier.width(10.dp))
                        MixedText(h, T.smallBold, c.text)
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            // IF
            BigBlock(
                word = "אם", item = trigItem, params = trig?.params.orEmpty(), emptyText = "בחר מה יפעיל את היישומון",
                cloud = cloud,
                onClick = {
                    if (trig != null && trigItem != null) { st.draft = trig.params; st.step = Step.Form(Target.Trig, trig.type, fromCats = false) }
                    else st.step = Step.Cats(Target.Trig)
                },
            )
            Connector()
            // THEN
            if (st.actions.isEmpty()) {
                BigBlock(word = "אז", item = null, params = emptyMap(), emptyText = "בחר מה יקרה", cloud = false, onClick = { st.step = Step.Cats(Target.Act(-1)) })
            } else {
                Text("אז", style = T.display.copy(fontSize = 44.sp, fontWeight = FontWeight(900)), color = c.text, modifier = Modifier.padding(start = 6.dp, bottom = 6.dp))
                st.actions.forEachIndexed { i, a ->
                    key(i.toString() + a.type) {
                        ActionBlock(
                            a, i, st.actions.size,
                            onClick = { st.draft = a.params; st.step = Step.Form(Target.Act(i), a.type, fromCats = false) },
                            onUp = { if (i > 0) { val x = st.actions.removeAt(i); st.actions.add(i - 1, x) } },
                            onDown = { if (i < st.actions.size - 1) { val x = st.actions.removeAt(i); st.actions.add(i + 1, x) } },
                            onRemove = { st.actions.removeAt(i) },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                AddActionRow { st.step = Step.Cats(Target.Act(-1)) }
            }
            if (cloud) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth().clip(CardShape).background(c.accent.copy(alpha = 0.12f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    IfIcon("cloudclock", c.accent, size = 22.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("טריגרים בענן עשויים לפעול באיחור של עד כ־15 דקות", style = T.smallBold, color = c.text)
                }
            }
            Spacer(Modifier.height(18.dp))
            ConditionsSection(st)
            Spacer(Modifier.height(18.dp))
            SectionLabel("שם היישומון")
            IngredientTextField(
                st.effectiveName, { st.name = it; st.nameTouched = true }, ingredients = emptyList(), accent = c.accent,
                placeholder = "שם קצר שתזהה",
            )
        }
        // Save bar
        val ready = trig != null && st.actions.isNotEmpty()
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, c.bg.copy(alpha = 0.92f), c.bg)))
                .navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
        ) {
            PillButton(
                if (ready) "שמור יישומון" else if (trig == null) "בחר טריגר כדי להמשיך" else "הוסף פעולה כדי להמשיך",
                onClick = onSave, enabled = ready, big = true, icon = if (ready) "check" else null, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun Connector() {
    val c = LocalIf.current
    Box(Modifier.fillMaxWidth().height(26.dp)) {
        Box(Modifier.padding(start = 52.dp).width(4.dp).fillMaxHeight().clip(CircleShape).background(c.surface2))
    }
}

@Composable
private fun BigBlock(word: String, item: ItemDef?, params: Map<String, String>, emptyText: String, cloud: Boolean, onClick: () -> Unit) {
    val c = LocalIf.current
    val cat = catOf(item)
    val col = if (item != null) catColor(cat) else c.surface
    val fg = if (item != null) contentOn(col) else c.text
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val bg by animateColorAsState(col, tween(350), label = "blk")
    Box(
        Modifier.fillMaxWidth().pressScale(src, 0.97f).clip(CardShape)
            .background(if (item != null) Brush.linearGradient(listOf(bg, bg.copy(alpha = 0.78f))) else Brush.linearGradient(listOf(c.surface, c.surface)))
            .then(if (item == null) Modifier.drawBehind {
                drawRoundRect(
                    c.muted.copy(alpha = 0.45f), cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 12f))),
                )
            } else Modifier)
            .clickableNoIndication(src, onClick)
            .animateContentSize(spring(stiffness = 400f))
            .heightIn(min = 150.dp)
            .padding(22.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(word, style = T.display.copy(fontSize = 48.sp, fontWeight = FontWeight(900), lineHeight = 52.sp), color = fg)
                Spacer(Modifier.weight(1f))
                if (item == null) {
                    Box(Modifier.size(56.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                        IfIcon("plus", Color.White, size = 30.dp, stroke = 2.8f)
                    }
                } else {
                    if (cloud) {
                        Row(Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            IfIcon("cloudclock", fg, size = 14.dp); Spacer(Modifier.width(4.dp)); Text("ענן", style = T.label, color = fg)
                        }
                        Spacer(Modifier.width(10.dp))
                    }
                    IfIcon(cat?.icon ?: "zap", fg, size = 40.dp, stroke = 2.2f)
                }
            }
            Spacer(Modifier.height(10.dp))
            if (item == null) Text(emptyText, style = T.h3, color = c.muted)
            else {
                MixedText(item.label, T.h2, fg)
                val sum = paramsSummary(item, params)
                if (sum.isNotEmpty()) Text(sum, style = T.body, color = fg.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text("הקש לעריכה", style = T.label, color = fg.copy(alpha = 0.7f))
            }
        }
    }
}


@Composable
private fun ActionBlock(a: Action, i: Int, count: Int, onClick: () -> Unit, onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit) {
    val item = Catalog.action(a.type) ?: return
    val cat = catOf(item)
    val col = catColor(cat)
    val fg = contentOn(col)
    Row(
        Modifier.fillMaxWidth().tap(scale = 0.98f, onClick = onClick).clip(CardShape)
            .background(Brush.linearGradient(listOf(col, col.copy(alpha = 0.78f)))).padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IfIcon(cat?.icon ?: "zap", fg, size = 32.dp, stroke = 2.2f)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            MixedText(item.label, T.h3, fg)
            val sum = paramsSummary(item, a.params)
            if (sum.isNotEmpty()) Text(sum, style = T.small, color = fg.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (count > 1) {
            Column {
                SmallRound("chevron", fg, i > 0, rotate = 90f, onClick = onUp)
                Spacer(Modifier.height(4.dp))
                SmallRound("chevron", fg, i < count - 1, rotate = -90f, onClick = onDown)
            }
            Spacer(Modifier.width(6.dp))
        }
        SmallRound("x", fg, true, onClick = onRemove)
    }
}

@Composable
private fun SmallRound(icon: String, fg: Color, enabled: Boolean, rotate: Float = 0f, onClick: () -> Unit) {
    Box(
        Modifier.tap(enabled = enabled, scale = 0.85f, onClick = onClick).size(34.dp).clip(CircleShape).background(Color.Black.copy(alpha = if (enabled) 0.16f else 0.06f)),
        contentAlignment = Alignment.Center,
    ) { IfIcon(icon, fg.copy(alpha = if (enabled) 1f else 0.35f), size = 18.dp, modifier = Modifier.rotateCompat(rotate)) }
}

private fun Modifier.rotateCompat(deg: Float) = if (deg == 0f) this else this.rotate(deg)

@Composable
private fun AddActionRow(onClick: () -> Unit) {
    val c = LocalIf.current
    Row(
        Modifier.fillMaxWidth().tap(scale = 0.98f, onClick = onClick).clip(CardShape).background(c.surface)
            .drawBehind {
                drawRoundRect(c.muted.copy(alpha = 0.4f), cornerRadius = CornerRadius(22.dp.toPx()), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 12f))))
            }.padding(18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        IfIcon("plus", c.accent, size = 22.dp, stroke = 2.6f)
        Spacer(Modifier.width(8.dp))
        Text("הוסף עוד פעולה", style = T.bodyBold, color = c.accent)
    }
}

@Composable
private fun FormStep(st: BuilderState, s: Step.Form, pad: PaddingValues) {
    val c = LocalIf.current
    val isTrig = s.target == Target.Trig
    val item = (if (isTrig) Catalog.trigger(s.item) else Catalog.action(s.item)) ?: return
    val cat = catOf(item)
    val col = catColor(cat)
    val ingredients = st.trigger?.let { Catalog.trigger(it.type)?.ingredients }.orEmpty()
    val isNewAction = s.target is Target.Act && s.target.index < 0
    val missingLocation = item.fields.any { it.type == "location" && it.visible(st.draft, item.defaults) && st.draft[it.key].isNullOrBlank() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad)) {
        Row(
            Modifier.fillMaxWidth().clip(CardShape).background(Brush.linearGradient(listOf(col, col.copy(alpha = 0.75f)))).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IfIcon(cat?.icon ?: "zap", contentOn(col), size = 36.dp, stroke = 2.2f)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                MixedText(item.label, T.h3, contentOn(col))
                if (item.desc.isNotBlank()) MixedText(item.desc, T.small, contentOn(col).copy(alpha = 0.88f))
            }
        }
        if (isTrig && item.where == "cloud") {
            Spacer(Modifier.height(10.dp))
            Text("טריגרים בענן עשויים לפעול באיחור של עד כ־15 דקות", style = T.smallBold, color = c.accent, modifier = Modifier.padding(horizontal = 4.dp))
        }
        Spacer(Modifier.height(18.dp))
        item.fields.forEach { f ->
            AnimatedVisibility(f.visible(st.draft, item.defaults), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column {
                    FieldEditor(f, st.draft, { st.draft = it }, ingredients, col)
                    Spacer(Modifier.height(18.dp))
                }
            }
        }
        if (item.fields.isEmpty()) {
            Text("אין מה להגדיר — הכל מוכן.", style = T.body, color = c.muted, modifier = Modifier.padding(4.dp))
            Spacer(Modifier.height(18.dp))
        }
        PillButton(
            when { missingLocation -> "בחר מיקום כדי להמשיך"; isNewAction -> "הוסף פעולה"; else -> "שמור" },
            big = true, icon = "check", color = col, enabled = !missingLocation, modifier = Modifier.fillMaxWidth(),
            onClick = {
                val params = st.draft.filterKeys { k -> item.fields.any { f -> k == f.key || k.startsWith(f.key + "_") } }
                when (val t = s.target) {
                    Target.Trig -> st.trigger = Trigger(item.id, params)
                    is Target.Act -> if (t.index < 0 || t.index >= st.actions.size) st.actions.add(Action(item.id, params)) else st.actions[t.index] = Action(item.id, params)
                }
                st.step = Step.Main
            },
        )
        if (!s.fromCats) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("החלף", onClick = { st.step = Step.Cats(s.target) }, filled = false, icon = "refresh", color = c.text, modifier = Modifier.weight(1f))
                if (s.target is Target.Act) PillButton("הסר", onClick = {
                    if (s.target.index in st.actions.indices) st.actions.removeAt(s.target.index); st.step = Step.Main
                }, filled = false, icon = "trash", color = c.error, modifier = Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionsSection(st: BuilderState) {
    val c = LocalIf.current
    val cond = st.cond
    val active = listOf(cond.hoursFrom != null, cond.weekdays != null, cond.wifiSsid != null, cond.batteryAbove != null, cond.cooldownMin != null).count { it }
    var open by remember { mutableStateOf(active > 0) }
    IfCard(Modifier.fillMaxWidth().animateContentSize(spring(stiffness = 450f))) {
        Row(Modifier.fillMaxWidth().tap(scale = 0.99f) { open = !open }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            IfIcon("filter", c.accent, size = 22.dp)
            Spacer(Modifier.width(10.dp))
            Text("תנאים (לא חובה)", style = T.bodyBold, color = c.text, modifier = Modifier.weight(1f))
            if (active > 0) { Badge("$active פעילים", c.accent); Spacer(Modifier.width(8.dp)) }
            val rot by animateFloatAsState(if (open) 90f else 0f, label = "rot")
            IfIcon("chevron", c.muted, size = 20.dp, modifier = Modifier.rotateCompat(-rot))
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SwitchRow("רק בין השעות", cond.hoursFrom != null, c.accent) { on ->
                st.cond = if (on) cond.copy(hoursFrom = "08:00", hoursTo = "22:00") else cond.copy(hoursFrom = null, hoursTo = null)
            }
            if (cond.hoursFrom != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("מ־", style = T.bodyBold, color = c.muted)
                TimeButton(cond.hoursFrom, c.accent) { st.cond = st.cond.copy(hoursFrom = it) }
                Text("עד", style = T.bodyBold, color = c.muted)
                TimeButton(cond.hoursTo ?: "22:00", c.accent) { st.cond = st.cond.copy(hoursTo = it) }
            }
            SwitchRow("רק בימים מסוימים", cond.weekdays != null, c.accent) { on -> st.cond = cond.copy(weekdays = if (on) listOf(1, 2, 3, 4, 5) else null) }
            if (cond.weekdays != null) WeekdayChips(cond.weekdays.joinToString(","), c.accent) { v ->
                st.cond = st.cond.copy(weekdays = v.split(",").mapNotNull { it.toIntOrNull() })
            }
            SwitchRow("רק כשמחובר לרשת Wi-Fi", cond.wifiSsid != null, c.accent) { on -> st.cond = cond.copy(wifiSsid = if (on) "" else null) }
            if (cond.wifiSsid != null) SsidField(cond.wifiSsid, c.accent) { st.cond = st.cond.copy(wifiSsid = it) }
            SwitchRow("רק כשהסוללה מעל", cond.batteryAbove != null, c.accent, sub = cond.batteryAbove?.let { "$it%" }) { on -> st.cond = cond.copy(batteryAbove = if (on) 30 else null) }
            if (cond.batteryAbove != null) androidx.compose.material3.Slider(
                cond.batteryAbove.toFloat(), { st.cond = st.cond.copy(batteryAbove = (it / 5).toInt() * 5) }, valueRange = 5f..95f,
                colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent, inactiveTrackColor = c.surface2),
            )
            SwitchRow("המתנה בין הפעלות", cond.cooldownMin != null, c.accent, sub = cond.cooldownMin?.let { "לפחות $it דקות" }) { on -> st.cond = cond.copy(cooldownMin = if (on) 10 else null) }
            if (cond.cooldownMin != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 5, 10, 30, 60, 180, 720).forEach { m ->
                    Chip(if (m < 60) "$m דק׳" else "${m / 60} שע׳", cond.cooldownMin == m, { st.cond = st.cond.copy(cooldownMin = m) })
                }
            }
        }
    }
}

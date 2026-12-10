package com.ibfix.ifbbb.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.ibfix.ifbbb.PermStatus
import com.ibfix.ifbbb.data.Rule
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T

/** Runs `block` now and on every ON_RESUME (permission screens come back from system settings). */
@Composable
fun OnResume(block: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val cur by rememberUpdatedState(block)
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) cur() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

/** Gate: before saving a rule, walk the user through each missing permission (one sentence + "אשר"). */
class PermGate {
    var pending by mutableStateOf<List<String>>(emptyList())
    var index by mutableIntStateOf(0)
    internal var onDone: (() -> Unit)? = null
    fun run(rule: Rule, then: () -> Unit) {
        val missing = runCatching { EngineBridge.services.missingFor(rule) }.getOrDefault(emptyList())
        if (missing.isEmpty()) then() else { index = 0; onDone = then; pending = missing }
    }
    internal fun next() {
        if (index + 1 >= pending.size) { val d = onDone; pending = emptyList(); onDone = null; d?.invoke() } else index++
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberPermGate(): PermGate {
    val gate = remember { PermGate() }
    val c = LocalIf.current
    val ctx = LocalContext.current
    if (gate.pending.isNotEmpty()) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { gate.next() }, sheetState = sheet, containerColor = c.surface,
            dragHandle = null,
        ) {
            AnimatedContent(gate.index, transitionSpec = { (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith fadeOut() }, label = "perm") { i ->
                val id = gate.pending.getOrNull(i) ?: return@AnimatedContent
                val (name, why) = permLabel(id)
                Column(Modifier.fillMaxWidth().padding(24.dp).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Ring(0.25f + 0.75f * i / gate.pending.size.coerceAtLeast(1), c.warning, size = 72.dp) {
                        IfIcon("shield", c.warning, size = 30.dp)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("הרשאה ${i + 1} מתוך ${gate.pending.size}", style = T.label, color = c.muted)
                    Spacer(Modifier.height(6.dp))
                    MixedText(name, T.h2, c.text, align = TextAlign.Center)
                    Spacer(Modifier.height(10.dp))
                    MixedText(why.ifBlank { "היישומון צריך את זה כדי לעבוד." }, T.body, c.muted, align = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    PillButton("אשר", onClick = {
                        ctx.findActivity()?.let { EngineBridge.request(it, id) }
                        gate.next()
                    }, big = true, icon = "check", modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    PillButton("אחר כך", onClick = { gate.next() }, filled = false, color = c.muted, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
    return gate
}

@Composable
fun PermissionsScreen(nav: NavController) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    var list by remember { mutableStateOf<List<PermStatus>>(emptyList()) }
    OnResume { list = runCatching { EngineBridge.services.permissions() }.getOrDefault(emptyList()) }
    val granted = list.count { it.granted }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("הרשאות", onBack = { nav.popBackStack() }, subtitle = if (list.isEmpty()) null else "$granted מתוך ${list.size} מאושרות")
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("אין הרשאות להצגה כרגע", style = T.body, color = c.muted)
            }
            return@Column
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(list.sortedBy { (if (it.granted) 2 else 0) + (if (it.required) 0 else 1) }, key = { it.id }) { p ->
                IfCard(Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        val col = if (p.granted) c.success else if (p.required) c.error else c.muted
                        Ring(1f, col, size = 48.dp, stroke = 5.dp) {
                            IfIcon(if (p.granted) "check" else "x", col, size = 20.dp, stroke = 2.6f)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MixedText(p.label, T.bodyBold, c.text, modifier = Modifier.weight(1f, fill = false))
                                if (p.required && !p.granted) { Spacer(Modifier.width(8.dp)); Badge("נדרש", c.error) }
                            }
                            if (p.why.isNotBlank()) MixedText(p.why, T.small, c.muted)
                        }
                        if (!p.granted) {
                            Spacer(Modifier.width(10.dp))
                            PillButton("תקן", onClick = { ctx.findActivity()?.let { EngineBridge.request(it, p.id) } })
                        }
                    }
                }
            }
        }
    }
}

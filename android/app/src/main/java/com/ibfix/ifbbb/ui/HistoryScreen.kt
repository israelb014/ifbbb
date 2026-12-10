package com.ibfix.ifbbb.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ibfix.ifbbb.data.HistoryEntry
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T

@Composable
fun HistoryScreen() {
    val c = LocalIf.current
    val all by remember { EngineBridge.repo.history }.collectAsStateWithLifecycle(emptyList())
    var filter by remember { mutableIntStateOf(0) }
    val list = when (filter) { 1 -> all.filter { it.ok }; 2 -> all.filter { !it.ok }; else -> all }
    val ok = all.count { it.ok }
    val fail = all.size - ok
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(), bottom = barPadding().calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("היסטוריה", style = T.title, color = c.text, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp)) }
        item {
            IfCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    val rate = if (all.isEmpty()) 0f else ok.toFloat() / all.size
                    Ring(rate, if (fail == 0) c.success else if (rate > 0.8f) c.warning else c.error, size = 88.dp, stroke = 9.dp) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (all.isEmpty()) "—" else "${(rate * 100).toInt()}%", style = T.h3, color = c.text)
                            Text("הצלחה", style = T.label, color = c.muted)
                        }
                    }
                    Spacer(Modifier.width(18.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Stat(c.text, "${all.size}", "הפעלות ב־60 הימים האחרונים")
                        Stat(c.success, "$ok", "הצלחות")
                        Stat(c.error, "$fail", "כשלונות")
                    }
                }
            }
        }
        item {
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("הכל", filter == 0, { filter = 0 })
                Chip("הצלחות", filter == 1, { filter = 1 }, color = c.success, icon = "check")
                Chip("כשלונות", filter == 2, { filter = 2 }, color = c.error, icon = "x")
            }
        }
        if (list.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                IfIcon("history", c.muted, size = 48.dp)
                Spacer(Modifier.height(12.dp))
                Text(if (all.isEmpty()) "עוד לא היו הפעלות" else "אין רשומות בסינון הזה", style = T.h3, color = c.text)
                Text("כל הפעלה של יישומון תופיע כאן", style = T.body, color = c.muted, textAlign = TextAlign.Center)
            }
        }
        var lastDay = ""
        list.forEach { h ->
            val d = dayHeader(h.ts)
            if (d != lastDay) { lastDay = d; item(key = "d$d") { SectionLabel(d, Modifier.padding(top = 8.dp)) } }
            item(key = h.id) { HistoryRow(h, Modifier.animateItem()) }
        }
    }
}

@Composable
private fun Stat(col: androidx.compose.ui.graphics.Color, n: String, label: String) {
    val c = LocalIf.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(n, style = T.h3, color = col)
        Spacer(Modifier.width(8.dp))
        Text(label, style = T.small, color = c.muted)
    }
}

@Composable
private fun HistoryRow(h: HistoryEntry, modifier: Modifier) {
    val c = LocalIf.current
    val col = if (h.ok) c.success else c.error
    IfCard(modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(col.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                IfIcon(if (h.ok) "check" else "x", col, size = 18.dp, stroke = 2.6f)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(h.ruleName.ifBlank { "יישומון" }, style = T.bodyBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (h.test) { Spacer(Modifier.width(6.dp)); Badge("בדיקה", c.warning) }
                    Spacer(Modifier.width(6.dp))
                    val (dl, di) = when (h.device) { "cloud" -> "ענן" to "cloudclock"; "web" -> "מחשב" to "device_link"; else -> "טלפון" to "phone" }
                    Badge(dl, c.muted, di)
                }
                val trig = h.triggerLabel.ifBlank { h.trigger }
                if (trig.isNotBlank() || h.actions.isNotEmpty()) Text(
                    listOf(trig, h.actions.joinToString(", ")).filter { it.isNotBlank() }.joinToString(" ← "),
                    style = T.small, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (!h.error.isNullOrBlank()) Text(h.error, style = T.smallBold, color = c.error)
            }
            Spacer(Modifier.width(8.dp))
            Text(hhmm(h.ts), style = T.smallBold, color = c.muted)
        }
    }
}

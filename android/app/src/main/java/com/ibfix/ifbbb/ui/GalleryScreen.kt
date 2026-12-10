package com.ibfix.ifbbb.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Template
import com.ibfix.ifbbb.ui.builder.templateNeedsSetup
import com.ibfix.ifbbb.ui.theme.CardShape
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun GalleryScreen(nav: NavController) {
    val c = LocalIf.current
    val scope = rememberCoroutineScope()
    val gate = rememberPermGate()
    var added by remember { mutableStateOf(setOf<String>()) }
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
            bottom = barPadding().calculateBottomPadding(),
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(2) }) {
            Column(Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp)) {
                Text("גלריה", style = T.title, color = c.text)
                Text("${Catalog.templates.size} יישומונים מוכנים — לחיצה אחת והם פועלים", style = T.body, color = c.muted)
            }
        }
        items(Catalog.templates, key = { it.id }) { t ->
            TemplateCard(t, added = t.id in added, onActivate = {
                if (templateNeedsSetup(t.rule)) nav.navigate(Routes.builder(template = t.id))
                else {
                    val now = System.currentTimeMillis()
                    val rule = t.rule.copy(id = UUID.randomUUID().toString(), createdAt = now, updatedAt = now, lastRunAt = null, runCount = 0)
                    gate.run(rule) {
                        scope.launch {
                            EngineBridge.services.saveRule(rule)
                            added = added + t.id
                            delay(2500); added = added - t.id
                        }
                    }
                }
            })
        }
    }
}

@Composable
private fun TemplateCard(t: Template, added: Boolean, onActivate: () -> Unit) {
    val trig = Catalog.trigger(t.rule.trigger.type)
    val cat = catOf(trig)
    val col = catColor(cat)
    val fg = contentOn(col)
    val needs = templateNeedsSetup(t.rule)
    Column(
        Modifier.fillMaxWidth().height(232.dp).tap(scale = 0.96f, onClick = onActivate).clip(CardShape)
            .background(Brush.linearGradient(listOf(col, col.copy(alpha = 0.7f)), start = Offset.Zero, end = Offset(500f, 700f)))
            .drawBehind {
                drawCircle(Color.White.copy(alpha = 0.10f), radius = size.width * 0.55f, center = Offset(size.width * 0.05f, -size.height * 0.05f))
            }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IfIcon(cat?.icon ?: "zap", fg, size = 30.dp, stroke = 2.2f)
            Spacer(Modifier.width(6.dp))
            IfIcon("chevron", fg.copy(alpha = 0.6f), size = 14.dp)
            Spacer(Modifier.width(6.dp))
            t.rule.actions.take(2).forEach { a ->
                IfIcon(actionCat(a)?.icon ?: "zap", fg, size = 24.dp); Spacer(Modifier.width(4.dp))
            }
            Spacer(Modifier.weight(1f))
            if (trig?.where == "cloud") IfIcon("cloudclock", fg.copy(alpha = 0.85f), size = 18.dp)
        }
        Spacer(Modifier.height(12.dp))
        Text(t.name, style = T.h3, color = fg, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(t.desc, style = T.small, color = fg.copy(alpha = 0.85f), maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        AnimatedContent(added, label = "add", transitionSpec = { (scaleIn(spring(dampingRatio = 0.5f)) + fadeIn()) togetherWith fadeOut() }) { done ->
            Row(
                Modifier.clip(CircleShape).background(if (done) Color.White else Color.Black.copy(alpha = 0.2f)).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IfIcon(if (done) "check" else if (needs) "edit" else "play", if (done) Color(0xFF14A85A) else fg, size = 16.dp, stroke = 2.6f)
                Spacer(Modifier.width(6.dp))
                Text(if (done) "פועל" else if (needs) "התאם והפעל" else "הפעל", style = T.smallBold, color = if (done) Color(0xFF14A85A) else fg)
            }
        }
    }
}

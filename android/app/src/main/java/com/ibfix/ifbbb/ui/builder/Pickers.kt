package com.ibfix.ifbbb.ui.builder

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Category
import com.ibfix.ifbbb.data.ItemDef
import com.ibfix.ifbbb.ui.*
import com.ibfix.ifbbb.ui.theme.CardShape
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T

fun triggerCategories(): List<Category> = Catalog.categories.filter { cat -> Catalog.triggers.any { it.cat == cat.id } }
fun actionCategories(): List<Category> = Catalog.categories.filter { cat -> Catalog.actions.any { it.cat == cat.id } }
fun isCloudCategory(cat: Category) = Catalog.triggers.filter { it.cat == cat.id }.let { it.isNotEmpty() && it.all { t -> t.where == "cloud" } }

@Composable
fun CategoryGrid(forTrigger: Boolean, cloudTrigger: Boolean, contentPadding: PaddingValues, onPick: (Category) -> Unit) {
    val c = LocalIf.current
    val cats = if (forTrigger) triggerCategories() else actionCategories()
    LazyVerticalGrid(
        GridCells.Fixed(2), contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (!forTrigger && cloudTrigger) item(span = { GridItemSpan(2) }) {
            IfCard(Modifier.fillMaxWidth(), color = c.accent.copy(alpha = 0.12f)) {
                Row(Modifier.padding(16.dp)) {
                    IfIcon("cloudclock", c.accent, size = 22.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "הטריגר רץ בענן. פוש למכשירים נשלח ישירות מהענן; שאר הפעולות יבוצעו בטלפון כשהוא יקבל את האירוע.",
                        style = T.small, color = c.text,
                    )
                }
            }
        }
        items(cats, key = { it.id }) { cat -> CategoryTile(cat, cloud = forTrigger && isCloudCategory(cat), onClick = { onPick(cat) }) }
    }
}

@Composable
fun CategoryTile(cat: Category, cloud: Boolean, onClick: () -> Unit) {
    val col = catColor(cat)
    val fg = contentOn(col)
    Box(
        Modifier.tap(scale = 0.93f, onClick = onClick).height(124.dp).fillMaxWidth().clip(CardShape)
            .background(Brush.linearGradient(listOf(col, col.copy(alpha = 0.72f)), start = Offset(0f, 0f), end = Offset(400f, 500f)))
            .drawBehind {
                drawCircle(Color.White.copy(alpha = 0.10f), radius = size.width * 0.42f, center = Offset(size.width * 0.05f, size.height * 0.05f))
            }
            .padding(16.dp),
    ) {
        IfIcon(cat.icon, fg, size = 34.dp, stroke = 2.2f, modifier = Modifier.align(Alignment.TopStart))
        if (cloud) Row(
            Modifier.align(Alignment.TopEnd).clip(CircleShape).background(Color.Black.copy(alpha = 0.18f)).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IfIcon("cloudclock", fg, size = 12.dp, stroke = 2.4f); Spacer(Modifier.width(3.dp)); Text("ענן", style = T.label, color = fg)
        }
        MixedText(cat.label, T.h3, fg, modifier = Modifier.align(Alignment.BottomStart))
    }
}

@Composable
fun ItemList(cat: Category, items: List<ItemDef>, forTrigger: Boolean, contentPadding: PaddingValues, onPick: (ItemDef) -> Unit) {
    val c = LocalIf.current
    val col = catColor(cat)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(cat.icon, col, size = 56.dp, iconSize = 30.dp, radius = 18.dp)
                Spacer(Modifier.width(14.dp))
                MixedText(cat.label, T.h2, c.text)
            }
        }
        items(items, key = { it.id }) { it ->
            IfCard(Modifier.fillMaxWidth(), onClick = { onPick(it) }) {
                Row(Modifier.height(IntrinsicSize.Min).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(col))
                    Column(Modifier.weight(1f).padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MixedText(it.label, T.h3, c.text, modifier = Modifier.weight(1f))
                            if ((forTrigger && it.where == "cloud") || (!forTrigger && it.cloudCapable)) Badge("ענן", c.accent, "cloudclock")
                        }
                        if (it.desc.isNotBlank()) { Spacer(Modifier.height(4.dp)); MixedText(it.desc, T.small, c.muted) }
                    }
                    Box(Modifier.fillMaxHeight().padding(end = 14.dp), contentAlignment = Alignment.Center) { IfIcon("chevron", c.muted, size = 20.dp) }
                }
            }
        }
    }
}

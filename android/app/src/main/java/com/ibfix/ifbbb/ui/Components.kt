package com.ibfix.ifbbb.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ibfix.ifbbb.ui.theme.CardShape
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T

/** Screen background: bg color + accent radial glow (18% alpha) at top-center. */
fun Modifier.glow(bg: Color, accent: Color): Modifier = this
    .background(bg)
    .drawBehind {
        val r = size.width * 0.7f * 1.4f
        drawRect(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.18f), accent.copy(alpha = 0.06f), Color.Transparent),
                center = Offset(size.width / 2f, 0f), radius = r,
            ),
        )
    }

@Composable
fun Modifier.pressScale(source: MutableInteractionSource, pressed: Float = 0.95f): Modifier {
    val isPressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (isPressed) pressed else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "press")
    return this.scale(s)
}

/** Clickable with spring press-scale feedback and no ripple. */
@Composable
fun Modifier.tap(enabled: Boolean = true, scale: Float = 0.96f, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    return this.pressScale(src, scale).clickable(src, indication = null, enabled = enabled, onClick = onClick)
}

/** Ring indicator drawn with Canvas. */
@Composable
fun Ring(
    progress: Float, color: Color, modifier: Modifier = Modifier, size: Dp = 64.dp, stroke: Dp = 7.dp,
    track: Color = LocalIf.current.surface2, content: @Composable BoxScope.() -> Unit = {},
) {
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(900, easing = FastOutSlowInEasing), label = "ring")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = stroke.toPx()
            val inset = sw / 2
            val arcSize = Size(this.size.width - sw, this.size.height - sw)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(sw))
            if (p > 0f) drawArc(
                Brush.sweepGradient(listOf(color.copy(alpha = 0.75f), color, color.copy(alpha = 0.75f))),
                -90f, 360f * p, false, Offset(inset, inset), arcSize, style = Stroke(sw, cap = StrokeCap.Round),
            )
        }
        content()
    }
}

@Composable
fun IfCard(modifier: Modifier = Modifier, color: Color = LocalIf.current.surface, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalIf.current
    val m = modifier.clip(CardShape).background(color).border(1.dp, c.stroke, CardShape)
    Column(if (onClick != null) Modifier.tap(scale = 0.98f, onClick = onClick).then(m) else m, content = content)
}

fun contentOn(bg: Color): Color = if (bg.luminance() > 0.55f) Color(0xFF10131A) else Color.White

@Composable
fun PillButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: String? = null,
    color: Color = LocalIf.current.accent, filled: Boolean = true, enabled: Boolean = true, big: Boolean = false,
) {
    val c = LocalIf.current
    val fg = if (filled) contentOn(color) else color
    Row(
        modifier
            .tap(enabled = enabled, onClick = onClick)
            .clip(CircleShape)
            .background(if (filled) color.copy(alpha = if (enabled) 1f else 0.4f) else color.copy(alpha = 0.13f))
            .padding(horizontal = if (big) 26.dp else 18.dp, vertical = if (big) 16.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { IfIcon(icon, fg, size = if (big) 22.dp else 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(text, style = if (big) T.h3 else T.smallBold, color = fg)
    }
}

/** Custom on/off switch with spring knob. */
@Composable
fun IfSwitch(checked: Boolean, onChange: (Boolean) -> Unit, color: Color = LocalIf.current.accent) {
    val c = LocalIf.current
    val haptic = LocalHapticFeedback.current
    val pos by animateFloatAsState(if (checked) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 500f), label = "sw")
    val track by animateColorAsState(if (checked) color else c.surface2, tween(220), label = "swc")
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val knobW by animateDpAsState(if (pressed) 30.dp else 24.dp, spring(stiffness = 700f), label = "kw")
    Box(
        Modifier.size(56.dp, 32.dp).clip(CircleShape).background(track)
            .clickable(src, null) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onChange(!checked) }
            .padding(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val travel = maxWidth - knobW
            // RTL: "on" goes to the left (end) visually — offset from start.
            Box(
                Modifier.offset(x = travel * pos).size(knobW, 24.dp).clip(CircleShape)
                    .background(if (checked) Color.White else c.muted.copy(alpha = 0.9f)),
            )
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit, color: Color = LocalIf.current.accent, icon: String? = null, modifier: Modifier = Modifier) {
    val c = LocalIf.current
    val bg by animateColorAsState(if (selected) color else c.surface2, tween(200), label = "chip")
    val fg = if (selected) contentOn(color) else c.text
    Row(
        modifier.tap(onClick = onClick).clip(CircleShape).background(bg).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { IfIcon(icon, fg, size = 16.dp); Spacer(Modifier.width(6.dp)) }
        Text(text, style = T.smallBold, color = fg)
    }
}

/** Round icon tile in a category color. */
@Composable
fun IconTile(icon: String, color: Color, size: Dp = 48.dp, iconSize: Dp = 26.dp, radius: Dp = 16.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(radius))
            .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.78f)))),
        contentAlignment = Alignment.Center,
    ) { IfIcon(icon, contentOn(color), size = iconSize, stroke = 2.2f) }
}

@Composable
fun Badge(text: String, color: Color, icon: String? = null) {
    Row(
        Modifier.clip(CircleShape).background(color.copy(alpha = 0.16f)).padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { IfIcon(icon, color, size = 13.dp, stroke = 2.4f); Spacer(Modifier.width(4.dp)) }
        Text(text, style = T.label, color = color)
    }
}

/** Round icon button. */
@Composable
fun IconBtn(icon: String, onClick: () -> Unit, tint: Color = LocalIf.current.text, bg: Color = LocalIf.current.surface2, size: Dp = 44.dp) {
    Box(Modifier.tap(scale = 0.88f, onClick = onClick).size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        IfIcon(icon, tint, size = size * 0.5f)
    }
}

/**
 * Text that puts every English (Latin-script) term on its own line, as the user requested:
 * "פתח" / "Settings" / "ואז" ... Consecutive English words form one term.
 */
@Composable
fun MixedText(
    text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Start, maxLines: Int = Int.MAX_VALUE,
) {
    val lines = remember(text) { splitMixed(text) }
    if (lines.size <= 1) {
        Text(text, style = style, color = color, modifier = modifier, textAlign = align, maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    } else {
        Column(modifier, horizontalAlignment = when (align) { TextAlign.Center -> Alignment.CenterHorizontally; else -> Alignment.Start }) {
            lines.take(maxLines.coerceAtLeast(1) * 3).forEach {
                Text(it, style = style, color = color, textAlign = align)
            }
        }
    }
}

private val latin = Regex("[A-Za-z]")
fun splitMixed(text: String): List<String> {
    if (!latin.containsMatchIn(text)) return listOf(text)
    // split tokens; also split a Hebrew prefix glued with maqaf (ב־Waze) from the English part
    val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { tok ->
        val i = tok.indexOf('־')
        if (i in 0 until tok.length - 1 && latin.containsMatchIn(tok.substring(i + 1)) && !latin.containsMatchIn(tok.substring(0, i)))
            listOf(tok.substring(0, i + 1), tok.substring(i + 1)) else listOf(tok)
    }
    val out = mutableListOf<String>()
    var cur = StringBuilder(); var curEn: Boolean? = null
    fun flush() { if (cur.isNotEmpty()) out += cur.toString().trim(); cur = StringBuilder() }
    for (t in tokens) {
        val en = latin.containsMatchIn(t)
        if (curEn != null && en != curEn) flush()
        if (cur.isNotEmpty()) cur.append(' ')
        cur.append(t); curEn = en
    }
    flush()
    // glue stray punctuation-only lines (e.g. "—") onto the previous line
    val merged = mutableListOf<String>()
    for (l in out) if (merged.isNotEmpty() && !l.any { it.isLetterOrDigit() }) merged[merged.lastIndex] = merged.last() + " " + l else merged += l
    return merged
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = T.label, color = LocalIf.current.muted, modifier = modifier.padding(horizontal = 4.dp, vertical = 6.dp))
}

/** Screen header: big bold title, optional back (points right in RTL) and trailing content. */
@Composable
fun Header(title: String, onBack: (() -> Unit)? = null, subtitle: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    val c = LocalIf.current
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) { IconBtn("chevron_end", onBack, bg = c.surface2); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = if (onBack != null) T.h2 else T.title, color = c.text)
            if (subtitle != null) Text(subtitle, style = T.small, color = c.muted)
        }
        trailing()
    }
}

fun Modifier.clickableNoIndication(src: MutableInteractionSource, onClick: () -> Unit): Modifier =
    this.clickable(src, indication = null, onClick = onClick)

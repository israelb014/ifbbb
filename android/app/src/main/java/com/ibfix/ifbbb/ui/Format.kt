package com.ibfix.ifbbb.ui

import androidx.compose.ui.graphics.Color
import com.ibfix.ifbbb.data.Action
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Category
import com.ibfix.ifbbb.data.ItemDef
import com.ibfix.ifbbb.data.Rule
import com.ibfix.ifbbb.data.Trigger
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

val DayLetters = listOf("א", "ב", "ג", "ד", "ה", "ו", "ש")

fun catColor(cat: Category?): Color = Color(cat?.color ?: 0xFF6C8CFF)
fun catOf(item: ItemDef?): Category? = item?.let { runCatching { Catalog.category(it.cat) }.getOrNull() }
fun triggerCat(t: Trigger): Category? = catOf(Catalog.trigger(t.type))
fun actionCat(a: Action): Category? = catOf(Catalog.action(a.type))

fun relativeTime(ts: Long?, now: Long = System.currentTimeMillis()): String {
    if (ts == null || ts <= 0) return "עוד לא הופעל"
    val d = (now - ts) / 1000
    return when {
        d < 45 -> "ממש עכשיו"
        d < 120 -> "לפני דקה"
        d < 3600 -> "לפני ${d / 60} דקות"
        d < 7200 -> "לפני שעה"
        d < 86400 && isSameDay(ts, now) -> "לפני ${d / 3600} שעות"
        isYesterday(ts, now) -> "אתמול ב־" + hhmm(ts)
        d < 7 * 86400 -> "לפני ${(d / 86400).coerceAtLeast(2)} ימים"
        else -> SimpleDateFormat("d.M.yy", Locale.US).format(Date(ts))
    }
}

fun hhmm(ts: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))
fun dayStart(offsetDays: Int = 0): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    add(Calendar.DAY_OF_YEAR, offsetDays)
}.timeInMillis
private fun isSameDay(a: Long, b: Long): Boolean {
    val ca = Calendar.getInstance().apply { timeInMillis = a }; val cb = Calendar.getInstance().apply { timeInMillis = b }
    return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) && ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
}
private fun isYesterday(ts: Long, now: Long) = isSameDay(ts, now - 86400000L)

fun dayHeader(ts: Long): String {
    val now = System.currentTimeMillis()
    return when {
        isSameDay(ts, now) -> "היום"
        isYesterday(ts, now) -> "אתמול"
        else -> {
            val c = Calendar.getInstance().apply { timeInMillis = ts }
            val names = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")
            "יום " + names[c.get(Calendar.DAY_OF_WEEK) - 1] + " · " + SimpleDateFormat("d.M", Locale.US).format(Date(ts))
        }
    }
}

fun runsLabel(n: Int) = when (n) { 0 -> "אין הפעלות"; 1 -> "הפעלה אחת"; else -> "$n הפעלות" }

fun weekdaysText(v: String): String {
    val days = v.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.sorted()
    if (days.size == 7) return "כל יום"
    if (days == listOf(1, 2, 3, 4, 5)) return "א׳–ה׳"
    return days.joinToString(" ") { DayLetters[it - 1] + "׳" }
}

/** Short human summary of chosen params (select labels, times, places...). */
fun paramsSummary(item: ItemDef, params: Map<String, String>, max: Int = 3): String {
    val defs = item.defaults
    val parts = mutableListOf<String>()
    for (f in item.fields) {
        if (!f.visible(params, defs)) continue
        val v = params[f.key] ?: f.default
        if (v.isBlank()) continue
        val s = when (f.type) {
            "select" -> f.options.firstOrNull { it.first == v }?.second ?: v
            "switch" -> if (v == "true") f.label else null
            "weekdays" -> weekdaysText(v)
            "app" -> params[f.key + "_label"]?.takeIf { it.isNotBlank() } ?: v
            "location" -> v.split(",").getOrNull(3)?.takeIf { it.isNotBlank() } ?: "מיקום"
            "multiline", "text", "url" -> if (v.length > 28) v.take(26) + "…" else v
            "number" -> "${f.label} $v"
            else -> v
        }
        if (s != null) parts += s
        if (parts.size >= max) break
    }
    return parts.joinToString(" · ")
}

fun triggerText(t: Trigger): String {
    val item = Catalog.trigger(t.type) ?: return t.type
    val p = paramsSummary(item, t.params, 2)
    return if (p.isEmpty()) item.label else "${item.label} · $p"
}

fun ruleSummary(r: Rule): String {
    val tl = Catalog.trigger(r.trigger.type)?.label ?: r.trigger.type
    val al = r.actions.mapNotNull { Catalog.action(it.type)?.label }
    val acts = when (al.size) { 0 -> "…"; 1 -> al[0]; 2 -> al[0] + " ו" + al[1]; else -> al[0] + " ועוד ${al.size - 1}" }
    return "אם $tl, אז $acts"
}

fun suggestName(trigger: Trigger?, actions: List<Action>): String {
    val t = trigger?.let { Catalog.trigger(it.type)?.label } ?: return ""
    val a = actions.firstOrNull()?.let { Catalog.action(it.type)?.label } ?: return t
    return "$t — $a"
}

fun permLabel(id: String): Pair<String, String> {
    val raw = Catalog.permissionLabels[id] ?: when (id) {
        "samsung_never_sleeping" -> "אף פעם לא במצב שינה — כדי ש־Samsung לא תעצור את השירות ברקע"
        else -> id
    }
    val i = raw.indexOf(" — ")
    return if (i > 0) raw.substring(0, i) to raw.substring(i + 3) else raw to ""
}

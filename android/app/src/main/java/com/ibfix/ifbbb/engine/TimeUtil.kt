package com.ibfix.ifbbb.engine

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object TimeUtil {
    fun parseHm(s: String?): Pair<Int, Int>? {
        val m = Regex("^\\s*(\\d{1,2}):(\\d{2})\\s*$").find(s ?: return null) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h in 0..23 && mi in 0..59) h to mi else null
    }

    fun hm(ts: Long = System.currentTimeMillis()): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))
    fun date(ts: Long = System.currentTimeMillis()): String = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(ts))

    /** 1 = Sunday .. 7 = Saturday (same as Calendar.DAY_OF_WEEK). */
    fun weekday(ts: Long = System.currentTimeMillis()): Int = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.DAY_OF_WEEK)

    /** Inclusive start, exclusive end; overnight (from > to) supported; from == to means all day. */
    fun inHours(from: String?, to: String?, now: Long = System.currentTimeMillis()): Boolean {
        val f = parseHm(from); val t = parseHm(to)
        if (f == null && t == null) return true
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val cur = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val fm = f?.let { it.first * 60 + it.second } ?: 0
        val tm = t?.let { it.first * 60 + it.second } ?: (24 * 60)
        return when {
            fm == tm -> true
            fm < tm -> cur in fm until tm
            else -> cur >= fm || cur < tm
        }
    }

    fun parseDays(s: String?): Set<Int> = s.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()

    /** Next fire time strictly after [after] for a time trigger, or null (once in the past / invalid). */
    fun nextFire(params: Map<String, String>, after: Long): Long? {
        val mode = params["mode"] ?: "daily"
        if (mode == "interval") {
            val every = params["every"]?.trim()?.toDoubleOrNull()?.takeIf { it > 0 } ?: 30.0
            val ms = (every * (if (params["unit"] == "hour") 3_600_000.0 else 60_000.0)).toLong().coerceAtLeast(60_000L)
            return after + ms
        }
        val (h, m) = parseHm(params["time"] ?: "08:00") ?: return null
        val c = Calendar.getInstance().apply {
            timeInMillis = after; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        when (mode) {
            "once" -> {
                val d = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").find(params["date"].orEmpty().trim()) ?: return null
                c.set(d.groupValues[1].toInt(), d.groupValues[2].toInt() - 1, d.groupValues[3].toInt())
                return c.timeInMillis.takeIf { it > after }
            }
            "weekdays" -> {
                val days = parseDays(params["days"] ?: "1,2,3,4,5")
                if (days.isEmpty()) return null
                if (c.timeInMillis <= after) c.add(Calendar.DAY_OF_YEAR, 1)
                repeat(8) {
                    if (c.get(Calendar.DAY_OF_WEEK) in days) return c.timeInMillis
                    c.add(Calendar.DAY_OF_YEAR, 1)
                }
                return null
            }
            else -> { // daily
                if (c.timeInMillis <= after) c.add(Calendar.DAY_OF_YEAR, 1)
                return c.timeInMillis
            }
        }
    }
}

object Semver {
    private fun parse(v: String): Triple<List<Int>, Boolean, String> {
        val s = v.trim().removePrefix("v").removePrefix("V")
        val core = s.substringBefore('-').substringBefore('+')
        val nums = core.split('.').map { it.toIntOrNull() ?: 0 }.let { (it + listOf(0, 0, 0)).take(3) }
        val pre = s.substringAfter('-', "")
        return Triple(nums, pre.isNotEmpty(), pre)
    }

    /** true if [candidate] is a newer version than [current]. "0.0.0-dev" is older than everything released. */
    fun newer(candidate: String, current: String): Boolean {
        val (a, aPre, aTag) = parse(candidate)
        val (b, bPre, bTag) = parse(current)
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        if (aPre != bPre) return !aPre // release beats pre-release of same core
        return aPre && aTag > bTag
    }
}

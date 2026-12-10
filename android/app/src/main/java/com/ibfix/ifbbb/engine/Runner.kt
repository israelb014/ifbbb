package com.ibfix.ifbbb.engine

import android.content.Context
import android.net.wifi.WifiManager
import android.os.BatteryManager
import com.ibfix.ifbbb.data.Action
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Conditions
import com.ibfix.ifbbb.data.HistoryEntry
import com.ibfix.ifbbb.data.Repo
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** Which conditions to evaluate. */
enum class CondMode { ALL, WIFI_BATTERY, NONE }

/** Evaluates conditions, runs actions in order, logs history, updates counters, publishes history. */
class Runner(
    private val ctx: Context,
    private val repo: Repo,
    private val actions: ActionExecutor,
    private val publishHistory: (HistoryEntry) -> Unit,
    private val currentSsid: () -> String?,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun batteryLevel(): Int {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        return bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: -1
    }

    fun ssidNow(): String? = currentSsid() ?: runCatching {
        @Suppress("DEPRECATION")
        val s = ctx.applicationContext.getSystemService(WifiManager::class.java).connectionInfo?.ssid
        cleanSsid(s)
    }.getOrNull()

    /** null if all pass, otherwise a short Hebrew reason (not logged; for debugging/tests). */
    fun checkConditions(c: Conditions, lastRunAt: Long?, mode: CondMode, now: Long = System.currentTimeMillis()): String? {
        if (mode == CondMode.NONE) return null
        if (mode == CondMode.ALL) {
            if (!TimeUtil.inHours(c.hoursFrom, c.hoursTo, now)) return "מחוץ לשעות"
            c.weekdays?.takeIf { it.isNotEmpty() }?.let { if (TimeUtil.weekday(now) !in it) return "יום לא מתאים" }
            c.cooldownMin?.takeIf { it > 0 }?.let { cd ->
                if (lastRunAt != null && now - lastRunAt < cd * 60_000L) return "בהמתנה"
            }
        }
        c.wifiSsid?.trim()?.takeIf { it.isNotEmpty() }?.let { want ->
            if (!want.equals(ssidNow(), ignoreCase = true)) return "לא מחובר ל־$want"
        }
        c.batteryAbove?.let { min -> val lvl = batteryLevel(); if (lvl in 0..100 && lvl <= min) return "סוללה נמוכה" }
        return null
    }

    /**
     * Run [rule] with [ingredients]. Returns the history entry, or null when skipped by conditions.
     * [actionsOverride]/[triggerType] are used for cloud "fire" messages.
     */
    suspend fun run(
        rule: Rule,
        ingredients: Map<String, String>,
        mode: CondMode = CondMode.ALL,
        test: Boolean = false,
        actionsOverride: List<Action>? = null,
        triggerType: String = rule.trigger.type,
    ): HistoryEntry? {
        val lock = locks.getOrPut(rule.id) { Mutex() }
        val fresh = if (test) rule else (repo.get(rule.id) ?: rule)
        val now = System.currentTimeMillis()
        // Conditions + bookkeeping under a per-rule lock so cooldown can't be raced by duplicate events.
        val proceed = lock.withLock {
            val cur = if (test) fresh else (repo.get(rule.id) ?: fresh)
            if (!test && checkConditions(cur.conditions, cur.lastRunAt, mode, now) != null) return@withLock false
            if (!test && repo.get(rule.id) != null) {
                repo.save(cur.copy(lastRunAt = now, runCount = cur.runCount + 1), notify = false)
            }
            true
        }
        if (!proceed) return null

        val list = actionsOverride ?: fresh.actions
        val errors = mutableListOf<String>()
        for (a in list) {
            val err = try {
                // Wrap so a successful action (null) is distinguishable from a timeout (null from withTimeoutOrNull).
                val res = withTimeoutOrNull(150_000) { Result.success(actions.execute(a, ingredients)) }
                if (res == null) "הפעולה לקחה יותר מדי זמן" else res.getOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "שגיאה לא צפויה: ${e.message ?: e.javaClass.simpleName}"
            }
            if (err != null) errors += err
        }
        val entry = HistoryEntry(
            ts = now,
            ruleId = fresh.id,
            ruleName = fresh.name,
            device = "android",
            trigger = triggerType,
            triggerLabel = Catalog.trigger(triggerType)?.label ?: triggerType,
            actions = list.map { Catalog.action(it.type)?.label ?: it.type },
            ok = errors.isEmpty(),
            error = errors.takeIf { it.isNotEmpty() }?.joinToString("; "),
            test = test,
        )
        runCatching { repo.addHistory(entry) }
        publishHistory(entry)
        return entry
    }

    companion object {
        fun cleanSsid(s: String?): String? {
            val v = s?.trim()?.removeSurrounding("\"") ?: return null
            return if (v.isEmpty() || v == "<unknown ssid>" || v == "0x") null else v
        }

        /** Sample values for test runs, keyed by the trigger's catalog ingredients. */
        fun sampleIngredients(triggerType: String): Map<String, String> {
            val def = Catalog.trigger(triggerType) ?: return emptyMap()
            return def.ingredients.associate { (k, label) ->
                k to when (k) {
                    "time" -> TimeUtil.hm()
                    "date" -> TimeUtil.date()
                    "source" -> "בדיקה"
                    "battery" -> "50"
                    else -> "($label)"
                }
            }
        }
    }
}

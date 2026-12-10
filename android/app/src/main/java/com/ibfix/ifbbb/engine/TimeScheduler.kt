package com.ibfix.ifbbb.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.ibfix.ifbbb.data.Repo
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Time triggers via AlarmManager. Per rule we persist "paramsHash|nextMs" in kv "alarm_<id>" so that
 * re-arming after unrelated rule edits does not shift interval schedules.
 */
class TimeScheduler(private val ctx: Context, private val repo: Repo) {
    private val am = ctx.getSystemService(AlarmManager::class.java)
    private val mutex = Mutex()

    fun canExact(): Boolean = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()

    private fun pi(ruleId: String, flags: Int): PendingIntent? {
        val i = Intent(ctx, AlarmReceiver::class.java)
            .setAction(ACTION).setData(Uri.parse("ifbbb://alarm/$ruleId")).putExtra(EXTRA_RULE, ruleId)
        return PendingIntent.getBroadcast(ctx, 0, i, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun sig(r: Rule) = r.trigger.params.toSortedMap().toString().hashCode().toString()

    suspend fun rescheduleAll() = mutex.withLock {
        val rules = repo.all()
        val timeRules = rules.filter { it.enabled && it.trigger.type == "time" }
        val wanted = timeRules.map { it.id }.toSet()
        // cancel stale
        repo.kv(KEY_IDS).orEmpty().split(',').filter { it.isNotBlank() && it !in wanted }.forEach { id ->
            pi(id, PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it); it.cancel() }
            repo.kv("alarm_$id", "")
        }
        val now = System.currentTimeMillis()
        for (r in timeRules) {
            val stored = repo.kv("alarm_${r.id}").orEmpty().split('|')
            val keep = stored.size == 2 && stored[0] == sig(r) && (stored[1].toLongOrNull() ?: 0) > now
            val next = if (keep) stored[1].toLong() else TimeUtil.nextFire(r.trigger.params, now)
            arm(r, next)
        }
        repo.kv(KEY_IDS, wanted.joinToString(","))
    }

    /** After a fire: compute the next occurrence from now and arm it. */
    suspend fun rescheduleAfterFire(r: Rule) = mutex.withLock {
        arm(r, if (r.enabled) TimeUtil.nextFire(r.trigger.params, System.currentTimeMillis() + 1000) else null)
    }

    private suspend fun arm(r: Rule, next: Long?) {
        val p = pi(r.id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        if (next == null) {
            am.cancel(p); repo.kv("alarm_${r.id}", ""); return
        }
        try {
            if (canExact()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, p)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, p)
        }
        repo.kv("alarm_${r.id}", "${sig(r)}|$next")
    }

    companion object {
        const val ACTION = "com.ibfix.ifbbb.ALARM"
        const val EXTRA_RULE = "ruleId"
        private const val KEY_IDS = "alarm_ids"
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(TimeScheduler.EXTRA_RULE) ?: return
        Engine.async(this) { it.onAlarm(id) }
    }
}

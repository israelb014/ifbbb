package com.ibfix.ifbbb.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey val id: String,
    val json: String,       // full Rule JSON
    val enabled: Boolean,
    val cloud: Boolean,
    val sort: Long,
)

@Entity(tableName = "history", indices = [Index("ts")])
data class HistoryEntity(@PrimaryKey val id: String, val ts: Long, val ruleId: String, val json: String)

@Entity(tableName = "kv")
data class KvEntity(@PrimaryKey val k: String, val v: String)

@Dao
interface IfDao {
    @Query("SELECT * FROM rules ORDER BY sort DESC") fun rulesFlow(): Flow<List<RuleEntity>>
    @Query("SELECT * FROM rules ORDER BY sort DESC") suspend fun rules(): List<RuleEntity>
    @Query("SELECT * FROM rules WHERE id = :id") suspend fun rule(id: String): RuleEntity?
    @Upsert suspend fun upsert(r: RuleEntity)
    @Query("DELETE FROM rules WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM rules WHERE cloud = 1") suspend fun deleteCloud()

    @Query("SELECT * FROM history ORDER BY ts DESC LIMIT :limit") fun historyFlow(limit: Int = 1000): Flow<List<HistoryEntity>>
    @Upsert suspend fun addHistory(h: HistoryEntity)
    @Query("DELETE FROM history WHERE ts < :before") suspend fun pruneHistory(before: Long)
    @Query("DELETE FROM history") suspend fun clearHistory()
    @Query("SELECT COUNT(*) FROM history WHERE ts >= :since") fun countSince(since: Long): Flow<Int>

    @Query("SELECT v FROM kv WHERE k = :k") suspend fun get(k: String): String?
    @Upsert suspend fun put(kv: KvEntity)
}

@Database(entities = [RuleEntity::class, HistoryEntity::class, KvEntity::class], version = 1, exportSchema = false)
abstract class IfDb : RoomDatabase() {
    abstract fun dao(): IfDao
    companion object {
        @Volatile private var inst: IfDb? = null
        fun get(ctx: Context): IfDb = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, IfDb::class.java, "ifbbb.db").build().also { inst = it }
        }
    }
}

/** Single access point for rules/history. Listeners get notified on any rule change (engine re-arms triggers, re-publishes cloud set). */
class Repo(ctx: Context) {
    val dao = IfDb.get(ctx).dao()
    private val listeners = mutableListOf<suspend (Rule?) -> Unit>()
    fun onRulesChanged(l: suspend (Rule?) -> Unit) { synchronized(listeners) { listeners += l } }
    private suspend fun changed(r: Rule?) { synchronized(listeners) { listeners.toList() }.forEach { runCatching { it(r) } } }

    val rules: Flow<List<Rule>> = dao.rulesFlow().map { l -> l.mapNotNull { decode(it.json) } }
    val history: Flow<List<HistoryEntry>> = dao.historyFlow().map { l -> l.mapNotNull { runCatching { IfJson.decodeFromString(HistoryEntry.serializer(), it.json) }.getOrNull() } }
    fun runsSince(ts: Long) = dao.countSince(ts)

    suspend fun all(): List<Rule> = dao.rules().mapNotNull { decode(it.json) }
    suspend fun get(id: String): Rule? = dao.rule(id)?.let { decode(it.json) }

    /** Save (insert/update). notify=false is used for bookkeeping (lastRunAt/runCount) so it does not trigger re-publish. */
    suspend fun save(r: Rule, notify: Boolean = true) {
        val existing = dao.rule(r.id)
        dao.upsert(RuleEntity(r.id, IfJson.encodeToString(Rule.serializer(), r), r.enabled, r.isCloud, existing?.sort ?: r.createdAt))
        if (notify) changed(r)
    }
    suspend fun delete(id: String) { dao.delete(id); changed(null) }
    suspend fun replaceCloudRules(list: List<Rule>) {
        // keep local run counters of cloud rules
        val old = all().filter { it.isCloud }.associateBy { it.id }
        dao.deleteCloud()
        list.forEach { r ->
            val o = old[r.id]
            val merged = if (o != null) r.copy(lastRunAt = o.lastRunAt ?: r.lastRunAt, runCount = maxOf(o.runCount, r.runCount)) else r
            dao.upsert(RuleEntity(merged.id, IfJson.encodeToString(Rule.serializer(), merged), merged.enabled, true, merged.createdAt))
        }
        changed(null)
    }
    suspend fun addHistory(h: HistoryEntry) {
        dao.addHistory(HistoryEntity(h.id, h.ts, h.ruleId, IfJson.encodeToString(HistoryEntry.serializer(), h)))
        dao.pruneHistory(System.currentTimeMillis() - 60L * 24 * 3600 * 1000)
    }
    suspend fun kv(k: String) = dao.get(k)
    suspend fun kv(k: String, v: String) = dao.put(KvEntity(k, v))

    private fun decode(s: String) = runCatching { IfJson.decodeFromString(Rule.serializer(), s) }.getOrNull()
}

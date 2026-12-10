package com.ibfix.ifbbb.engine

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.ibfix.ifbbb.*
import com.ibfix.ifbbb.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// STUB — engine agent replaces this with the real implementation.
class EngineServices(private val ctx: Context, private val repo: Repo) : AppServices {
    override suspend fun saveRule(rule: Rule) = repo.save(rule.copy(updatedAt = System.currentTimeMillis()))
    override suspend fun deleteRule(id: String) = repo.delete(id)
    override suspend fun setEnabled(id: String, enabled: Boolean) { repo.get(id)?.let { repo.save(it.copy(enabled = enabled)) } }
    override suspend fun testRun(rule: Rule) = HistoryEntry(ruleId = rule.id, ruleName = rule.name, test = true)
    override suspend fun fireButton(ruleId: String, source: String) {}
    override suspend fun exportRules(uri: Uri) = 0
    override suspend fun importRules(uri: Uri) = 0
    override fun permissions() = emptyList<PermStatus>()
    override fun missingFor(rule: Rule) = emptyList<String>()
    override fun requestPermission(activity: Activity, id: String) {}
    override val cloudStatus: StateFlow<CloudStatus> = MutableStateFlow(CloudStatus(false, false, null, null))
    override fun pairingCode() = ""
    override suspend fun republishCloud() {}
    override val update: StateFlow<UpdateInfo?> = MutableStateFlow(null)
    override suspend fun checkUpdate(): UpdateInfo? = null
    override fun installUpdate(activity: Activity, info: UpdateInfo) {}
    override val updateProgress: StateFlow<Float?> = MutableStateFlow(null)
    override fun ensureServiceRunning(context: Context) {}
}

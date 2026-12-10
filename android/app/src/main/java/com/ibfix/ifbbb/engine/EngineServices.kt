package com.ibfix.ifbbb.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.ibfix.ifbbb.AppServices
import com.ibfix.ifbbb.CloudStatus
import com.ibfix.ifbbb.IfbbbApp
import com.ibfix.ifbbb.PermStatus
import com.ibfix.ifbbb.UpdateInfo
import com.ibfix.ifbbb.WebInfo
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.ibfix.ifbbb.data.ExportFile
import com.ibfix.ifbbb.data.HistoryEntry
import com.ibfix.ifbbb.data.IfJson
import com.ibfix.ifbbb.data.Repo
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

/** Global access for receivers/services/workers. */
object Engine {
    fun get(): EngineServices? = runCatching { IfbbbApp.instance.services as? EngineServices }.getOrNull()

    /** Run [block] from a BroadcastReceiver with goAsync (bounded to ~9s; work launched elsewhere continues). */
    fun async(r: BroadcastReceiver, block: suspend (EngineServices) -> Unit) {
        val e = get() ?: return
        val pending = r.goAsync()
        e.scope.launch {
            try { withTimeoutOrNull(9_000) { block(e) } } catch (t: Throwable) { Log.w("ifbbb", "receiver", t) } finally { runCatching { pending.finish() } }
        }
    }
}

class EngineServices(ctx: Context, private val repo: Repo) : AppServices {
    private val app: Context = ctx.applicationContext

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t -> Log.e("ifbbb", "engine", t) })

    // ---- device id ----
    @Volatile private var deviceIdCache: String? = null
    private val idMutex = Mutex()
    suspend fun deviceId(): String = deviceIdCache ?: idMutex.withLock {
        deviceIdCache ?: (repo.kv("device_id") ?: UUID.randomUUID().toString().also { repo.kv("device_id", it) }).also { deviceIdCache = it }
    }

    // ---- components ----
    @Volatile var hub: TriggerHub? = null
    @Volatile internal var service: IfService? = null
    val cloud = Cloud(app, repo, scope, this)
    val updater = Updater(app, scope)
    val scheduler = TimeScheduler(app, repo)
    private val executor = ActionExecutor(app) { deviceId() }
    val runner = Runner(app, repo, executor, { cloud.publishHistory(it) }, { hub?.currentSsid })

    @Volatile var rulesCache: List<Rule> = emptyList(); private set
    @Volatile private var samsungConfirmed = false

    init {
        Notif.ensureChannels(app)
        (app as? Application)?.let { ActivityStarter.install(it) }
        ActivityStarter.onAppForeground = { onForeground() }
        repo.onRulesChanged { onRulesChanged() }
        scope.launch {
            repo.rules.collect { list ->
                rulesCache = list
                service?.refresh(list)
                com.ibfix.ifbbb.ui.widget.ButtonWidget.refresh(app)
            }
        }
        scope.launch {
            reloadSamsung()
            deviceId()
            runCatching { cloud.ensureRegistered() } // first launch: generate device keys + publish `register`
            runCatching { scheduler.rescheduleAll() }
            runCatching { Workers.scheduleDaily(app) }
            updater.check()
        }
    }

    suspend fun repoKv(k: String) = repo.kv(k)
    suspend fun repoKv(k: String, v: String) = repo.kv(k, v)

    // ---- change handling ----
    private var changeJob: Job? = null
    private fun onRulesChanged() {
        changeJob?.cancel()
        changeJob = scope.launch {
            delay(300)
            runCatching { scheduler.rescheduleAll() }
            val all = repo.all()
            hub?.reconfigure(all)
            service?.refresh(all)
            cloud.rulesChanged()
        }
    }

    fun onPermissionsChanged() {
        scope.launch {
            reloadSamsung()
            val all = repo.all()
            hub?.reconfigure(all)
            service?.refresh(all)
            runCatching { scheduler.rescheduleAll() }
        }
    }

    private fun onForeground() {
        ensureServiceRunning(app)
        cloud.onForeground()
        onPermissionsChanged()
    }

    // ---- dispatch ----
    /** Fire all enabled rules of [type] whose matcher returns ingredients. */
    fun dispatch(type: String, matcher: (Rule) -> Map<String, String>?) {
        scope.launch { dispatchAndWait(type, matcher) }
    }

    suspend fun dispatchAndWait(type: String, matcher: (Rule) -> Map<String, String>?) {
        val jobs = repo.all().filter { it.enabled && it.trigger.type == type }.mapNotNull { r ->
            val ing = try { matcher(r) } catch (e: Exception) { null } ?: return@mapNotNull null
            scope.launch { runner.run(r, ing) }
        }
        jobs.joinAll()
    }

    fun fireRule(r: Rule, ingredients: Map<String, String>) {
        scope.launch { runner.run(r, ingredients) }
    }

    suspend fun onAlarm(ruleId: String) {
        val r = repo.get(ruleId) ?: return
        if (!r.enabled || r.trigger.type != "time") return
        val job = scope.launch { runner.run(r, mapOf("time" to TimeUtil.hm(), "date" to TimeUtil.date())) }
        scheduler.rescheduleAfterFire(r)
        job.join()
    }

    fun appLabel(pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    // ================= AppServices =================
    override suspend fun saveRule(rule: Rule) = repo.save(rule.copy(updatedAt = System.currentTimeMillis()))

    override suspend fun deleteRule(id: String) = repo.delete(id)

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        repo.get(id)?.let { repo.save(it.copy(enabled = enabled, updatedAt = System.currentTimeMillis())) }
    }

    override suspend fun testRun(rule: Rule): HistoryEntry =
        runner.run(rule, Runner.sampleIngredients(rule.trigger.type), CondMode.NONE, test = true)
            ?: HistoryEntry(ruleId = rule.id, ruleName = rule.name, ok = false, error = "הבדיקה לא רצה", test = true)

    override suspend fun fireButton(ruleId: String, source: String) {
        val r = repo.get(ruleId) ?: return
        if (!r.enabled || r.trigger.type != "button") return
        val src = when (source) {
            "app" -> "אפליקציה"; "widget" -> "ווידג׳ט"; "tile" -> "אריח הגדרות מהירות"; "web" -> "מחשב"; else -> source
        }
        runner.run(r, mapOf("time" to TimeUtil.hm(), "source" to src))
    }

    override suspend fun exportRules(uri: Uri): Int = withContext(Dispatchers.IO) {
        val rules = repo.all()
        val json = IfJson.encodeToString(ExportFile.serializer(), ExportFile(rules = rules))
        app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            ?: throw java.io.IOException("cannot open")
        rules.size
    }

    /** Merges by id (existing ids are updated). Returns imported count; 0 if the file is not a valid ifbbb export. */
    override suspend fun importRules(uri: Uri): Int = withContext(Dispatchers.IO) {
        val text = app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@withContext 0
        val rules = runCatching { IfJson.decodeFromString(ExportFile.serializer(), text).rules }.getOrNull()
            ?: runCatching { IfJson.decodeFromString(ListSerializer(Rule.serializer()), text) }.getOrNull()
            ?: return@withContext 0
        var n = 0
        for (r in rules) {
            if (r.id.isBlank() || r.trigger.type.isBlank()) continue
            repo.save(r.copy(updatedAt = System.currentTimeMillis()))
            n++
        }
        n
    }

    /** Also honours the UI's own kv key "samsung_confirmed". */
    private suspend fun reloadSamsung() {
        samsungConfirmed = repo.kv(KEY_SAMSUNG) == "1" || repo.kv("samsung_confirmed") == "1"
    }

    override fun permissions(): List<PermStatus> {
        scope.launch { reloadSamsung() }
        return Perms.all(app, rulesCache, samsungConfirmed)
    }

    override fun missingFor(rule: Rule): List<String> =
        Perms.neededBy(rule).filter { !Perms.granted(app, it, samsungConfirmed) }

    override fun requestPermission(activity: Activity, id: String) {
        PermissionRequester.requestFrom(activity, id)
    }

    override val cloudStatus: StateFlow<CloudStatus> get() = cloud.status
    override suspend fun createPairingCode(): String = cloud.createPairingCode()
    override val webs: StateFlow<List<WebInfo>> by lazy {
        cloud.webs.map { l -> l.map { WebInfo(it.kid, it.name, it.addedAt, it.revoked) } }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }
    override suspend fun revokeWeb(kid: String) = cloud.revokeWeb(kid)
    override suspend fun republishCloud() { cloud.publishRules() }
    override suspend fun deviceKid(): String = cloud.deviceKid()
    override suspend fun requestPairingReset(): Boolean = cloud.requestReset()
    override suspend fun confirmPairingReset(code: String): Boolean = cloud.confirmReset(code)
    override suspend fun refreshRegistration(): String = cloud.refreshRegistration()

    override val update: StateFlow<UpdateInfo?> get() = updater.update
    override suspend fun checkUpdate(): UpdateInfo? = updater.check()
    override fun installUpdate(activity: Activity, info: UpdateInfo) = updater.install(activity, info)
    override val updateProgress: StateFlow<Float?> get() = updater.progress

    override fun ensureServiceRunning(context: Context) {
        try {
            ContextCompat.startForegroundService(context.applicationContext, Intent(context.applicationContext, IfService::class.java))
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (started from background) or similar: retried on next app open/boot.
            Log.w("ifbbb", "service start", e)
        }
    }

    override fun installedApps(): List<Pair<String, String>> {
        val pm = app.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != app.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    @SuppressLint("MissingPermission")
    override fun pairedDevices(): List<Pair<String, String>> {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return emptyList()
        return try {
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
            adapter.bondedDevices.orEmpty().map { (it.name ?: it.address) to it.address }.sortedBy { it.first.lowercase() }
        } catch (e: SecurityException) { emptyList() }
    }

    override fun confirmSamsungNeverSleeping() {
        samsungConfirmed = true
        scope.launch { repo.kv(KEY_SAMSUNG, "1") }
    }

    companion object { private const val KEY_SAMSUNG = "samsung_never_sleeping_confirmed" }
}

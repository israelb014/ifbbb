package com.ibfix.ifbbb.engine

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import com.ibfix.ifbbb.BuildConfig
import com.ibfix.ifbbb.CloudStatus
import com.ibfix.ifbbb.data.Action
import com.ibfix.ifbbb.data.ButtonRef
import com.ibfix.ifbbb.data.HistoryEntry
import com.ibfix.ifbbb.data.IfJson
import com.ibfix.ifbbb.data.Repo
import com.ibfix.ifbbb.data.Rule
import com.ibfix.ifbbb.data.RulesEnvelope
import com.ibfix.ifbbb.data.Trigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID

/** ntfy-based sync: events stream, rules envelope publish/adopt, history publish queue, plain pushes. */
class Cloud(
    private val ctx: Context,
    private val repo: Repo,
    private val scope: CoroutineScope,
    private val engine: EngineServices,
) {
    private val key = BuildConfig.IFBBB_KEY.trim()
    private val rulesTopic = BuildConfig.RULES_TOPIC.trim()
    private val eventsTopic = BuildConfig.EVENTS_TOPIC.trim()
    val configured = Crypto.isValidKey(key) && rulesTopic.isNotEmpty() && eventsTopic.isNotEmpty()

    private val _status = MutableStateFlow(CloudStatus(configured, false, null, null))
    val status: StateFlow<CloudStatus> = _status

    init {
        scope.launch {
            val pub = repo.kv("last_publish_at")?.toLongOrNull()
            val ev = repo.kv("last_event_at")?.toLongOrNull()
            _status.update { it.copy(lastPublishAt = it.lastPublishAt ?: pub, lastEventAt = it.lastEventAt ?: ev) }
        }
    }

    fun pairingCode(): String {
        if (!configured) return ""
        val json = buildJsonObject { put("k", key); put("r", rulesTopic); put("e", eventsTopic) }.toString()
        return "IFBBB1-" + Crypto.b64urlNoPad(json)
    }

    fun encrypt(s: String) = Crypto.encrypt(s, key)

    private suspend fun post(topic: String, body: String): Boolean = withContext(Dispatchers.IO) {
        try {
            Net.exec(Request.Builder().url("${Net.NTFY}/$topic")
                .post(body.toRequestBody("text/plain; charset=utf-8".toMediaTypeOrNull())).build()).use { it.isSuccessful }
        } catch (e: IOException) { false }
    }

    // =============== streams (run while the service runs) ===============
    private var streamJob: Job? = null
    private var pollJob: Job? = null
    @Volatile private var currentCall: Call? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { currentCall?.cancel(); wake.trySend(Unit) }
    }
    private var netRegistered = false

    fun start() {
        if (!configured || streamJob?.isActive == true) return
        streamJob = scope.launch(Dispatchers.IO) { eventsLoop() }
        pollJob = scope.launch {
            while (isActive) {
                runCatching { pollRules() }
                flushHistory()
                delay(30 * 60_000L)
            }
        }
        if (!netRegistered) runCatching {
            ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(netCb); netRegistered = true
        }
    }

    fun stop() {
        streamJob?.cancel(); pollJob?.cancel()
        currentCall?.cancel()
        if (netRegistered) runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCb) }
        netRegistered = false
        _status.update { it.copy(connected = false) }
    }

    /** Called when the app comes to the foreground: refresh rules soon. */
    fun onForeground() {
        if (!configured) return
        scope.launch { runCatching { pollRules() }; flushHistory() }
        if (streamJob?.isActive == true && !_status.value.connected) wake.trySend(Unit)
    }

    private suspend fun eventsLoop() {
        var backoff = 2_000L
        while (scope.isActive) {
            // since=<id> is unreliable on ntfy.sh (same-second ids, batched cache): use time - 120s and dedupe by id.
            val since = repo.kv("events_time")?.toLongOrNull()?.let { (it - 120).toString() } ?: "10m"
            val req = Request.Builder().url("${Net.NTFY}/$eventsTopic/json?since=$since").get().build()
            try {
                val call = Net.stream.newCall(req)
                currentCall = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    _status.update { it.copy(connected = true) }
                    backoff = 2_000L
                    val src = resp.body?.source() ?: throw IOException("no body")
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        if (line.isNotBlank()) runCatching { handleEventLine(line) }
                    }
                }
            } catch (e: CancellationException) {
                _status.update { it.copy(connected = false) }
                throw e
            } catch (e: Exception) {
                // network error / cancelled by network change
            } finally {
                currentCall = null
            }
            _status.update { it.copy(connected = false) }
            if (!scope.isActive || streamJob?.isActive == false) return
            withTimeoutOrNull(backoff) { wake.receive() }?.let { backoff = 2_000L }
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private val seenFire = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 300
    }

    private suspend fun handleEventLine(line: String) {
        val o = IfJson.parseToJsonElement(line).jsonObject
        if (o.str("event") != "message") return
        val id = o.str("id")
        if (id != null && !eventsSeen.add(id)) return
        o["time"]?.jsonPrimitive?.longOrNull?.let { t ->
            if (t > (repo.kv("events_time")?.toLongOrNull() ?: 0L)) repo.kv("events_time", t.toString())
        }
        val att = runCatching { o["attachment"]?.jsonObject }.getOrNull()
        val msg = resolveBody(o, att)
        val now = System.currentTimeMillis()
        repo.kv("last_event_at", now.toString())
        _status.update { it.copy(lastEventAt = now) }
        if (msg.startsWith(Crypto.PREFIX)) {
            val plain = try { Crypto.decrypt(msg, key) } catch (e: Exception) { return }
            handleEncrypted(IfJson.parseToJsonElement(plain).jsonObject)
        } else {
            if (isTextAttachment(att)) return // oversized body we could not fetch: never show as a plain push
            val tags = runCatching { o["tags"]?.jsonArray?.map { it.jsonPrimitive.content } }.getOrNull().orEmpty()
            if ("src-${engine.deviceId()}" in tags) return
            showPlain(
                title = o.str("title").orEmpty().ifBlank { "ifbbb" },
                message = msg,
                imageUrl = att?.str("url")?.takeIf { att.str("type")?.startsWith("image/") != false },
                click = o.str("click"),
            )
        }
    }

    /** Persistent LRU of seen ntfy message ids (kv), used for dedupe because we re-read with since=time-120. */
    private inner class SeenIds(private val kvKey: String, private val max: Int = 300) {
        private var loaded = false
        private val ids = LinkedHashSet<String>()
        private val m = Mutex()
        suspend fun add(id: String): Boolean = m.withLock {
            if (!loaded) {
                repo.kv(kvKey).orEmpty().split(',').filter { it.isNotBlank() }.forEach { ids += it }
                loaded = true
            }
            if (!ids.add(id)) return@withLock false
            while (ids.size > max) ids.remove(ids.first())
            repo.kv(kvKey, ids.joinToString(","))
            true
        }
    }
    private val eventsSeen = SeenIds("events_seen")
    private val rulesSeen = SeenIds("rules_seen", 100)

    /** ntfy turns bodies > 4KB into an attachment "attachment.txt" (message = "You received a file: ..."). */
    private fun isTextAttachment(att: JsonObject?): Boolean {
        att ?: return false
        val name = att.str("name").orEmpty(); val type = att.str("type").orEmpty(); val url = att.str("url").orEmpty()
        return name == "attachment.txt" || type.startsWith("text/") || (url.contains("ntfy.sh/file/") && !type.startsWith("image/"))
    }

    /** The real body: message, or the fetched text attachment when ntfy moved an oversized body there. */
    private suspend fun resolveBody(o: JsonObject, att: JsonObject?): String {
        val msg = o.str("message").orEmpty()
        if (msg.startsWith(Crypto.PREFIX) || !isTextAttachment(att)) return msg
        val url = att?.str("url") ?: return msg
        val text = withContext(Dispatchers.IO) {
            try {
                Net.exec(Request.Builder().url(url).get().build()).use { r ->
                    val b = r.body
                    if (r.isSuccessful && b != null && b.contentLength() <= 4_000_000) b.string() else null
                }
            } catch (e: IOException) { null }
        }
        return text?.trim() ?: msg
    }

    private suspend fun handleEncrypted(o: JsonObject) {
        val type = o.str("type")
        val mid = o.str("id") ?: UUID.randomUUID().toString()
        synchronized(seenFire) { if (seenFire.put("$type:$mid", true) != null) return }
        val ts = o["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
        when (type) {
            "fire" -> {
                if (System.currentTimeMillis() - ts > 6 * 3600_000L) return // stale (phone was offline for hours)
                val ruleId = o.str("ruleId").orEmpty()
                val trig = o.str("trigger").orEmpty()
                val ingredients = runCatching {
                    IfJson.decodeFromJsonElement(MapSerializer(String.serializer(), String.serializer()), o["ingredients"]!!)
                }.getOrNull().orEmpty()
                val actions = runCatching { IfJson.decodeFromJsonElement(ListSerializer(Action.serializer()), o["actions"]!!) }
                    .getOrNull().orEmpty()
                val rule = repo.get(ruleId) ?: Rule(id = ruleId, name = o.str("ruleName").orEmpty(), trigger = Trigger(trig))
                if (actions.isEmpty()) return
                scope.launch {
                    engine.runner.run(rule, ingredients, CondMode.WIFI_BATTERY, actionsOverride = actions, triggerType = trig.ifEmpty { rule.trigger.type })
                }
            }
            "button" -> {
                if (System.currentTimeMillis() - ts > 3600_000L) return
                o.str("ruleId")?.let { id -> scope.launch { engine.fireButton(id, "web") } }
            }
            else -> {} // "history" and unknown types are for other devices
        }
    }

    private suspend fun showPlain(title: String, message: String, imageUrl: String?, click: String?) {
        val bmp = imageUrl?.let { downloadBitmap(it) }
        val content = click?.takeIf { it.isNotBlank() }?.let {
            val u = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(it)) it else "https://$it"
            PendingIntent.getActivity(ctx, Notif.newId(), Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } ?: Notif.appIntent(ctx)
        val b = Notif.builder(ctx, Notif.CH_PUSH)
            .setContentTitle(title).setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(content).setAutoCancel(true)
        if (bmp != null) b.setLargeIcon(bmp).setStyle(NotificationCompat.BigPictureStyle().bigPicture(bmp).setSummaryText(message))
        else b.setStyle(NotificationCompat.BigTextStyle().bigText(message))
        Notif.post(ctx, Notif.newId(), b.build())
    }

    private suspend fun downloadBitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            Net.exec(Request.Builder().url(url).build()).use { r ->
                val body = r.body ?: return@use null
                if (!r.isSuccessful || body.contentLength() > 8_000_000) return@use null
                val bytes = body.bytes()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1440 || bounds.outHeight / sample > 1440) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } catch (e: Exception) { null }
    }

    // =============== rules envelope ===============
    private val publishMutex = Mutex()
    private var debounceJob: Job? = null

    private fun normalized(rules: List<Rule>): Pair<List<Rule>, List<ButtonRef>> {
        val cloud = rules.filter { it.isCloud }.sortedBy { it.id }
        val buttons = rules.filter { it.enabled && it.trigger.type == "button" && !it.isCloud }.sortedBy { it.id }
            .map { ButtonRef(it.id, it.name) }
        return cloud to buttons
    }

    private fun signature(rules: List<Rule>): String {
        val (cloud, buttons) = normalized(rules)
        val s = IfJson.encodeToString(ListSerializer(Rule.serializer()), cloud.map { it.copy(lastRunAt = null, runCount = 0) }) +
            IfJson.encodeToString(ListSerializer(ButtonRef.serializer()), buttons)
        return s.hashCode().toString() + ":" + s.length
    }

    /** Debounced (2s) publish when the cloud/button set actually changed. */
    fun rulesChanged() {
        if (!configured) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(2_000)
            if (adopting) return@launch
            val sig = signature(repo.all())
            if (sig != repo.kv("rules_sig")) publishRules()
        }
    }

    @Volatile private var adopting = false

    /** Publish complete set now. Returns success; on failure schedules a WorkManager retry. */
    suspend fun publishRules(): Boolean = publishMutex.withLock {
        if (!configured) return@withLock false
        val all = repo.all()
        val (cloud, buttons) = normalized(all)
        val ts = maxOf(System.currentTimeMillis(), (repo.kv("rules_ts")?.toLongOrNull() ?: 0L) + 1)
        val env = RulesEnvelope(ts = ts, from = "android", rules = cloud, buttons = buttons)
        val ok = post(rulesTopic, encrypt(IfJson.encodeToString(RulesEnvelope.serializer(), env)))
        if (ok) {
            repo.kv("rules_ts", ts.toString())
            repo.kv("rules_sig", signature(all))
            repo.kv("rules_pending", "")
            repo.kv("last_publish_at", ts.toString())
            _status.update { it.copy(lastPublishAt = ts) }
        } else {
            repo.kv("rules_pending", "1")
            Workers.scheduleCloudRetry(ctx)
        }
        ok
    }

    suspend fun hasPendingRules() = repo.kv("rules_pending") == "1"

    /** Fetch cached rules messages and adopt the newest envelope if newer than ours. */
    suspend fun pollRules() {
        if (!configured) return
        val since = repo.kv("rules_time")?.toLongOrNull()?.let { (it - 120).toString() } ?: "all"
        val body = withContext(Dispatchers.IO) {
            try {
                Net.exec(Request.Builder().url("${Net.NTFY}/$rulesTopic/json?poll=1&since=$since").get().build()).use {
                    if (it.isSuccessful) it.body?.string() else null
                }
            } catch (e: IOException) { null }
        } ?: return
        var best: RulesEnvelope? = null
        var newestTime = repo.kv("rules_time")?.toLongOrNull() ?: 0L
        for (line in body.lineSequence().filter { it.isNotBlank() }) {
            try {
                val o = IfJson.parseToJsonElement(line).jsonObject
                if (o.str("event") != "message") continue
                val id = o.str("id")
                if (id != null && !rulesSeen.add(id)) continue
                o["time"]?.jsonPrimitive?.longOrNull?.let { if (it > newestTime) newestTime = it }
                val m = resolveBody(o, runCatching { o["attachment"]?.jsonObject }.getOrNull())
                if (m.startsWith(Crypto.PREFIX)) {
                    val env = IfJson.decodeFromString(RulesEnvelope.serializer(), Crypto.decrypt(m, key))
                    if (env.type == "rules" && (best == null || env.ts > best!!.ts)) best = env
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { /* skip bad line */ }
        }
        if (newestTime > 0) repo.kv("rules_time", newestTime.toString())
        val env = best ?: return
        publishMutex.withLock {
            val mine = repo.kv("rules_ts")?.toLongOrNull() ?: 0L
            if (env.ts <= mine) return
            adopting = true
            try {
                repo.kv("rules_ts", env.ts.toString())
                repo.replaceCloudRules(env.rules.filter { it.isCloud })
                repo.kv("rules_sig", signature(repo.all()))
                repo.kv("rules_pending", "")
            } finally { adopting = false }
        }
    }

    // =============== history publish queue ===============
    private val histMutex = Mutex()

    fun publishHistory(h: HistoryEntry) {
        if (!configured) return
        scope.launch {
            histMutex.withLock {
                val q = loadQueue().toMutableList()
                q += h
                saveQueue(q.takeLast(200))
            }
            flushHistory()
        }
    }

    private suspend fun loadQueue(): List<HistoryEntry> = runCatching {
        IfJson.decodeFromString(ListSerializer(HistoryEntry.serializer()), repo.kv("history_queue") ?: "[]")
    }.getOrDefault(emptyList())

    private suspend fun saveQueue(q: List<HistoryEntry>) =
        repo.kv("history_queue", IfJson.encodeToString(ListSerializer(HistoryEntry.serializer()), q))

    /** Returns true when the queue is empty afterwards. */
    suspend fun flushHistory(): Boolean = histMutex.withLock {
        if (!configured) return@withLock true
        val q = loadQueue().toMutableList()
        while (q.isNotEmpty()) {
            val h = q.first()
            val ev = buildJsonObject {
                put("type", "history"); put("id", h.id); put("ts", h.ts)
                put("entry", IfJson.encodeToJsonElement(HistoryEntry.serializer(), h))
            }.toString()
            if (!post(eventsTopic, encrypt(ev))) {
                saveQueue(q); Workers.scheduleCloudRetry(ctx); return@withLock false
            }
            q.removeAt(0)
        }
        saveQueue(q)
        true
    }

    private fun JsonObject.str(k: String): String? = runCatching { this[k]?.jsonPrimitive?.contentOrNull }.getOrNull()
}

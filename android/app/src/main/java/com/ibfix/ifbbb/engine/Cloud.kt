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
import com.ibfix.ifbbb.data.WebEntry
import com.ibfix.ifbbb.Registration
import android.util.Log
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

/**
 * ntfy-based sync, SPEC Security v2: E2 sealed+signed messages, device identity + registration,
 * events gated by [EventGate], rules adoption only from active webs, pairing (webs) and pairing reset.
 */
class Cloud(
    private val ctx: Context,
    private val repo: Repo,
    private val scope: CoroutineScope,
    private val engine: EngineServices,
) {
    private val rulesTopic = BuildConfig.RULES_TOPIC.trim()
    private val eventsTopic = BuildConfig.EVENTS_TOPIC.trim()
    private val cloudSign = BuildConfig.CLOUD_SIGN_PUB.trim()
    private val cloudEnc = BuildConfig.CLOUD_ENC_PUB.trim()
    val configured = rulesTopic.isNotEmpty() && eventsTopic.isNotEmpty() && cloudSign.length == 43 && cloudEnc.length == 43

    val keys = DeviceKeys(repo)
    private val seenStore = RoomSeenStore(repo)

    private val _status = MutableStateFlow(CloudStatus(configured, false, null, null))
    val status: StateFlow<CloudStatus> = _status

    private val _webs = MutableStateFlow<List<WebEntry>>(emptyList())
    val webs: StateFlow<List<WebEntry>> = _webs
    private val websMutex = Mutex()
    private val websLoaded = kotlinx.coroutines.CompletableDeferred<Unit>()

    init {
        scope.launch {
            val pub = repo.kv("last_publish_at")?.toLongOrNull()
            val ev = repo.kv("last_event_at")?.toLongOrNull()
            val reg = repo.kv("reg_status")?.takeIf { it.isNotBlank() } ?: Registration.PENDING
            _status.update { it.copy(lastPublishAt = it.lastPublishAt ?: pub, lastEventAt = it.lastEventAt ?: ev, registration = reg) }
            _webs.value = loadWebs()
            websLoaded.complete(Unit)
            // v1 leftovers (E1 key era) are meaningless now.
            if (repo.kv("v2_migrated") != "1") {
                repo.kv("rules_sig", ""); repo.kv("rules_pending", "1"); repo.kv("v2_migrated", "1")
            }
        }
    }

    private fun activeWebs() = _webs.value.filter { !it.revoked }
    private fun trusted() = TrustedSigners(cloudSign, activeWebs().map { it.sign })

    // =============== webs (connected computers) ===============
    private suspend fun loadWebs(): List<WebEntry> = runCatching {
        IfJson.decodeFromString(ListSerializer(WebEntry.serializer()), repo.kv("webs") ?: "[]")
    }.getOrDefault(emptyList())

    private suspend fun saveWebs(l: List<WebEntry>) {
        repo.kv("webs", IfJson.encodeToString(ListSerializer(WebEntry.serializer()), l))
        _webs.value = l
    }

    /** SPEC "Pairing code v2": fresh web keypair each time; only the web PUBLIC keys are kept on the phone. */
    suspend fun createPairingCode(): String {
        if (!configured) return ""
        val me = keys.get()
        val ws = Crypto2.genEd25519()
        val we = Crypto2.genX25519()
        val code = websMutex.withLock {
            val list = loadWebs()
            val name = "מחשב ${list.size + 1}"
            saveWebs(list + WebEntry(Crypto2.kidOf(ws.pub), ws.pub, we.pub, name, System.currentTimeMillis(), false))
            val json = buildJsonObject {
                put("r", rulesTopic); put("e", eventsTopic); put("n", name)
                put("ws", ws.priv); put("wsp", ws.pub); put("we", we.priv); put("wep", we.pub)
                put("ds", me.sign.pub); put("de", me.enc.pub)
            }.toString()
            "IFBBB2-" + Crypto2.b64u(json.toByteArray(Charsets.UTF_8))
        }
        scope.launch { publishWebs(); publishRules() } // the new web becomes a recipient of the current set
        return code
    }

    suspend fun revokeWeb(kid: String) {
        websMutex.withLock { saveWebs(loadWebs().map { if (it.kid == kid) it.copy(revoked = true) else it }) }
        scope.launch { publishWebs(); publishRules() }
    }

    suspend fun hasPendingWebs() = repo.kv("webs_pending") == "1"

    /** `webs` (E2, signed by DEVICE, recipients cloud + device): the full list, newest ts wins. */
    suspend fun publishWebs(): Boolean {
        if (!configured) return false
        val me = keys.get()
        val list = websMutex.withLock { loadWebs() }
        val ts = maxOf(System.currentTimeMillis(), (repo.kv("webs_ts")?.toLongOrNull() ?: 0L) + 1)
        val obj = buildJsonObject {
            put("type", "webs"); put("id", UUID.randomUUID().toString()); put("ts", ts)
            put("webs", IfJson.encodeToJsonElement(ListSerializer(WebEntry.serializer()), list))
        }
        val ok = post(rulesTopic, Crypto2.seal(obj, me.sign, listOf(cloudEnc, me.enc.pub)))
        if (ok) { repo.kv("webs_ts", ts.toString()); repo.kv("webs_pending", "") }
        else { repo.kv("webs_pending", "1"); Workers.scheduleCloudRetry(ctx) }
        return ok
    }

    // =============== registration (cloud/device.pub) ===============
    private val regMutex = Mutex()
    private var regJob: Job? = null

    private fun devicePubUrl() =
        "https://raw.githubusercontent.com/${BuildConfig.GITHUB_REPO}/main/cloud/device.pub?t=${System.currentTimeMillis()}"

    /** Reads cloud/device.pub. Returns a Registration value, or null when it could not be checked (offline/HTTP error). */
    private suspend fun fetchRegistration(): String? {
        val me = keys.get()
        return withContext(Dispatchers.IO) {
            try {
                Net.exec(Request.Builder().url(devicePubUrl()).header("Cache-Control", "no-cache").get().build()).use { r ->
                    when {
                        r.code == 404 -> Registration.PENDING
                        !r.isSuccessful -> null
                        else -> {
                            val o = IfJson.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                            val kid = o.str("kid")
                            val signKid = o.str("sign")?.let { runCatching { Crypto2.kidOf(it) }.getOrNull() }
                            if (kid == me.kid || signKid == me.kid) Registration.REGISTERED else Registration.OTHER_DEVICE
                        }
                    }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        }
    }

    private suspend fun setRegistration(v: String) {
        val before = _status.value.registration
        repo.kv("reg_status", v)
        _status.update { it.copy(registration = v) }
        if (v == Registration.REGISTERED && before != Registration.REGISTERED) onRegistered()
    }

    /** Device became the registered device: mirror a confirmed reset, then make sure the cloud has our webs + rules. */
    private suspend fun onRegistered() {
        if (repo.kv("reset_pending") == "1") {
            websMutex.withLock { saveWebs(loadWebs().map { it.copy(revoked = true) }) } // the cloud revoked all webs
            repo.kv("reset_pending", "")
        }
        scope.launch {
            if (loadWebs().isNotEmpty()) publishWebs()
            publishRules()
        }
    }

    suspend fun refreshRegistration(): String {
        if (!configured) return _status.value.registration
        fetchRegistration()?.let { setRegistration(it) }
        return _status.value.registration
    }

    private suspend fun publishRegister(): Boolean {
        val me = keys.get()
        val obj = buildJsonObject {
            put("type", "register"); put("id", UUID.randomUUID().toString()); put("ts", System.currentTimeMillis())
            put("sign", me.sign.pub); put("enc", me.enc.pub)
        }
        val ok = post(rulesTopic, Crypto2.selfSigned(obj, me.sign))
        if (ok) repo.kv("register_published_at", System.currentTimeMillis().toString())
        return ok
    }

    /**
     * SPEC `register`: published on first launch and on every service start until cloud/device.pub shows our kid.
     * Keeps re-checking in the background while pending (the cloud worker runs every ~5-15 min).
     */
    suspend fun ensureRegistered() {
        if (!configured) return
        keys.get() // first launch: generate the identity
        regMutex.withLock {
            val reg = fetchRegistration()
            if (reg != null) setRegistration(reg)
            if (_status.value.registration == Registration.REGISTERED) return
            // A different device is registered: the cloud would reject us; the user must reset pairing.
            val last = repo.kv("register_published_at")?.toLongOrNull() ?: 0L
            if (reg != Registration.OTHER_DEVICE && System.currentTimeMillis() - last > 60_000L) publishRegister()
            if (regJob?.isActive != true) regJob = scope.launch { registrationLoop() }
        }
    }

    private suspend fun registrationLoop() {
        var i = 0
        while (scope.isActive) {
            delay(if (i < 10) 3 * 60_000L else 15 * 60_000L)
            i++
            val reg = fetchRegistration() ?: continue
            setRegistration(reg)
            if (reg != Registration.PENDING) return
            val last = repo.kv("register_published_at")?.toLongOrNull() ?: 0L
            if (System.currentTimeMillis() - last > 6 * 3600_000L) publishRegister()
        }
    }

    // =============== pairing reset ===============
    suspend fun deviceKid(): String = keys.get().kid

    suspend fun requestReset(): Boolean {
        if (!configured) return false
        val me = keys.get()
        val obj = buildJsonObject {
            put("type", "reset_request"); put("id", UUID.randomUUID().toString()); put("ts", System.currentTimeMillis())
            put("sign", me.sign.pub); put("enc", me.enc.pub)
        }
        return post(rulesTopic, Crypto2.selfSigned(obj, me.sign))
    }

    /** Accepts "abcd-efgh", "ABCDEFGH" etc.; returns "ABCD-EFGH" or null. */
    fun normalizeResetCode(code: String): String? {
        val c = code.uppercase().filter { it in 'A'..'Z' || it in '2'..'7' }
        return if (c.length == 8) c.substring(0, 4) + "-" + c.substring(4) else null
    }

    suspend fun confirmReset(code: String): Boolean {
        if (!configured) return false
        val norm = normalizeResetCode(code) ?: return false
        val me = keys.get()
        val obj = buildJsonObject {
            put("type", "reset_confirm"); put("id", UUID.randomUUID().toString()); put("ts", System.currentTimeMillis())
            put("sign", me.sign.pub); put("enc", me.enc.pub); put("code", norm)
        }
        val ok = post(rulesTopic, Crypto2.selfSigned(obj, me.sign))
        if (ok) {
            repo.kv("reset_pending", "1")
            // Force the transition handling (onRegistered) once device.pub shows our kid.
            if (_status.value.registration == Registration.REGISTERED) setRegistration(Registration.PENDING)
        }
        return ok
    }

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
        if (!configured) return
        scope.launch { runCatching { ensureRegistered() } }
        if (streamJob?.isActive == true) return
        streamJob = scope.launch(Dispatchers.IO) { eventsLoop() }
        pollJob = scope.launch {
            while (isActive) {
                runCatching { pollRules() }
                flushHistory()
                if (hasPendingWebs()) publishWebs()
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
        when (EventGate.classify(msg)) {
            MessageClass.SEALED -> handleSealed(msg.trim())
            MessageClass.SELF_SIGNED -> return // register/reset messages belong to the rules topic; never actions
            MessageClass.DISPLAY_ONLY -> {
                // Plain push: shown as a notification ONLY, never parsed for actions.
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
    }

    /** Every network-originated action goes through [EventGate]; history and anything else is display-only. */
    private suspend fun handleSealed(wire: String) {
        val me = keys.get()
        websLoaded.await()
        when (val r = EventGate.accept(wire, trusted(), me.enc, seenStore, System.currentTimeMillis())) {
            is GateResult.Rejected -> {
                val kid = Crypto2.claimedKid(wire)
                // Our own history messages come back on the topic: expected, not an attack.
                if (r.reason !in QUIET_REJECTS && kid != me.kid) Log.w("ifbbb", "event rejected: ${r.reason} (kid $kid)")
            }
            is GateResult.Accepted -> {
                val o = r.obj
                when (r.type) {
                    "fire" -> {
                        val ruleId = o.str("ruleId").orEmpty()
                        val trig = o.str("trigger").orEmpty()
                        val ingredients = runCatching {
                            IfJson.decodeFromJsonElement(MapSerializer(String.serializer(), String.serializer()), o["ingredients"]!!)
                        }.getOrNull().orEmpty()
                        val actions = runCatching { IfJson.decodeFromJsonElement(ListSerializer(Action.serializer()), o["actions"]!!) }
                            .getOrNull().orEmpty()
                        if (actions.isEmpty()) return
                        val rule = repo.get(ruleId) ?: Rule(id = ruleId, name = o.str("ruleName").orEmpty(), trigger = Trigger(trig))
                        scope.launch {
                            engine.runner.run(rule, ingredients, CondMode.WIFI_BATTERY, actionsOverride = actions, triggerType = trig.ifEmpty { rule.trigger.type })
                        }
                    }
                    "button" -> o.str("ruleId")?.let { id -> scope.launch { engine.fireButton(id, "web") } }
                }
            }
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
        if (EventGate.classify(msg) != MessageClass.DISPLAY_ONLY || !isTextAttachment(att)) return msg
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
        val me = keys.get()
        val plain = IfJson.encodeToJsonElement(RulesEnvelope.serializer(), env).jsonObject
        val ok = post(rulesTopic, Crypto2.seal(plain, me.sign, recipients(me)))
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
        val me = keys.get()
        websLoaded.await()
        val webSigns = activeWebs().map { it.sign }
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
                // Adopt ONLY sets sealed to us and signed by an active web we paired (never plain, S2, device or unknown).
                val plain = EventGate.openRules(m, webSigns, me.enc) ?: continue
                val env = IfJson.decodeFromJsonElement(RulesEnvelope.serializer(), plain)
                if (best == null || env.ts > best!!.ts) best = env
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
        if (q.isEmpty()) return@withLock true
        val me = keys.get()
        while (q.isNotEmpty()) {
            val h = q.first()
            val ev = buildJsonObject {
                put("type", "history"); put("id", h.id); put("ts", h.ts)
                put("entry", IfJson.encodeToJsonElement(HistoryEntry.serializer(), h))
            }
            if (!post(eventsTopic, Crypto2.seal(ev, me.sign, recipients(me)))) {
                saveQueue(q); Workers.scheduleCloudRetry(ctx); return@withLock false
            }
            q.removeAt(0)
        }
        saveQueue(q)
        true
    }

    /** Recipients of rules/history: cloud + this device + every ACTIVE web. */
    private suspend fun recipients(me: DeviceIdentity): List<String> = websLoaded.await().let { listOf(cloudEnc, me.enc.pub) + activeWebs().map { it.enc } }

    private fun JsonObject.str(k: String): String? = runCatching { this[k]?.jsonPrimitive?.contentOrNull }.getOrNull()

    companion object {
        /** Expected, harmless rejections (history/other types, messages for other recipients). */
        private val QUIET_REJECTS = setOf("not-action", "not-recipient", "display-only")
    }
}

/** [SeenStore] persisted in Room kv ("gate_seen" = JSON {id: acceptedAt}); entries kept >= 24 h, bounded size. */
class RoomSeenStore(private val repo: Repo) : SeenStore {
    private val m = Mutex()
    private var map: LinkedHashMap<String, Long>? = null

    private suspend fun loaded(): LinkedHashMap<String, Long> = map ?: LinkedHashMap<String, Long>().also { mm ->
        runCatching {
            IfJson.parseToJsonElement(repo.kv(KEY) ?: "{}").jsonObject.forEach { (k, v) -> v.jsonPrimitive.longOrNull?.let { mm[k] = it } }
        }
        map = mm
    }

    override suspend fun contains(id: String): Boolean = m.withLock { id in loaded() }

    override suspend fun add(id: String, now: Long) = m.withLock {
        val mm = loaded()
        mm[id] = now
        EventGate.prune(mm, now, EventGate.SEEN_MAX)
        repo.kv(KEY, buildJsonObject { mm.forEach { (k, v) -> put(k, v) } }.toString())
    }

    private companion object { const val KEY = "gate_seen" }
}

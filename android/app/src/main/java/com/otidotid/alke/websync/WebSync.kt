package com.otidotid.alke.websync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.room.InvalidationTracker
import androidx.work.*
import com.otidotid.alke.data.WhoopDatabase
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.analytics.FitnessAgePaceEngine
import com.otidotid.alke.analytics.LabMarkerCategory
import com.otidotid.alke.analytics.currentFitnessAgeMetabolicFactor
import com.otidotid.alke.ui.ProfileStore
import com.otidotid.alke.ui.AlkeInsightsAi
import com.otidotid.alke.ui.readPresentedWorkoutHistory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Read-only export of canonical daily, stored weekly score and selected sleep records. */
internal object WebSync {
    private const val KEY_ALIAS = "alke_web_sync_v1"
    private const val PERIODIC = "alke-web-sync-periodic"
    private const val IMMEDIATE = "alke-web-sync-immediate"
    private val mutex = Mutex()
    @Volatile private var active = false
    private var observed = false
    private val tokenPattern = Regex("[a-fA-F0-9]{64}")
    private val dayPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private const val COVERAGE_VERSION = 5
    private const val SENSOR_HISTORY_DAYS = 14
    private const val RR_READ_LIMIT = 250001
    internal const val AUTO_MIN_INTERVAL_MS = 10 * 60 * 1000L
    internal const val MANUAL_REQUEST = "manual-request"
    private const val MAX_RECORD_BYTES = 12 * 1024
    private val weeklyKeys = listOf("fitness_age", "fitness_age_confidence", "vo2max_est")
    private fun folder(ctx: Context) = File(ctx.noBackupFilesDir, "web-sync-v1").apply { mkdirs() }
    private fun config(ctx: Context) = AtomicFile(File(folder(ctx), "config.json"))
    private fun ledger(ctx: Context) = AtomicFile(File(folder(ctx), "ledger.json"))
    private fun read(file: AtomicFile): JSONObject =
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists())
            JSONObject(String(file.readFully(), Charsets.UTF_8))
        else JSONObject()
    private fun write(file: AtomicFile, value: JSONObject) {
        val stream = file.startWrite()
        try { stream.write(value.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
    }
    private fun encode(bytes: ByteArray) = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    private fun decode(value: String) = android.util.Base64.decode(value, android.util.Base64.NO_WRAP)
    private fun seal(token: String): JSONObject {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return JSONObject().put("iv", encode(cipher.iv)).put("ciphertext", encode(cipher.doFinal(token.toByteArray())))
    }
    private fun unseal(value: JSONObject): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decode(value.getString("iv"))))
        }
        return String(cipher.doFinal(decode(value.getString("ciphertext"))), Charsets.UTF_8)
    }
    internal fun endpoint(raw: String): String {
        val url = URL(raw.trim())
        require(url.protocol == "https" && url.port == -1 && url.userInfo == null &&
            url.query == null && url.ref == null && (url.path.isEmpty() || url.path == "/") &&
            url.host.matches(Regex("[a-z0-9-]+[.][a-z0-9-]+[.]workers[.]dev"))) { "Enter an HTTPS workers.dev origin" }
        return "https://" + url.host
    }
    // Do not upload any records to the legacy API, which silently accepts stale revisions.
    private fun requireStrictServer(origin: String) {
        val connection = URL(origin + "/health").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            require(connection.responseCode == 200) { "Web Sync server unavailable" }
            val body = connection.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(2048)
                val out = StringBuilder()
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    require(out.length + n <= 8192)
                    out.append(buffer, 0, n)
                }
                JSONObject(out.toString())
            }
            require(body.optString("revision_policy") == "strict-v1") { "Web Sync server upgrade required" }
        } finally { connection.disconnect() }
    }
    private fun request(origin: String, token: String, body: JSONObject): Pair<Int, JSONObject?> {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 256 * 1024)
        val connection = URL(origin + "/v1/sync").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.requestMethod = "POST"
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val input = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = input?.bufferedReader()?.use { reader ->
                val buffer = CharArray(4096)
                val output = StringBuilder()
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    require(output.length + count <= 16384)
                    output.append(buffer, 0, count)
                }
                runCatching { JSONObject(output.toString()) }.getOrNull()
            }
            return status to response
        } finally { connection.disconnect() }
    }
    data class Status(val enabled: Boolean, val lastSuccess: Long, val message: String)
    suspend fun status(ctx: Context): Status = withContext(Dispatchers.IO) {
        mutex.withLock {
            val c = read(config(ctx))
            Status(c.optBoolean("enabled"), c.optLong("lastSuccess"), c.optString("message", "Not connected"))
        }
    }
    suspend fun enable(ctx: Context, originInput: String, token: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val origin = endpoint(originInput)
            require(tokenPattern.matches(token)) { "Use a newly generated 64-character hexadecimal sync token" }
            // Authenticated empty batch is rejected by API v1, without sending health records.
            requireStrictServer(origin)
            val (status, response) = request(origin, token, JSONObject())
            require(status == 400 && response?.optString("error") == "invalid_batch") { "Connection validation failed (HTTP " + status + ")" }
            val prior = read(config(ctx))
            require(!prior.has("origin") || prior.getString("origin") == origin) { "Changing server requires an explicit migration" }
            write(config(ctx), JSONObject().put("origin", origin).put("credential", seal(token))
                .put("enabled", true).put("coverageVersion", COVERAGE_VERSION)
                .put("lastSuccess", prior.optLong("lastSuccess"))
                .put("sensorCursor", prior.optString("sensorCursor")).put("message", "Connected"))
        }
        active = true
        observe(ctx)
        schedule(ctx)
        enqueue(ctx, manual = true)
    }
    suspend fun disable(ctx: Context) = withContext(Dispatchers.IO) {
        active = false
        // Cancel running work before waiting for the lock. In-flight HTTP requests can still complete.
        WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(ctx).cancelUniqueWork(IMMEDIATE)
        mutex.withLock {
            val c = read(config(ctx))
            c.put("enabled", false).put("message", "Paused")
            c.remove("credential")
            write(config(ctx), c)
        }
    }
    // Room invalidations follow committed daily metric writes, including wearable analysis.
    // Coalesce bursts in WorkManager. Periodic work catches writes that happen during a running job.
    @Synchronized private fun observe(ctx: Context) {
        if (observed) return
        val app = ctx.applicationContext
        WhoopDatabase.get(app).invalidationTracker.addObserver(object : InvalidationTracker.Observer("dailyMetric", "metricSeries", "sleepSession", "workout", "dismissedWorkout", "labMarker", "scoreInputProvenance", "dismissedSleep") {
            override fun onInvalidated(tables: Set<String>) {
                if (active) enqueue(app)
            }
        })
        observed = true
    }
    suspend fun restoreScheduling(ctx: Context) = withContext(Dispatchers.IO) {
        val enabled = status(ctx).enabled
        active = enabled
        if (enabled) {
            observe(ctx)
            schedule(ctx)
            enqueue(ctx)
        }
    }
    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private fun schedule(ctx: Context) {
        val work = PeriodicWorkRequestBuilder<WebSyncWorker>(30, TimeUnit.MINUTES)
            .setConstraints(constraints()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, work)
    }
    fun enqueue(ctx: Context, manual: Boolean = false) {
        val work = OneTimeWorkRequestBuilder<WebSyncWorker>().setConstraints(constraints())
            .setInputData(workDataOf(MANUAL_REQUEST to manual))
            .setInitialDelay(if (manual) 0L else 30L, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP, work)
    }
    private fun fingerprint(value: JSONObject): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    internal fun revision(previous: Long, now: Long): Long = maxOf(previous + 1, now.coerceAtLeast(1))
    private fun JSONObject.number(name: String, value: Number?) {
        if (value != null && value.toDouble().isFinite()) put(name, value)
    }
    // Shared mutex serializes periodic and manual jobs in the single application process.
    internal fun skipRecentAutomatic(manual: Boolean, lastSuccess: Long, now: Long): Boolean =
        !manual && lastSuccess > 0L && now >= lastSuccess && now - lastSuccess < AUTO_MIN_INTERVAL_MS

    suspend fun run(ctx: Context, manual: Boolean = false): ListenableWorker.Result = withContext(Dispatchers.IO) {
        mutex.withLock {
            val c = read(config(ctx))
            if (!c.optBoolean("enabled")) return@withLock ListenableWorker.Result.success()
            if (c.optInt("coverageVersion") != COVERAGE_VERSION) {
                c.put("enabled", false).put("message", "Please review the expanded sync coverage and reconnect")
                c.remove("credential")
                write(config(ctx), c)
                active = false
                return@withLock ListenableWorker.Result.failure()
            }
            if (skipRecentAutomatic(manual, c.optLong("lastSuccess"), System.currentTimeMillis())) {
                return@withLock ListenableWorker.Result.success()
            }
            try {
                val token = unseal(c.getJSONObject("credential"))
                val origin = endpoint(c.getString("origin"))
                requireStrictServer(origin)
                val db = WhoopDatabase.get(ctx)
                val active = db.whoopDao().activeDeviceId() ?: "my-whoop"
                val repository = WhoopRepository(db, ctx)
                val rows = repository.daysMerged(active)
                val resolvedSteps = if (rows.isNotEmpty() && com.otidotid.alke.helio.HelioLab.enabled &&
                    repository.pairedDevices().any { it.id == com.otidotid.alke.helio.HelioLab.ID })
                    repository.resolvedDailySteps(active,rows.minOf { it.day },rows.maxOf { it.day })
                    else emptyMap()

                val state = read(ledger(ctx))
                val batch = JSONArray()
                val pending = mutableListOf<String>()
                val seenSessions = HashSet<String>()
                suspend fun flush() {
                    currentCoroutineContext().ensureActive()
                    if (batch.length() == 0) return
                    // Persist revision and fingerprint BEFORE send; a lost response retries the same revision.
                    write(ledger(ctx), state)
                    val envelope = JSONObject().put("schema_version", 1).put("source_id", "android-primary").put("records", batch)
                    val (http, response) = request(origin, token, envelope)
                    currentCoroutineContext().ensureActive()
                    if (http != 200 || response == null || response.optString("status") != "ok" ||
                        response.optInt("submitted") != batch.length() || response.optString("revision_policy") != "strict-v1") throw SyncFailure(http)
                    pending.forEach { state.getJSONObject(it).put("acked", true) }
                    write(ledger(ctx), state)
                    pending.clear()
                    while (batch.length() > 0) batch.remove(batch.length() - 1)
                }
                suspend fun queue(category: String, id: String, day: String, payload: JSONObject,
                                  startMs: Long? = null, endMs: Long? = null,
                                  deleted: Boolean = false, ownerHash: String? = null,
                                  originalStart: Long? = null, originalEnd: Long? = null) {
                    currentCoroutineContext().ensureActive()
                    if (!dayPattern.matches(day)) return
                    val record = JSONObject().put("category", category).put("record_id", id).put("local_day", day)
                        .put("deleted", if (deleted) 1 else 0).put("payload", payload)
                    if (startMs != null) record.put("start_ms", startMs)
                    if (endMs != null) record.put("end_ms", endMs)
                    require(record.toString().toByteArray(Charsets.UTF_8).size <= MAX_RECORD_BYTES)
                    val hash = fingerprint(record)
                    val prior = state.optJSONObject(id)
                    if (prior != null && prior.optString("hash") == hash && prior.optBoolean("acked") &&
                        (ownerHash == null || prior.optString("ownerHash") == ownerHash)) return
                    val rev = if (prior != null && prior.optString("hash") == hash) prior.getLong("revision")
                        else revision(prior?.optLong("revision") ?: 0, System.currentTimeMillis())
                    val entry = JSONObject().put("hash", hash).put("revision", rev).put("acked", false)
                        .put("category", category).put("day", day).put("deleted", deleted)
                    if (ownerHash != null) entry.put("ownerHash", ownerHash)
                    if (originalStart != null) entry.put("originalStart", originalStart)
                    if (originalEnd != null) entry.put("originalEnd", originalEnd)
                    state.put(id, entry)
                    batch.put(record.put("revision", rev))
                    pending.add(id)
                    // 15 x 12 KiB stays below the Worker's 256 KiB envelope cap.
                    if (batch.length() == 15) flush()
                }
                for (d in rows) {
                    if (!dayPattern.matches(d.day)) continue
                    val payload = JSONObject().apply {
                        number("totalSleepMin", d.totalSleepMin); number("efficiency", d.efficiency)
                        number("deepMin", d.deepMin); number("remMin", d.remMin); number("lightMin", d.lightMin)
                        number("disturbances", d.disturbances); number("restingHr", d.restingHr)
                        number("avgHrv", d.avgHrv); number("recovery", d.recovery); number("strain", d.strain)
                        number("exerciseCount", d.exerciseCount); number("spo2Pct", d.spo2Pct)
                        number("skinTempDevC", d.skinTempDevC); number("respRateBpm", d.respRateBpm)
                        // The existing snapshot schema has no partial/coverage field.
                        // Do not publish an incomplete wear candidate as a full daily total.
                        val selectedSteps = resolvedSteps[d.day]
                        number("steps", if (selectedSteps != null) selectedSteps.value.takeUnless { selectedSteps.partial } else d.steps)
                        number("activeKcalEst", d.activeKcalEst)
                        number("avgSdnn", d.avgSdnn); number("skinTempC", d.skinTempC)
                    }
                    queue("daily", "daily:" + d.day, d.day, payload)
                }
                // These are persisted values, never a new Fitness Age or VO2 calculation.
                val todayDate = LocalDate.now()
                val today = todayDate.toString()
                for (key in weeklyKeys) {
                    for (point in repository.metricSeriesComputedUnion(active, key, "0000-01-01", today)) {
                        if (!point.value.isFinite()) continue
                        val field = when (key) {
                            "fitness_age" -> "fitnessAge"
                            "fitness_age_confidence" -> "confidence"
                            else -> "vo2max"
                        }
                        // Separate records preserve the original score date and source semantics.
                        queue("fitness_age", "fitness_age:" + key + ":" + point.day, point.day,
                            JSONObject().put(field, point.value).put("metric", key))
                    }
                }
                // Read score and paired factors together under the existing transaction. No score writes.
                val scoreSnapshots = repository.withMetabolicCalculationTransaction {
                    repository.metricSeriesComputedUnion(active, "fitness_age", "0000-01-01", today)
                        .filter { it.value.isFinite() }
                        .sortedBy { it.day }
                        .map { score ->
                            val trace = repository.scoreInputDetails(score.deviceId, score.day, "fitness_age")
                            val fields = JSONObject()
                            trace?.algorithmVersion?.let { fields.put("algorithmVersion", it) }
                            for (key in listOf("fitness_factor_bmi", "fitness_factor_whtr",
                                "fitness_factor_body_fat", "fitness_factor_metabolic_delta")) {
                                val candidate = repository.metricSeries(score.deviceId, key, score.day, score.day)
                                    .firstOrNull { it.deviceId == score.deviceId && it.day == score.day && it.key == key }
                                val selected = if (key == "fitness_factor_metabolic_delta") {
                                    val factorTrace = repository.scoreInputDetails(score.deviceId, score.day, key)
                                    currentFitnessAgeMetabolicFactor(score.deviceId, score.day, trace, candidate, factorTrace)
                                } else candidate
                                fields.number(key, selected?.value)
                            }
                            score to fields
                        }
                }
                val history = scoreSnapshots.map { FitnessAgePaceEngine.Point(it.first.day, it.first.value) }
                for ((index, snapshot) in scoreSnapshots.withIndex()) {
                    val (score, factors) = snapshot
                    // Reuse the exact pace engine used by the ALKE card; no independent formula.
                    val pace = FitnessAgePaceEngine.calculate(history.subList(
                        maxOf(0, index + 1 - FitnessAgePaceEngine.MAX_POINTS), index + 1))
                    val payload = JSONObject().put("metric", "fitness_factors")
                        .put("factors", factors)
                        .put("paceConfidence", pace.confidence.name)
                        .put("sampleWeeks", pace.sampleWeeks)
                        .put("weeksNeeded", pace.weeksNeeded)
                    payload.number("paceOfAging", pace.pace)
                    queue("fitness_age", "fitness_age:factors:" + score.day, score.day, payload)
                }
                // Match Lab Book's existing source/category selection. Exclude private notes,
                // free-text reference ranges, qualitative descriptions and device identifiers.
                for (category in LabMarkerCategory.entries) {
                    for (marker in repository.labMarkersByCategory("my-whoop", category.raw)) {
                        val value = marker.value?.takeIf { it.isFinite() } ?: continue
                        if (marker.takenAt < 0 || marker.day > today) continue
                        val key = fingerprint(JSONObject().put("id", marker.id))
                        val payload = JSONObject().put("markerKey", marker.markerKey.take(160))
                            .put("category", category.raw).put("value", value)
                            .put("unit", marker.unit.take(64))
                        marker.sampleCondition?.let { payload.put("sampleCondition", it.take(80)) }
                        payload.number("hoursSinceMeal", marker.hoursSinceMeal)
                        queue("lab_marker", "lab_marker:" + key, marker.day, payload, marker.takenAt * 1000L)
                    }
                }
                // Read a previously generated summary only; never call the Coach Worker.
                val insight = AlkeInsightsAi.cachedWebSummary(ctx)
                if (insight != null && insight.day <= today) {
                    queue("insight", "insight:cached:" + insight.day, insight.day,
                        JSONObject().put("summary", insight.summary).put("cached", true)
                            .put("evidenceDay", insight.day).put("isCloudAi", true))
                }
                // The repository's existing merged history handles imported/computed precedence
                // and cloud sleep exclusions. Do not export raw competing sessions or device IDs.
                val zone = ZoneId.systemDefault()
                for (sleep in repository.allSleepSessionsUnion(active)) {
                    if (sleep.endTs <= sleep.effectiveStartTs || sleep.effectiveStartTs < 0) continue
                    val day = Instant.ofEpochSecond(sleep.endTs).atZone(zone).toLocalDate().toString()
                    if (day > today) continue
                    val payload = JSONObject().apply {
                        number("durationS", sleep.endTs - sleep.effectiveStartTs)
                        number("efficiency", sleep.efficiency)
                        number("restingHr", sleep.restingHr)
                        number("avgHrv", sleep.avgHrv)
                        put("userEdited", sleep.userEdited)
                        sleep.stagingSparse?.let { put("stagingSparse", it) }
                        sleep.cloudEpisodeType?.let { put("episodeType", it) }
                        val stages = sleep.stagesJSON
                        if (stages != null) {
                            if (stages.toByteArray(Charsets.UTF_8).size <= 8000) {
                                put("stagesJSON", stages)
                                if (toString().toByteArray(Charsets.UTF_8).size > 10000) {
                                    remove("stagesJSON")
                                    put("stagesOmitted", true)
                                }
                            } else put("stagesOmitted", true)
                        }
                    }
                    // Match immutable detected onset; user-adjusted onset is exported separately.
                    val id = "sleep:" + sleep.startTs
                    if (!seenSessions.add(id)) continue
                    queue("sleep", id, day, payload, sleep.effectiveStartTs * 1000L, sleep.endTs * 1000L,
                        ownerHash = fingerprint(JSONObject().put("owner", sleep.deviceId)),
                        originalStart = sleep.startTs, originalEnd = sleep.endTs)
                }
                // Use the same deduplication, exclusions and Health Connect reconciliation as Train.
                val profile = ProfileStore.from(ctx)
                val restingHr = rows.lastOrNull { it.day == today }?.restingHr?.toDouble()
                for (workout in readPresentedWorkoutHistory(ctx, repository, active, profile, restingHr)) {
                    if (workout.startTs < 0 || workout.endTs <= workout.startTs) continue
                    val day = Instant.ofEpochSecond(workout.startTs).atZone(zone).toLocalDate().toString()
                    if (day > today) continue
                    val sport = workout.sport
                    val sportKey = fingerprint(JSONObject().put("sport", sport)).take(24)
                    val payload = JSONObject().apply {
                        put("sport", sport.take(128))
                        number("durationS", workout.durationS)
                        number("energyKcal", workout.energyKcal)
                        number("avgHr", workout.avgHr)
                        number("maxHr", workout.maxHr)
                        number("strain", workout.strain)
                        number("distanceM", workout.distanceM)
                        number("steps", workout.steps)
                        // Stored zone snapshot only; no recalculation or live zone inference here.
                        workout.zonesJSON?.let { zones ->
                            if (zones.toByteArray(Charsets.UTF_8).size <= 8000) {
                                put("zonesJSON", zones)
                                if (toString().toByteArray(Charsets.UTF_8).size > 10000) {
                                    remove("zonesJSON")
                                    put("zonesOmitted", true)
                                }
                            } else put("zonesOmitted", true)
                        }
                    }
                    val id = "workout:" + workout.startTs + ":" + sportKey
                    if (!seenSessions.add(id)) continue
                    queue("workout", id, day, payload, workout.startTs * 1000L, workout.endTs * 1000L,
                        ownerHash = fingerprint(JSONObject().put("owner", workout.deviceId)),
                        originalStart = workout.startTs, originalEnd = workout.endTs)
                }
                flush()
                // Propagate only explicit, durable local dismissal markers. Never infer a deletion
                // from absence: archives, window limits, changing source selection and restore can
                // all legitimately hide records. Owner hashes are kept only in the local ledger.
                val dismissed = HashSet<DismissalKey>()
                for (marker in repository.dismissedSleepsUnion(active)) {
                    dismissed.add(DismissalKey("sleep", fingerprint(JSONObject().put("owner", marker.deviceId)),
                        marker.startTs, marker.endTs))
                }
                for (marker in repository.dismissedDetectedUnion(active)) {
                    dismissed.add(DismissalKey("workout", fingerprint(JSONObject().put("owner", marker.deviceId)),
                        marker.startTs, marker.endTs))
                }
                for (id in state.keys().asSequence().toList()) {
                    val entry = state.optJSONObject(id) ?: continue
                    if (!entry.has("ownerHash") || !entry.has("originalStart") || !entry.has("originalEnd")) continue
                    val key = DismissalKey(entry.optString("category"), entry.optString("ownerHash"),
                        entry.optLong("originalStart"), entry.optLong("originalEnd"))
                    if (!shouldPropagateDismissal(key, dismissed, id in seenSessions)) continue
                    // The same tombstone is retried after a lost response. A live record, if restored
                    // by ALKE's undo/re-detection path, takes precedence and receives a newer revision.
                    queue(key.category, id, entry.optString("day"), JSONObject(), deleted = true,
                        ownerHash = key.ownerHash, originalStart = key.start, originalEnd = key.end)
                }
                flush()
                // Bound each pass: refresh the current day and rotate one previous local day.
                // Local archives are not restored automatically; missing rows are not deletions.
                val oldest = todayDate.minusDays((SENSOR_HISTORY_DAYS - 1).toLong())
                val cursor = runCatching { LocalDate.parse(c.optString("sensorCursor")) }.getOrNull()
                    ?.takeIf { !it.isBefore(oldest) && it.isBefore(todayDate) } ?: oldest
                val sensorDays = listOf(todayDate, cursor).distinct()
                var partial = false
                for (sensorDay in sensorDays) {
                    currentCoroutineContext().ensureActive()
                    val day = sensorDay.toString()
                    val from = sensorDay.atStartOfDay(zone).toEpochSecond()
                    val to = minOf(sensorDay.plusDays(1).atStartOfDay(zone).toEpochSecond() - 1,
                        System.currentTimeMillis() / 1000L)
                    if (to < from) continue
                    val hr = repository.hrSamplesUnion(active, from, to, limit = 100001)
                    if (hr.size >= 100001) {
                        partial = true
                    } else {
                        // Stable 15-minute chunks; offsets in seconds from record start.
                        for ((slot, samples) in hr.sortedBy { it.ts }.groupBy { (it.ts - from) / 900L }) {
                            val base = from + slot * 900L
                            val packed = JSONArray()
                            for (sample in samples) packed.put(JSONArray().put(sample.ts - base).put(sample.bpm))
                            queue("heart_rate", "heart_rate:" + base, day,
                                JSONObject().put("encoding", "offset_s_bpm").put("samples", packed)
                                    .put("sampleCount", samples.size),
                                base * 1000L, (samples.last().ts + 1) * 1000L)
                        }
                    }
                    // Read the whole local day through ALKE's own RR channel selection and deduplication,
                    // then partition for transport only. These are observations, not a new HRV estimate.
                    val rr = repository.rrIntervalsUnion(active, from, to, limit = RR_READ_LIMIT)
                    if (rr.size >= RR_READ_LIMIT) {
                        partial = true
                    } else {
                        val ordered = rr.sortedWith(compareBy({ it.ts }, { it.seq }, { it.rrMs }, { it.ord ?: -1 }))
                        for ((slot, samples) in ordered.groupBy { (it.ts - from) / 300L }) {
                            val base = from + slot * 300L
                            for ((part, group) in samples.chunked(250).withIndex()) {
                                val packed = JSONArray()
                                for (beat in group) packed.put(JSONArray().put(beat.ts - base).put(beat.rrMs)
                                    .put(beat.seq).put(beat.ord ?: JSONObject.NULL))
                                queue("rr_interval", "rr_interval:" + base + ":" + part, day,
                                    JSONObject().put("encoding", "offset_s_rr_ms_seq_ord").put("samples", packed)
                                        .put("sampleCount", group.size),
                                    base * 1000L, (group.last().ts + 1) * 1000L)
                            }
                        }
                    }
                    flush()
                }
                val nextCursor = cursor.plusDays(1).takeIf { it.isBefore(todayDate) } ?: oldest
                c.put("sensorCursor", nextCursor.toString())
                c.put("lastSuccess", System.currentTimeMillis()).put("message",
                    if (partial) "Partial sync: sensor read limit reached" else "Health metrics sync complete")
                currentCoroutineContext().ensureActive()
                write(config(ctx), c)
                ListenableWorker.Result.success()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val http = (e as? SyncFailure)?.http
                c.put("message", if (http != null) "Sync failed (HTTP " + http + ")" else "Sync unavailable")
                write(config(ctx), c)
                if (http in listOf(400, 401, 403, 409, 413, 415)) ListenableWorker.Result.failure()
                else ListenableWorker.Result.retry()
            }
        }
    }
    internal data class DismissalKey(val category: String, val ownerHash: String, val start: Long, val end: Long)
    internal fun shouldPropagateDismissal(key: DismissalKey, explicit: Set<DismissalKey>, present: Boolean): Boolean =
        !present && key.category in setOf("sleep", "workout") && key.ownerHash.isNotBlank() &&
            key.start >= 0 && key.end > key.start && key in explicit
    private class SyncFailure(val http: Int) : Exception()
}
class WebSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = WebSync.run(applicationContext, inputData.getBoolean(WebSync.MANUAL_REQUEST, false))
}

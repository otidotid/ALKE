package com.otidotid.alke.websync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.room.InvalidationTracker
import androidx.work.*
import com.otidotid.alke.data.WhoopDatabase
import com.otidotid.alke.data.WhoopRepository
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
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

/** First integration slice: canonical merged daily metrics only. No original DB writes. */
internal object WebSync {
    private const val KEY_ALIAS = "alke_web_sync_v1"
    private const val PERIODIC = "alke-web-sync-periodic"
    private const val IMMEDIATE = "alke-web-sync-immediate"
    private val mutex = Mutex()
    @Volatile private var active = false
    private var observed = false
    private val tokenPattern = Regex("[a-fA-F0-9]{64}")
    private val dayPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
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
                .put("enabled", true).put("lastSuccess", prior.optLong("lastSuccess")).put("message", "Connected"))
        }
        active = true
        observe(ctx)
        schedule(ctx)
        enqueue(ctx)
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
        WhoopDatabase.get(app).invalidationTracker.addObserver(object : InvalidationTracker.Observer("dailyMetric") {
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
    fun enqueue(ctx: Context) {
        val work = OneTimeWorkRequestBuilder<WebSyncWorker>().setConstraints(constraints())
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
    suspend fun run(ctx: Context): ListenableWorker.Result = withContext(Dispatchers.IO) {
        mutex.withLock {
            val c = read(config(ctx))
            if (!c.optBoolean("enabled")) return@withLock ListenableWorker.Result.success()
            try {
                val token = unseal(c.getJSONObject("credential"))
                val origin = endpoint(c.getString("origin"))
                requireStrictServer(origin)
                val dao = WhoopDatabase.get(ctx).whoopDao()
                val active = dao.activeDeviceId() ?: "my-whoop"
                val rows = WhoopRepository(dao).daysMerged(active)
                val state = read(ledger(ctx))
                val batch = JSONArray()
                val pending = mutableListOf<String>()
                suspend fun flush() {
                    currentCoroutineContext().ensureActive()
                    if (batch.length() == 0) return
                    // Persist revision and fingerprint BEFORE send; a lost response retries the same revision.
                    write(ledger(ctx), state)
                    val envelope = JSONObject().put("schema_version", 1).put("source_id", "android-primary").put("records", batch)
                    val (http, response) = request(origin, token, envelope)
                    if (http != 200 || response == null || response.optString("status") != "ok" ||
                        response.optInt("submitted") != batch.length() || response.optString("revision_policy") != "strict-v1") throw SyncFailure(http)
                    pending.forEach { state.getJSONObject(it).put("acked", true) }
                    write(ledger(ctx), state)
                    pending.clear()
                    while (batch.length() > 0) batch.remove(batch.length() - 1)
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
                        number("steps", d.steps); number("activeKcalEst", d.activeKcalEst)
                        number("avgSdnn", d.avgSdnn); number("skinTempC", d.skinTempC)
                    }
                    val id = "daily:" + d.day
                    val hash = fingerprint(payload)
                    val prior = state.optJSONObject(id)
                    if (prior != null && prior.optString("hash") == hash && prior.optBoolean("acked")) continue
                    val rev = if (prior != null && prior.optString("hash") == hash) prior.getLong("revision")
                        else revision(prior?.optLong("revision") ?: 0, System.currentTimeMillis())
                    state.put(id, JSONObject().put("hash", hash).put("revision", rev).put("acked", false))
                    batch.put(JSONObject().put("category", "daily").put("record_id", id).put("local_day", d.day)
                        .put("revision", rev).put("deleted", 0).put("payload", payload))
                    pending.add(id)
                    if (batch.length() == 25) flush()
                }
                flush()
                c.put("lastSuccess", System.currentTimeMillis()).put("message", "Daily sync complete")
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
    private class SyncFailure(val http: Int) : Exception()
}
class WebSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = WebSync.run(applicationContext)
}

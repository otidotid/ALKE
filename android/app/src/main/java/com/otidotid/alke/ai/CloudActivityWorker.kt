package com.otidotid.alke.ai

import android.content.Context
import android.util.Log
import androidx.work.*
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.data.PersonalBackupBootstrap
import com.otidotid.alke.data.SecurePrefs
import com.otidotid.alke.ui.ProfileStore
import com.otidotid.alke.ui.ActiveWorkoutStore
import com.otidotid.alke.location.GpsSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** One-time user consent plus personal bearer stored only in Android encrypted prefs. */
internal object CloudActivitySettings {
    private const val FILE = "alke_activity_secure_v1"
    private const val STATE = "alke_activity_state_v1"
    private fun secure(c: Context) = SecurePrefs.of(c,FILE)
    private fun state(c: Context) = c.applicationContext.getSharedPreferences(STATE,Context.MODE_PRIVATE)
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    private val _dataRevision = MutableStateFlow(0L)
    val dataRevision = _dataRevision.asStateFlow()
    fun changed() { _dataRevision.value = _dataRevision.value + 1 }
    private fun configChanged() { _revision.value = _revision.value + 1 }
    fun token(c: Context): String? = runCatching {
        secure(c).takeIf { it.getBoolean("consent",false) }?.getString("token",null)?.takeIf { it.length >= 32 }
    }.getOrNull()
    fun enabled(c: Context) = token(c) != null
    fun sensitivity(c: Context) = ActivitySensitivity.fromStored(state(c).getString("sensitivity",null))
    fun setSensitivity(c: Context, value: ActivitySensitivity) {
        if (sensitivity(c) != value) {
            check(state(c).edit().putString("sensitivity",value.name).commit())
            configChanged()
            CloudActivityScheduler.request(c)
        }
    }
    fun configure(c: Context, token: String) {
        require(token.trim().length >= 32 && token.trim().none { it.isWhitespace() })
        check(secure(c).edit().putString("token",token.trim()).putBoolean("consent",true).commit())
        val now = System.currentTimeMillis()/1000L
        check(state(c).edit().remove("nextCloud").remove("cloudFailures").putLong("cursor",now/900L*900L-900L).remove(RETRIES).remove("last_deferred").remove("offload_revision").remove("applied_offload").putString("status","Waiting for cloud analysis").commit())
        configChanged()
        CloudActivityScheduler.ensure(c)
        CloudActivityScheduler.request(c)
    }
    fun disable(c: Context) {
        check(secure(c).edit().remove("token").putBoolean("consent",false).commit())
        CloudActivityScheduler.cancel(c)
        check(state(c).edit().remove(RETRIES).remove("last_deferred").commit())
        status(c,"Cloud detection off")
        configChanged()
    }
    fun cursor(c: Context) = state(c).getLong("cursor",System.currentTimeMillis()/1000L/900L*900L-900L)
    private const val RETRIES = "deferred_activity_windows_v2"
    fun retries(c: Context, now: Long) = ActivityRetryPolicy.decode(state(c).getString(RETRIES,null),now)
    fun lastDeferred(c: Context) = state(c).getBoolean("last_deferred",false)
    fun noteSelection(c: Context, deferred: Boolean) { check(state(c).edit().putBoolean("last_deferred",deferred).commit()) }
    fun finishWindow(c: Context, start: Long, deferred: Boolean, now: Long) {
        val editor = state(c).edit()
        if (!deferred) editor.putLong("cursor",start+900L)
        editor.putString(RETRIES,ActivityRetryPolicy.encode(retries(c,now).filterNot { it.start == start }))
        check(editor.commit())
    }
    fun deferWindow(c: Context, start: Long, deferred: Boolean, now: Long) {
        val items = retries(c,now)
        val next = ActivityRetryPolicy.fail(items.firstOrNull { it.start == start },start,now)
        val editor = state(c).edit().putString(RETRIES,ActivityRetryPolicy.encode(items.filterNot { it.start == start } + next))
        if (!deferred) editor.putLong("cursor",start+900L)
        check(editor.commit())
        configChanged()
    }
    /** A late offload is not a provider error and must not block newer windows. */
    fun deferSensorWindow(c: Context, start: Long, deferred: Boolean, now: Long, hash: String, delay: Long = 3600L) {
        val items = retries(c,now)
        val next = ActivityRetryPolicy.waitForSensor(start,now,hash,delay)
        val editor = state(c).edit().putString(RETRIES,ActivityRetryPolicy.encode(items.filterNot { it.start == start } + next))
        if (!deferred) editor.putLong("cursor",start+900L)
        check(editor.commit())
        configChanged()
    }
    // Offload callbacks record a generation only; the serialized Worker alone edits the retry queue.
    fun noteOffload(c: Context): Long {
        val revision = System.currentTimeMillis()
        state(c).edit().putLong("offload_revision",revision).apply()
        return revision
    }
    fun applyOffload(c: Context, now: Long) {
        val prefs = state(c)
        val revision = prefs.getLong("offload_revision",0L)
        if (revision <= prefs.getLong("applied_offload",0L)) return
        check(prefs.edit().putLong("applied_offload",revision)
            .putString(RETRIES,ActivityRetryPolicy.encode(ActivityRetryPolicy.wakeSensor(retries(c,now),now))).commit())
    }
    fun hasParked(c: Context) = retries(c,System.currentTimeMillis()/1000L).any { it.failures >= ActivityRetryPolicy.MAX_FAILURES }
    fun retryParked(c: Context) {
        val now = System.currentTimeMillis()/1000L
        check(state(c).edit().putString(RETRIES,ActivityRetryPolicy.encode(ActivityRetryPolicy.retryParked(retries(c,now),now))).commit())
        configChanged()
        CloudActivityScheduler.request(c)
    }
    fun nextCloud(c:Context) = state(c).getLong("nextCloud",0L)
    private const val ROUTE_MIGRATION = "provider_route_retry_migrated_735"
    fun needsProviderRouteRecheck(c: Context, now: Long): Boolean =
        ActivityRetryPolicy.shouldRecheckProviderRoute(state(c).getBoolean(ROUTE_MIGRATION,false),status(c),nextCloud(c),now)
    // Called only inside the serialized worker. No cursor, retries, evidence,
    // consent, tokens or previously accepted results are altered.
    fun migrateProviderRoute(c: Context, now: Long) {
        val prefs=state(c)
        if (prefs.getBoolean(ROUTE_MIGRATION,false)) return
        val release=needsProviderRouteRecheck(c,now)
        val edit=prefs.edit().putBoolean(ROUTE_MIGRATION,true)
        if (release) edit.remove("nextCloud").remove("cloudFailures")
        check(edit.commit())
        if (release) configChanged()
    }
    fun accepted(c:Context,now:Long) {
        state(c).edit().remove("cloudFailures").putLong("nextCloud",now+11L).apply()
    }
    fun hold(c:Context,result:CloudActivityClient.Outcome,now:Long) {
        val count=state(c).getInt("cloudFailures",0)
        val pause=ActivityRetryPolicy.pause(result.code,result.reason,result.after,count)
        val until=now+pause.seconds
        val clock=Instant.ofEpochSecond(until).atZone(ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        val detail="Activity hold · "+pause.label+" · "+clock
        state(c).edit().putInt("cloudFailures",if(result.reason=="cooldown") count else minOf(5,count+1))
            .putLong("nextCloud",until).putString("status",detail).apply()
        configChanged()
        CloudActivityScheduler.wake(c,until)
    }
    fun status(c: Context) = state(c).getString("status","Cloud detection off") ?: "Cloud detection off"
    fun status(c: Context, value: String) {
        if (status(c) != value) { state(c).edit().putString("status",value).apply(); configChanged() }
    }
}

internal object CloudActivityScheduler {
    private const val PERIODIC = "alke-activity-cloud-periodic"
    private const val TAG = "alke-activity-cloud"
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    fun ensure(c: Context) {
        if (!CloudActivitySettings.enabled(c)) return
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CloudActivityWorker>(15,TimeUnit.MINUTES)
                .setConstraints(online).addTag(TAG).build())
        // A pending old midnight wake must not delay the one-time verification
        // of the newly deployed provider routing. The Worker gate serializes it.
        if (CloudActivitySettings.needsProviderRouteRecheck(c,System.currentTimeMillis()/1000L)) {
            WorkManager.getInstance(c).enqueueUniqueWork("alke-activity-provider-route-735",ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CloudActivityWorker>().setConstraints(online).addTag(TAG).build())
        }
    }
    fun request(c: Context, delay: Long = 0) {
        if (!CloudActivitySettings.enabled(c)) return
        val cursor = CloudActivitySettings.cursor(c)
        WorkManager.getInstance(c).enqueueUniqueWork("alke-activity-window-$cursor",ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CloudActivityWorker>().setInitialDelay(delay,TimeUnit.SECONDS)
                .setConstraints(online).addTag(TAG).build())
    }
    fun afterOffload(c: Context) {
        if (!CloudActivitySettings.enabled(c)) return
        val revision = CloudActivitySettings.noteOffload(c)
        WorkManager.getInstance(c).enqueueUniqueWork("alke-activity-offload-$revision",ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CloudActivityWorker>().setConstraints(online).addTag(TAG).build())
    }
    // Distinct serial chain avoids KEEP dropping the continuation of the currently running request.
    fun continueQueue(c: Context) {
        if (!CloudActivitySettings.enabled(c)) return
        WorkManager.getInstance(c).enqueueUniqueWork("alke-activity-continuation",ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<CloudActivityWorker>().setInitialDelay(65,TimeUnit.SECONDS)
                .setConstraints(online).addTag(TAG).build())
    }
    fun wake(c:Context,until:Long) {
        if(!CloudActivitySettings.enabled(c)) return
        val delay=(until-System.currentTimeMillis()/1000L).coerceAtLeast(1L)
        WorkManager.getInstance(c).enqueueUniqueWork("alke-activity-wake-$until",ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CloudActivityWorker>().setInitialDelay(delay,TimeUnit.SECONDS)
                .setConstraints(online).addTag(TAG).build())
    }
    fun cancel(c: Context) { WorkManager.getInstance(c).cancelAllWorkByTag(TAG) }
}

/** Only aggregates measured samples; classification is performed exclusively by Cloudflare/Groq. */
class CloudActivityWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    companion object { private val gate = Mutex(); private const val LOG_TAG = "CloudActivity" }
    override suspend fun doWork(): Result = gate.withLock {
        withContext(Dispatchers.IO) {
            val c = applicationContext
            val token = CloudActivitySettings.token(c) ?: run {
                Log.i(LOG_TAG,"skip=no_activity_consent")
                return@withContext Result.success()
            }
            if (PersonalBackupBootstrap.needsInitialRestore(c)) {
                Log.i(LOG_TAG,"skip=initial_restore")
                return@withContext Result.success()
            }
            val app = c as? AlkeApplication ?: return@withContext Result.failure()
            CloudActivitySettings.migrateProviderRoute(c,System.currentTimeMillis()/1000L)
            val allowedAt=CloudActivitySettings.nextCloud(c)
            val checkAt=System.currentTimeMillis()/1000L
            if(allowedAt>checkAt) {
                Log.i(LOG_TAG,"skip=cloud_hold remainingSeconds=${allowedAt-checkAt}")
                CloudActivityScheduler.wake(c,allowedAt)
                return@withContext Result.success()
            }
            // An expired quota hold no longer establishes either failure or availability.
            // Keep the route unverified until the next eligible cloud response.
            if (ActivityRetryPolicy.isQuotaHold(CloudActivitySettings.status(c)))
                CloudActivitySettings.status(c,"Checking cloud availability")
            fun readiness(value: String) {
                if (CloudActivitySettings.status(c) != "Checking cloud availability")
                    CloudActivitySettings.status(c,value)
            }
            fun manualRecordingActive(): Boolean =
                ActiveWorkoutStore.from(c).hasSnapshot() || GpsSession.state.value.active
            // Leave pending sensor windows untouched until the existing manual recorder finishes.
            if (manualRecordingActive()) {
                Log.i(LOG_TAG,"skip=manual_recording")
                readiness("Manual recording in progress · cloud analysis paused")
                return@withContext Result.success()
            }
            val repo = app.repository
            val id = app.activeDeviceId
            if (id.isBlank()) {
                Log.i(LOG_TAG,"skip=no_active_device")
                return@withContext Result.success()
            }
            val now = System.currentTimeMillis()/1000L
            val latestEnd = now/900L*900L
            fun forward() = maxOf(CloudActivitySettings.cursor(c),(now-ActivityRetryPolicy.RETENTION)/900L*900L)
            fun due() = ActivityRetryPolicy.due(CloudActivitySettings.retries(c,now),now,latestEnd)
            fun continueIfPending() {
                if (forward() < latestEnd || due() != null) CloudActivityScheduler.continueQueue(c)
            }
            val profile = ProfileStore.from(c)
            try {
                CloudActivitySettings.applyOffload(c,now)
                // Drain at most 12 local windows and submit at most one changed snapshot per run.
                repeat(12) {
                    val forward = forward()
                    val retry = due()?.takeIf { forward >= latestEnd || !CloudActivitySettings.lastDeferred(c) }
                    val deferred = retry != null
                    val from = retry?.start ?: forward
                    val to = from+CloudActivityProtocol.WINDOW
                    if (to > latestEnd) {
                        Log.i(LOG_TAG,"skip=no_closed_window")
                        if(CloudActivitySettings.status(c).startsWith("Activity hold · "))
                            readiness("Waiting for wearable data")
                        return@withContext Result.success()
                    }
                    CloudActivitySettings.noteSelection(c,deferred)
                    val known = repo.cloudActivityExclusions(id,from,to)
                    val day = Instant.ofEpochSecond(from).atZone(ZoneId.systemDefault()).toLocalDate().toString()
                    val resting = repo.dayMerged(id,day)?.restingHr
                    val steps = repo.cloudStepSamplesUnion(id,from-1,to-1,1800)
                    val bins = CloudActivityProtocol.bins(from,
                        repo.hrSamplesUnion(id,from,to-1,1800),
                        repo.gravitySamplesUnion(id,from-1,to-1,1800),
                        steps,profile.stepTicksPerStep)
                    val gait = CloudActivityProtocol.gaitEvidence(from,steps)
                    val excluded = CloudActivityProtocol.excludes(known,from,to)
                    if (excluded.size == 1 && excluded[0].first <= from && excluded[0].second >= to) {
                        CloudActivitySettings.finishWindow(c,from,deferred,now)
                        return@repeat
                    }
                    val eligible = bins.indices.filter { index ->
                        val a = from+index*30L
                        excluded.none { CloudActivityProtocol.overlap(a,a+30,it.first,it.second) }
                    }
                    val usable = eligible.count { CloudActivityProtocol.usable(bins[it]) }
                    val sensitivity = CloudActivitySettings.sensitivity(c)
                    val hash = CloudActivityProtocol.sha256("$id:$sensitivity:$resting:$bins:$gait")
                    // Do not pay the cloud again for identical sensor evidence after an offload.
                    if (ActivityRetryPolicy.sameEvidence(retry,hash)) {
                        CloudActivitySettings.deferSensorWindow(c,from,deferred,now,hash,6*3600L)
                        return@repeat
                    }
                    val incomplete = eligible.any { !CloudActivityProtocol.usable(bins[it]) ||
                        bins[it][0] == null || bins[it][2] == null ||
                        (bins[it][4]?.toDouble() ?: 0.0) < 0.7 }
                    // The Worker can analyze two usable bins; keep the strict per-bin evidence
                    // contract, but never demand 70% coverage of the entire 15-minute window.
                    if (!ActivityRetryPolicy.canSubmit(usable)) {
                        val vendorMinutes = com.otidotid.alke.helio.HelioVendorInputs.minutes(repo,from,to)
                        val vendorEvents = com.otidotid.alke.helio.HelioVendorInputs.walkingEvents(
                            vendorMinutes,(sensitivity.gaitBins+1)/2).filter { e ->
                            excluded.none { CloudActivityProtocol.overlap(e.start,e.end,it.first,it.second) }
                        }
                        if (vendorEvents.isNotEmpty() && !manualRecordingActive() &&
                            CloudActivitySettings.token(c)==token && app.activeDeviceId==id) {
                            val added=repo.saveCloudActivityEvents(com.otidotid.alke.helio.HelioLab.ID,vendorEvents)
                            if(added>0) {
                                CloudActivitySettings.finishWindow(c,from,deferred,now)
                                readiness("Helio walking detected · $added new activities")
                                continueIfPending()
                                return@withContext Result.success()
                            }
                        }
                        if (ActivityRetryPolicy.awaitLateSensor(now,to)) {
                            CloudActivitySettings.deferSensorWindow(c,from,deferred,now,hash)
                            readiness("Waiting for wearable data")
                        } else {
                            CloudActivitySettings.finishWindow(c,from,deferred,now)
                            readiness("Insufficient sensor data")
                        }
                    } else {
                        val snapshot = CloudActivityProtocol.Snapshot(from,bins,resting,excluded,sensitivity,gait)
                        if (CloudActivitySettings.token(c) != token) return@withContext Result.success()
                        readiness("Waiting for cloud analysis")
                        val result = cloudRequests.send {
                            if (CloudActivitySettings.token(c) != token || app.activeDeviceId != id ||
                                manualRecordingActive() || CloudActivitySettings.sensitivity(c) != sensitivity)
                                return@send null
                            CloudActivityClient().detect(snapshot,token)
                        } ?: return@withContext Result.success()
                        Log.i(LOG_TAG,"outcome code=${result.code} validated=${result.response != null}")
                        if (CloudActivitySettings.token(c) != token) return@withContext Result.success()
                        val reply = result.response
                        if (reply == null) {
                            CloudActivitySettings.hold(c,result,System.currentTimeMillis()/1000L)
                            if (ActivityRetryPolicy.isWindowFailure(result.code) || result.reason=="invalid_snapshot") {
                                if (CloudActivitySettings.token(c) != token || manualRecordingActive() ||
                                    CloudActivitySettings.sensitivity(c) != sensitivity) return@withContext Result.success()
                                // Persist failed window and cursor in one commit; other windows can continue.
                                CloudActivitySettings.deferWindow(c,from,deferred,now)
                            }
                            // Global failures (auth, quota, provider outage) leave the cursor intact.
                            return@withContext Result.success()
                        }
                        CloudActivitySettings.accepted(c,System.currentTimeMillis()/1000L)
                        if (reply.status == "INSUFFICIENT_DATA" && ActivityRetryPolicy.awaitLateSensor(now,to)) {
                            if (CloudActivitySettings.token(c) != token || CloudActivitySettings.sensitivity(c) != sensitivity || manualRecordingActive()) return@withContext Result.success()
                            CloudActivitySettings.deferSensorWindow(c,from,deferred,now,hash)
                            CloudActivitySettings.status(c,"Waiting for wearable data")
                            continueIfPending()
                            return@withContext Result.success()
                        }
                        if (CloudActivitySettings.token(c) != token || CloudActivitySettings.sensitivity(c) != sensitivity || manualRecordingActive()) return@withContext Result.success()
                        // Recheck active device as offloads can adopt a new strap identity mid-request.
                        if (app.activeDeviceId != id) return@withContext Result.success()
                        val added = repo.saveCloudActivityEvents(id,reply.events)
                        // COMPLETE can be a partial-snapshot verdict. Keep that interval eligible
                        // for a changed historical upload, with existing activities excluded on replay.
                        if (incomplete && ActivityRetryPolicy.awaitLateSensor(now,to)) {
                            CloudActivitySettings.deferSensorWindow(c,from,deferred,now,hash)
                        } else CloudActivitySettings.finishWindow(c,from,deferred,now)
                        CloudActivitySettings.status(c,if (reply.status == "COMPLETE")
                            "Cloud analysis complete · $added new activities" else "Insufficient sensor data")
                        continueIfPending()
                        return@withContext Result.success()
                    }
                }
                if(forward()>=latestEnd && due()==null && CloudActivitySettings.status(c).startsWith("Activity hold · "))
                    readiness("Waiting for wearable data")
                Log.i(LOG_TAG,"skip=no_eligible_cloud_window")
                // Keep the most recent explicit status; do not overwrite successful analysis.
                continueIfPending()
                Result.success()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Log.w(LOG_TAG,"skip=local_processing_error")
                CloudActivitySettings.status(c,"Activity hold · Local processing error")
                Result.success()
            }
        }
    }
}

package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.analytics.SleepHypopneaRiskEngine
import com.otidotid.alke.data.WhoopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Read-only completed-night screening. A classified main-night result is immutable
 * for that local wake-day, including across process death and further daytime syncs.
 * The next wake-day is a different cache key. No Room migration or online calls.
 *
 * Both Today and Sleep use this SAME store; a Sleep result publishes a lightweight
 * revision so Today can update immediately without a per-heartbeat observer.
 */
internal object SleepHypopneaData {
    private const val PREFS = "alke_completed_night_hypopnea_v3"
    private val completedRevision = MutableStateFlow(0)
    val revision: StateFlow<Int> = completedRevision

    internal data class SyncState(val busy: Boolean, val whoopSync: Long?, val helioSync: Long?)
    private fun syncState(w: com.otidotid.alke.ble.LiveState, h: com.otidotid.alke.ble.LiveState) =
        SyncState(w.backfilling || w.analyzingHistory || h.backfilling || h.analyzingHistory,
            w.lastSyncAt, h.lastSyncAt)
    fun currentSyncState(vm: AppViewModel) = syncState(vm.whoopLive.value, vm.helioLive.value)
    fun syncStates(vm: AppViewModel) = combine(vm.whoopLive, vm.helioLive) { w, h -> syncState(w, h) }.distinctUntilChanged()

    // A morning's first computed verdict stays locked on purpose. The recorded
    // canonical span is provenance, NOT a reason to recalculate after an edit.
    internal data class LatestNight(
        val wakeDay: String?,
        val startTs: Long?,
        val endTs: Long?,
        val assessment: SleepHypopneaRiskEngine.Assessment,
    )

    private fun resultKey(activeStrapId: String, wakeTs: Long): String =
        "completed:" + localDayString(wakeTs)

    fun cached(
        context: Context,
        activeStrapId: String,
        wakeTs: Long,
        expectedStart:Long?=null,
    ): SleepHypopneaRiskEngine.Assessment? {
        if (wakeTs <= 0L) return null
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(resultKey(activeStrapId, wakeTs), null) ?: return null
        if(expectedStart!=null) {
            val fields=saved.split('|')
            if(fields.getOrNull(1)?.toLongOrNull()!=expectedStart || fields.getOrNull(2)?.toLongOrNull()!=wakeTs) return null
        }
        val risk = runCatching { SleepHypopneaRiskEngine.Risk.valueOf(saved.substringBefore('|')) }.getOrNull()
            ?: return null
        return if (risk == SleepHypopneaRiskEngine.Risk.LOW ||
                   risk == SleepHypopneaRiskEngine.Risk.MEDIUM ||
                   risk == SleepHypopneaRiskEngine.Risk.HIGH) {
            val fields = saved.split('|')
            SleepHypopneaRiskEngine.Assessment(risk, fields.getOrNull(3)?.toDoubleOrNull(),
                fields.getOrNull(4)?.toIntOrNull() ?: 0, fields.getOrNull(5) == "true",
                fields.getOrNull(6)?.takeIf { it.isNotBlank() }, fields.getOrNull(7)?.toIntOrNull() ?: 0,
                fields.getOrNull(8)?.toIntOrNull() ?: 0, fields.getOrNull(9) == "true",
                fields.getOrNull(10)?.toIntOrNull(), fields.getOrNull(11)?.toDoubleOrNull(), fields.getOrNull(12) == "true")
        } else null
    }

    @Synchronized private fun pinCompleted(
        context: Context,
        activeStrapId: String,
        wakeTs: Long,
        assessment: SleepHypopneaRiskEngine.Assessment,
        startTs: Long,
    ) {
        if (!assessment.isReady) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = resultKey(activeStrapId, wakeTs)
        // Same canonical bounds remain pinned; a corrected canonical window may replace
        // the previous result only once an eligible assessment is actually available.
        if (cached(context,activeStrapId,wakeTs,startTs)!=null) return
        val saved = listOf(assessment.risk.name, startTs, wakeTs, assessment.cvhrPatternsPerHour ?: "",
            assessment.validMinutes, assessment.usedRr, assessment.source.orEmpty(),
            assessment.spo2Samples, assessment.respiratorySamples, assessment.partialCoverage,
            assessment.vendorDesaturationRecords ?: "", assessment.vendorRecordsPerSessionHour ?: "",
            assessment.vendorBreathingSupport).joinToString("|")
        if (prefs.edit().putString(key, saved).commit()) {
            completedRevision.value = completedRevision.value + 1
        }
    }

    // Keep the historical Assessment API for legacy callers; the REAL ALKE
    // Today uses latestNight() to avoid carrying yesterday's risk into a new
    // wake-day with missing/insufficient records.
    suspend fun latest(
        context: Context,
        repo: WhoopRepository,
        activeStrapId: String,
        nowTs: Long = System.currentTimeMillis() / 1000L,
        syncInProgress: Boolean = false,
        canPin: () -> Boolean = { true },
    ): SleepHypopneaRiskEngine.Assessment =
        latestNight(context, repo, activeStrapId, nowTs = nowTs, syncInProgress = syncInProgress, canPin = canPin).assessment

    suspend fun latestNight(
        context: Context,
        repo: WhoopRepository,
        activeStrapId: String,
        habitualMidsleepSec: Long? = null,
        nowTs: Long = System.currentTimeMillis() / 1000L,
        syncInProgress: Boolean = false,
        canPin: () -> Boolean = { true },
    ): LatestNight = withContext(Dispatchers.IO) {
        val from = nowTs - 7L * 86_400L
        val imported = repo.sleepSessionsUnion(activeStrapId, from, nowTs)
        val computed = repo.computedSleepSessionsUnion(activeStrapId, from, nowTs)
        val merged = WhoopRepository.mergeSleepRichness(imported, computed) {
            localDayString(it.endTs)
        }
        val latestDay = merged.asSequence()
            .filter { it.endTs <= nowTs && it.endTs > it.effectiveStartTs }
            .groupBy { localDayString(it.endTs) }
            .toSortedMap(reverseOrder())
            .entries.firstOrNull()
        val currentWakeDay = localDayString(nowTs)
        if (latestDay == null || latestDay.key != currentWakeDay) {
            return@withContext LatestNight(
                currentWakeDay, null, null,
                cached(context, activeStrapId, nowTs)
                    ?: SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE),
            )
        }
        // Critically: DO NOT skip an invalid new morning and silently fall
        // back to a prior day's successful LOW/MEDIUM/HIGH assessment.
        // Main-night selection uses the same learned midsleep as Sleep's hero.
        val mainNight = mainSleepSpan(
            latestDay.value.sortedBy { it.effectiveStartTs },
            habitualMidsleepSec,
        )
        val risk = if (mainNight == null) {
            SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE)
        } else {
            forWindow(
                context, repo, activeStrapId,
                mainNight.first, mainNight.second, nowTs, syncInProgress, canPin,
            )
        }
        LatestNight(
            latestDay.key,
            mainNight?.first,
            mainNight?.second,
            risk,
        )
    }

    suspend fun forWindow(
        context: Context,
        repo: WhoopRepository,
        activeStrapId: String,
        startTs: Long,
        endTs: Long,
        nowTs: Long = System.currentTimeMillis() / 1000L,
        syncInProgress: Boolean = false,
        canPin: () -> Boolean = { true },
        persistResult: Boolean = true,
    ): SleepHypopneaRiskEngine.Assessment = withContext(Dispatchers.IO) {
        if (endTs > nowTs - 600L) {
            return@withContext SleepHypopneaRiskEngine.Assessment(
                SleepHypopneaRiskEngine.Risk.WAITING,
            )
        }
        if (startTs <= 0L || endTs - startTs !in 3L * 3600L..16L * 3600L) {
            return@withContext SleepHypopneaRiskEngine.Assessment(
                SleepHypopneaRiskEngine.Risk.UNAVAILABLE,
            )
        }
        // Pinned classifications take priority over ongoing daytime BLE offload.
        cached(context, activeStrapId, endTs,startTs)?.let { return@withContext it }

        if (syncInProgress) return@withContext SleepHypopneaRiskEngine.Assessment(
            SleepHypopneaRiskEngine.Risk.WAITING,
        )

        val candidates = mutableListOf<SleepHypopneaRiskEngine.Assessment>()
        val rotationInputs = mutableListOf<SleepHypopneaRiskEngine.RotationInput>()
        val helioId = com.otidotid.alke.helio.HelioLab.ID
        // Read only the selected overnight span, independently of source selection.
        // Types 39/43 are vendor desaturation observations; 57 and 74 are
        // deliberately not counted until event layout/units are verified.
        fun vendorValue(row: com.otidotid.alke.data.EventRow, key: String): Double? =
            runCatching { org.json.JSONObject(row.payloadJSON).optDouble(key) }.getOrNull()?.takeIf { it.isFinite() }
        val vendorWear = com.otidotid.alke.analytics.WearAwareStepsInputs.confirmedHelioMinutes(
            repo.stepEvidenceEvents(helioId,"helio_minute_wear",startTs,endTs-1L,2000)
                .map { it.ts to vendorValue(it,"value") },
            repo.stepEvidenceEvents(helioId,"helio_minute_steps",startTs,endTs-1L,2000)
                .map { it.ts to vendorValue(it,"value") },
        )
        val vendorTimes = listOf("helio_osa_event_39","helio_osa_event_43").flatMap { kind ->
            repo.stepEvidenceEvents(helioId,kind,startTs,endTs-1L,65000)
                .filter { vendorValue(it,"spo2Decrease")?.let { v -> v in 1.0..100.0 } == true }
                .map { it.ts }
        }
        for (id in repo.recordedPulseSourceIds(startTs, endTs)) {
            val rr = repo.hypopneaRrForSource(activeStrapId, id, startTs, endTs)
            val hr = repo.hrBucketsForDevice(id, startTs, endTs, bucketSeconds = 5L)
            val result = if (id == helioId) {
                // Zepp vendor summaries are stored as typed events. Never reinterpret them as
                // an airflow waveform, continuous SpO2 or beat intervals.
                fun value(event: com.otidotid.alke.data.EventRow): Double? =
                    runCatching { org.json.JSONObject(event.payloadJSON).optDouble("value") }
                        .getOrNull()?.takeIf { it.isFinite() }
                val wear = com.otidotid.alke.analytics.WearAwareStepsInputs.confirmedHelioMinutes(
                    repo.stepEvidenceEvents(id, "helio_minute_wear", startTs, endTs - 1L, 2000)
                        .map { it.ts to value(it) },
                    repo.stepEvidenceEvents(id, "helio_minute_steps", startTs, endTs - 1L, 2000)
                        .map { it.ts to value(it) },
                )
                rotationInputs += SleepHypopneaRiskEngine.RotationInput(id, hr, wear)
                val spo2 = repo.stepEvidenceEvents(id, "helio_sleep_spo2", startTs, endTs - 1L, 65000)
                    .count { value(it)?.let { v -> v in 80.0..100.0 } == true }
                val resp = repo.stepEvidenceEvents(id, "helio_resp", startTs, endTs - 1L, 65000)
                    .count { value(it)?.let { v -> v in 4.0..40.0 } == true }
                withContext(Dispatchers.Default) {
                    val genuineRr = SleepHypopneaRiskEngine.assess(startTs, endTs, nowTs, rr, emptyList())
                    if (genuineRr.isReady) genuineRr.copy(source = "Helio · beat intervals",
                        spo2Samples = spo2, respiratorySamples = resp)
                    else SleepHypopneaRiskEngine.assessHelio(startTs, endTs, nowTs, hr, wear, spo2, resp)
                }
            } else {
                val gravity = repo.gravitySamplesForDevice(id, startTs, endTs, limit = 65_000)
                val resp = repo.respSamples(id, startTs, endTs, limit = 65_000)
                val events = repo.stepWearEvents(id, startTs - 14L * 86400L, endTs - 1L, 65000)
                    .map { row -> com.otidotid.alke.analytics.HeartRhythmEngine.WearEvidence(row.ts, when {
                        row.kind.startsWith("WRIST_ON(") -> true
                        row.kind.startsWith("WRIST_OFF(") -> false
                        else -> null
                    }) }.toMutableList()
                val contacts = try {
                    repo.standardHrContacts(id, startTs - 14L * 86400L, endTs - 1L, 65000)
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { emptyList() }
                for (contact in contacts) {
                    val worn = when (contact.contact) {
                        com.otidotid.alke.protocol.StandardHrContact.SUPPORTED_DETECTED -> true
                        com.otidotid.alke.protocol.StandardHrContact.SUPPORTED_NOT_DETECTED -> false
                        else -> continue
                    }
                    events += com.otidotid.alke.analytics.HeartRhythmEngine.WearEvidence(contact.ts, worn)
                }
                val supportedMinutes = (gravity.map { it.ts / 60L } + resp.map { it.ts / 60L }).toHashSet()
                val wear = (startTs / 60L..(endTs - 1L) / 60L).filterTo(hashSetOf()) { minute ->
                    val state = com.otidotid.alke.analytics.HeartRhythmEngine.wearState(
                        maxOf(startTs, minute * 60L), minOf(endTs, minute * 60L + 60L), events)
                    state == true || (state == null && minute in supportedMinutes)
                }
                rotationInputs += SleepHypopneaRiskEngine.RotationInput(id, hr, wear, gravity)
                withContext(Dispatchers.Default) {
                    SleepHypopneaRiskEngine.assess(startTs, endTs, nowTs, rr, hr, resp, gravity)
                        .let { it.copy(source = if (it.usedRr) "Wearable · beat intervals" else "Wearable · pulse HR") }
                }
            }
            candidates += result
            // Earlier adequately observed beat intervals retain existing priority.
            if (result.isReady && result.usedRr && !result.partialCoverage) break
        }
        val single = SleepHypopneaRiskEngine.selectSource(candidates)
        val pulseResult = if (!single.isReady || single.partialCoverage) {
            val rotated = withContext(Dispatchers.Default) {
                SleepHypopneaRiskEngine.assessRotatedPulse(startTs, endTs, nowTs, rotationInputs)
            }
            if (rotated.isReady && (!single.isReady || rotated.validMinutes > single.validMinutes)) rotated else single
        } else single
        val result = SleepHypopneaRiskEngine.withVendorEvidence(pulseResult,startTs,endTs,vendorTimes,vendorWear)
        currentCoroutineContext().ensureActive()
        if (!canPin()) return@withContext SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.WAITING)
        if (!persistResult) return@withContext result
        pinCompleted(context, activeStrapId, endTs, result, startTs)
        cached(context, activeStrapId, endTs,startTs) ?: result
    }
}

/** Tiny single-use navigation intent; Today points to the actual Sleep detail. */
internal object SleepHypopneaNavigation {
    private val pending = androidx.compose.runtime.mutableStateOf(false)
    val showDetailRequested: Boolean get() = pending.value

    fun requestDetail() { pending.value = true }
    fun consumeDetail(): Boolean {
        if (!pending.value) return false
        pending.value = false
        return true
    }
}

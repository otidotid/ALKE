package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.analytics.AdaptivePhysiologicalHr as Engine
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.data.WorkoutRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Only reads measured local data; no schema migration, external service or cloud estimator. */
internal object AdaptiveHrEvidence {
    private val mutex = Mutex()

    private suspend fun workouts(repo: WhoopRepository, device: String, from: Long, to: Long, limit: Int): List<WorkoutRow> {
        val rows = repo.workoutsForPaceCalibration(from,to,limit)
        return WorkoutEditing.filterDismissed(repo.applySessionCorrections(rows),repo.dismissedDetectedUnion(device))
            .filter { it.endTs > it.startTs && it.endTs <= to }
    }

    suspend fun refresh(repo: WhoopRepository, profile: ProfileStore, device: String) = mutex.withLock {
        val now = System.currentTimeMillis()/1000L
        val old = profile.physiologicalCalibration
        val cadence = if (old?.restingHr == null || old.maxHr == null) Engine.DAY else Engine.WEEK
        if (old != null && now >= old.reviewedAt && now - old.reviewedAt < cadence) return@withLock
        val dob = profile.dateOfBirthMillis
        val prior = profile.hrMaxAuto
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val next = withContext(Dispatchers.IO) {
            val rest = repo.daysMerged(device).filter { it.day >= today.minusDays(14).toString() && it.day < today.toString() }
                .distinctBy { it.day }.mapNotNull { it.restingHr?.toInt() }
            val rows = workouts(repo,device,now-Engine.LOOKBACK,now,Engine.MAX_SESSIONS)
            // Deduplicate overlapping activity records before accepting independent days.
            val spans = Engine.union(rows.filter { it.endTs-it.startTs in 120L..28800L }
                .map { Engine.Span(it.startTs,it.endTs) })
            val peaks = spans.mapNotNull { span ->
                val data = repo.hrSamplesUnion(device,span.start,span.end)
                val peak = Engine.sustainedPeak(data) ?: return@mapNotNull null
                Engine.DayPeak(Instant.ofEpochSecond(span.start).atZone(zone).toLocalDate().toString(),peak)
            }
            Engine.calibrate(now,prior,old,rest,peaks)
        }
        if (profile.dateOfBirthMillis == dob) profile.savePhysiologicalCalibration(next)
    }

    /** Exact Worker v679 alke-hr-zones-v1. All elapsed seconds use current bounds.
     * A missing, stale or incomplete model never becomes invented exposure. */
    suspend fun context(context: Context): JSONObject? = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? AlkeApplication ?: return@withContext null
        val profile = ProfileStore.from(context)
        val model = profile.physiologicalHrModel
        val now = System.currentTimeMillis()/1000L
        if (model.reviewedAt <= 0L || model.reviewedAt > now || model.maxHr !in 80..250 ||
            model.lower.size != 5 || model.lower.any { it !in 30..model.maxHr }) return@withContext null
        val repo = app.repository
        val device = app.activeDeviceId
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val start = today.minusDays(14).atStartOfDay(zone).toEpochSecond()
        val end = today.atStartOfDay(zone).toEpochSecond()
        // One extra day captures midnight-crossing sessions. If cap is hit, withhold windows.
        val rows = workouts(repo,device,start-Engine.DAY,end,1000)
        val windows = JSONArray()
        if (rows.size < 1000) for ((period,offset) in listOf("LAST_7_COMPLETE_DAYS" to 7L,"PREVIOUS_7_COMPLETE_DAYS" to 14L)) {
            val from = today.minusDays(offset).atStartOfDay(zone).toEpochSecond()
            val to = today.minusDays(offset-7).atStartOfDay(zone).toEpochSecond()
            val spans = Engine.union(rows.map { Engine.Span(maxOf(from,it.startTs),minOf(to,it.endTs)) })
            val counts = LongArray(6)
            var eligible = 0L
            for (span in spans) {
                eligible += span.end-span.start
                // Read each bounded interval, retaining the missing-time denominator.
                val data = repo.hrSamplesUnion(device,span.start,span.end)
                val seconds = Engine.measuredSeconds(data,span,model)
                for (i in counts.indices) counts[i] += seconds[i]
            }
            windows.put(JSONObject().put("period",period).put("startTs",from).put("endTs",to)
                .put("eligibleSeconds",eligible).put("observedSeconds",counts.sum())
                .put("zoneSeconds",JSONArray(counts.toList())).put("source","MEASURED_HR_REBINNED"))
        }
        // Model changed mid-read: withhold rather than send old boundaries paired with new data.
        if (model != profile.physiologicalHrModel) return@withContext null
        JSONObject().put("schemaVersion","alke-hr-zones-v1").put("generatedAt",now)
            .put("calibratedAt",model.reviewedAt).put("method",model.method)
            .put("maxHr",model.maxHr).put("restingHr",model.restingHr ?: JSONObject.NULL)
            .put("maxHrSource",model.maxSource).put("restingHrSource",model.restSource)
            .put("lowerBpm",JSONArray(model.lower)).put("confidence",model.confidence).put("windows",windows)
    }
}

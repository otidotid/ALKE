package com.otidotid.alke.helio

import com.otidotid.alke.data.*
import org.openstrap.protocol.history.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** Calibrated vendor quantities are kept separate from raw WHOOP ADC/counter representations. */
internal class HelioHistoryStore(private val repo: WhoopRepository, private val id: String, private val zone: ZoneId) {
    private val touched = sortedSetOf<LocalDate>()
    private fun date(ts: Long) = Instant.ofEpochSecond(ts).atZone(zone).toLocalDate()
    private fun goodTime(ts: Long) = ts in 1700000000L..(System.currentTimeMillis()/1000 + 300)
    suspend fun accept(records: List<HistoryRecord>, historyCode: Int? = null) {
        val hr = ArrayList<HrRow>()
        val events = ArrayList<EventEntry>()
        fun event(ts: Long, kind: String, value: Number) {
            if (!goodTime(ts)) return
            events += EventEntry(ts, "helio_"+kind, JSONObject().put("value", value).toString())
            touched += date(ts)
        }
        // Vendor fields are preserved as provenance, never substituted for
        // ALKE-derived scores or converted from unverified units.
        fun fields(vararg pairs: Pair<String,Any?>): JSONObject = JSONObject().apply {
            for ((key, v) in pairs) {
                if (v == null || (v is Float && !v.isFinite()) || (v is Double && !v.isFinite())) continue
                put(key,v)
            }
        }
        // Keep vendor observations separate from ALKE scores. Preserve fields
        // without assigning an apnea/hypopnea label or treating ODI as AHI.
        fun breathingEvidence(ts: Long, kind: String, payload: JSONObject) {
            if (goodTime(ts)) events += EventEntry(ts, "helio_"+kind, payload.toString())
        }
        for (r in records) {
            if (!goodTime(r.timestamp)) continue
            if (r !is SpO2OsaEvent && r !is OsaResult && r !is SleepRespiratoryEvent) touched += date(r.timestamp)
            when (r) {
                is ActivitySample -> if (!r.isBlank) {
                    // Bank actual historical wear independently of HR and step validity.
                    // No record / blank slot is UNKNOWN, not an off-body observation.
                    // The pinned Unstrap protocol documents modes 0..9; other modes are not
                    // confirmed wear evidence. Preserve the existing raw import for compatibility.
                    event(r.timestamp, "minute_wear", when {
                        r.mode !in 0..9 -> -1
                        r.isWorn -> 1
                        else -> 0
                    })
                    if (r.isWorn) {
                        r.heartRate?.let { hr += HrRow(r.timestamp, it) }
                        if (r.steps in 0..254) event(r.timestamp, "minute_steps", r.steps)
                        val extra = fields("rawMode" to r.rawMode,"mode" to r.mode,"intensity" to r.intensity)
                        r.sleepExtra?.let { extra.put("sleepExtra",fields("retain" to it.retain,
                            "sleepPostureAndProb" to it.sleepPostureAndProb,"sleepProbDeep" to it.sleepProbDeep,
                            "sleepProbRem" to it.sleepProbRem)) }
                        breathingEvidence(r.timestamp,"activity_detail",extra)
                    }
                }
                is SecondHeartRate -> r.heartRate?.let { hr += HrRow(r.timestamp, it) }
                is SpotHeartRate -> r.heartRate?.let { hr += HrRow(r.timestamp, it) }
                is HrvRmssd -> if (r.rmssd in 1..250) event(r.timestamp, "rmssd", r.rmssd)
                is HrvSdnn -> if (r.sdnnMs in 1.0..400.0) event(r.timestamp, "sdnn", r.sdnnMs)
                is RestingHeartRate -> if (r.heartRate in 30..120) event(r.timestamp, "rhr", r.heartRate)
                is RestHrRealtime -> {
                    if (r.realtimeRestHr in 30..120) event(r.timestamp, "rhr_realtime", r.realtimeRestHr)
                    breathingEvidence(r.timestamp,"rhr_baseline_raw",fields("baseline" to r.restHrBaseline,"level" to r.level))
                }
                is SpO2Reading -> if (r.isPlausible) {
                    event(r.timestamp, "spo2", r.spo2)
                    r.history?.let { breathingEvidence(r.timestamp,"spo2_history_raw",
                        fields("auto" to r.isAuto,"history" to JSONArray(it))) }
                }
                is SleepSpO2Sample -> if (r.spo2 in 80..100) {
                    event(r.timestamp, "sleep_spo2", r.spo2)
                    val payload = fields("timeRaw" to r.time)
                    r.v2?.let {
                        fun enc(v: ByteArray) = android.util.Base64.encodeToString(v,android.util.Base64.NO_WRAP)
                        payload.put("high",enc(it.high)).put("low",enc(it.low))
                            .put("signalQuality",enc(it.signalQuality)).put("extend",enc(it.extend))
                    }
                    breathingEvidence(r.timestamp,"sleep_spo2_quality_raw",payload)
                }
                is SleepBreathRate -> if (r.breathRate in 4..40) {
                    event(r.timestamp, "resp", r.breathRate)
                    breathingEvidence(r.timestamp,"resp_quality_raw",fields("snr" to r.snr,"channel" to r.channel))
                }
                is DailyMaxHeartRate -> if (r.maxHeartRate in 30..220)
                    breathingEvidence(r.timestamp,"daily_max_exercise_hr",fields("value" to r.maxHeartRate))
                is RecoveryHeartRate -> breathingEvidence(r.timestamp,"recovery_hr_raw",
                    fields("trackId" to r.trackId,"samples" to JSONArray(r.samples)))
                is TodayActivityExtended -> if (r.version != 255) breathingEvidence(r.timestamp,"extended_activity_raw",fields(
                    "version" to r.version,"distanceType" to r.distanceType,"floorCount" to r.floorCount,
                    "runDuration" to r.runDuration,"fatBurnDuration" to r.fatBurnDuration,
                    "standDuration" to r.standDuration,"walkDuration" to r.walkDuration,"sitDuration" to r.sitDuration,
                    "steps" to r.steps,"calories" to r.calories,"distanceCm" to r.distanceCm))
                is PaiRecord -> breathingEvidence(r.timestamp,"pai_vendor",fields(
                    "dailyPai" to r.dailyPai,"totalPai" to r.totalPai,"lowZonePai" to r.lowZonePai,
                    "mediumZonePai" to r.mediumZonePai,"highZonePai" to r.highZonePai,
                    "lowZoneMinutes" to r.lowZoneMinutes,"mediumZoneMinutes" to r.mediumZoneMinutes,
                    "highZoneMinutes" to r.highZoneMinutes,"restHr" to r.restHr,"maxHr" to r.maxHr))
                is SportEffect -> breathingEvidence(r.timestamp,"sport_effect_vendor",fields(
                    "maximalHeartRate" to r.maximalHeartRate,"epoc" to r.epoc,"vo2max" to r.vo2max,
                    "aerobicTrainingEffect" to r.aerobicTrainingEffect,"anaerobicTrainingEffect" to r.anaerobicTrainingEffect,
                    "recoveryTimeMinutes" to r.recoveryTimeMinutes,"trainingLoadWeekly" to r.trainingLoadWeekly,
                    "trainingLoadMonthly" to r.trainingLoadMonthly,"optimalLoadMin" to r.optimalLoadMin,
                    "optimalLoadMax" to r.optimalLoadMax,"lastValidVo2max" to r.lastValidVo2max))
                is RawHistoryRecord -> if (r.code == 66 && r.raw.size in 1..65536)
                    breathingEvidence(r.timestamp,"sleep_plan_raw",fields("type" to r.code,
                        "rawBase64" to android.util.Base64.encodeToString(r.raw,android.util.Base64.NO_WRAP)))
                is SpO2OsaEvent -> {
                    // Separate the short alternate format from the primary type
                    // so it cannot replace the longer record at the same timestamp.
                    val code = if (historyCode == 43) 43 else 39
                    val payload = JSONObject().put("type", code).put("spo2Decrease", r.spo2Decrease)
                    r.spo2?.let { payload.put("spo2", JSONArray(it)) }
                    r.heartRate?.let { payload.put("heartRate", JSONArray(it)) }
                    breathingEvidence(r.timestamp, "osa_event_$code", payload)
                }
                is OsaResult -> {
                    val payload = JSONObject().put("type", 74)
                        .put("odiValidTime", r.odiValidTime).put("odiRefined", r.odiRefined)
                        .put("odiScore", r.odiScore).put("odiDispCode", r.odiDispCode)
                        .put("version", r.version).put("odNumRefined", r.odNumRefined)
                    val rawEvents = JSONArray()
                    r.events.forEach { rawEvents.put(JSONObject().put("odTime", it.odTime)
                        .put("odValue", it.odValue).put("odDuration", it.odDuration)) }
                    breathingEvidence(r.timestamp, "odi_result", payload.put("rawEvents", rawEvents))
                }
                is SleepRespiratoryEvent -> if (r.raw.size == 569) {
                    breathingEvidence(r.timestamp, "respiratory_event_raw",
                        JSONObject().put("type", 57).put("tzQuarters", r.tzQuarters)
                            .put("rawBase64", android.util.Base64.encodeToString(r.raw, android.util.Base64.NO_WRAP)))
                }
                is SkinTemperatureSample -> {
                    r.skinCelsius?.let { event(r.timestamp, "temp_c", it) }
                    r.ambientCentiCelsius?.let { breathingEvidence(r.timestamp,"ambient_temp_raw",fields("centiCelsius" to it)) }
                }
                is StressSample -> if (!r.isLikelyGap && r.stress in 1..100) event(r.timestamp, "vendor_stress", r.stress)
                is SleepResult -> {
                    val main = r.mainStages.filter { it.stop >= it.start && it.type != SleepStageType.UNKNOWN }
                    if (main.isNotEmpty()) {
                        val start = r.resolveTime(main.first().start, zone)
                        val end = r.resolveTime(r.mainSleepEndFixed.takeIf { it > main.first().start } ?: main.last().stop+1, zone)
                        saveSleep(start, end, main, r)
                        breathingEvidence(end,"sleep_result_vendor",fields("startTs" to start,"endTs" to end,
                            "sleepScore" to r.sleepScore,"averageHeartRate" to r.averageHeartRate,
                            "onBedTimeRaw" to r.onBedTime,"offBedTimeRaw" to r.offBedTime,"version" to r.version))
                    }
                    for (nap in r.shortSleeps) {
                        val start = r.resolveTime(nap.start, zone)
                        val end = r.resolveTime(nap.stop+1, zone)
                        val stages = r.shortStages.filter { it.start >= nap.start && it.stop <= nap.stop && it.type != SleepStageType.UNKNOWN }
                        if (stages.isNotEmpty()) saveSleep(start, end, stages, r)
                    }
                }
                is WorkoutSummary -> {
                    val duration = r.totalTime?.takeIf { it in 60..86400 } ?: r.exerciseTime?.takeIf { it in 60..86400 } ?: continue
                    val end = r.timestamp + duration
                    if (!goodTime(end)) continue
                    val sport = when(r.sportType) {
                        1,11 -> "Running"; 2 -> "Treadmill run"; 3 -> "Walking"; 4,8,143 -> "Cycling"
                        6,7 -> "Swimming"; 15,224 -> "Hiking"; 40 -> "Treadmill walk"; 52 -> "Strength training"
                        else -> "Other"
                    }
                    breathingEvidence(r.timestamp,"workout_summary_vendor",fields(
                        "sportType" to r.sportType,"subtype" to r.subtype,"totalTime" to r.totalTime,
                        "exerciseTime" to r.exerciseTime,"minHeartRate" to r.minHeartRate,
                        "aerobicTrainingEffect" to r.aerobicTrainingEffect,"anaerobicTrainingEffect" to r.anaerobicTrainingEffect,
                        "trainingLoad" to r.trainingLoad,"vo2max" to r.vo2max))
                    repo.saveCandidateWorkoutsNoOverlap(listOf(WorkoutRow(
                        deviceId = id, startTs = r.timestamp, endTs = end, sport = sport, source = "helio",
                        durationS = r.exerciseTime?.takeIf { it in 1..duration }?.toDouble() ?: duration.toDouble(),
                        energyKcal = r.calories?.takeIf { it >= 0 }?.toDouble(),
                        avgHr = r.averageHeartRate?.takeIf { it in 30..220 }, maxHr = r.maxHeartRate?.takeIf { it in 30..220 },
                        steps = r.steps?.takeIf { it >= 0 }
                    )))
                }
                is WorkoutDetail -> {
                    r.heartRate.forEach { (ms,bpm) -> if (goodTime(ms/1000) && bpm in 30..220) hr += HrRow(ms/1000,bpm) }
                    val rawEvents = JSONArray()
                    r.events.forEach { (ms,code) -> rawEvents.put(fields("epochMs" to ms,"code" to code)) }
                    if (rawEvents.length()>0) breathingEvidence(r.timestamp,"workout_events_raw",fields("events" to rawEvents))
                }
                else -> Unit
            }
        }
        repo.insert(StreamBatch(hr=hr.filter { it.bpm in 30..220 }.distinctBy { it.ts }, events=events.distinctBy { it.ts to it.kind }),id)
    }
    private suspend fun saveSleep(start: Long, end: Long, stages: List<org.openstrap.protocol.history.SleepStage>, r: SleepResult) {
        if (!goodTime(start) || !goodTime(end) || end-start !in 60..72000) return
        val json = JSONArray()
        var asleep = 0L
        var coveredEnd = start
        for (s in stages.sortedBy { it.start }) {
            val lo = maxOf(start, coveredEnd, r.resolveTime(s.start, zone))
            val hi = minOf(end, r.resolveTime(s.stop+1, zone))
            if (hi <= lo) continue
            val label = when(s.type) { SleepStageType.AWAKE -> "wake"; SleepStageType.LIGHT -> "light"; SleepStageType.DEEP -> "deep"; SleepStageType.REM -> "rem"; else -> continue }
            if (label != "wake") asleep += hi-lo
            json.put(JSONObject().put("start",lo).put("end",hi).put("stage",label))
            coveredEnd = hi
        }
        if (json.length()==0) return
        repo.upsertSleepSessions(listOf(SleepSession(id,start,end,efficiency=asleep.toDouble()/(end-start),stagesJSON=json.toString())))
        touched += date(end)
    }
    suspend fun refreshDays() {
        // Include yesterday and today for a new or revised overnight sleep record.
        val days = (touched + LocalDate.now(zone) + LocalDate.now(zone).minusDays(1)).distinct()
        for (day in days) {
            val from = day.atStartOfDay(zone).toEpochSecond()
            val to = day.plusDays(1).atStartOfDay(zone).toEpochSecond()-1
            val events = repo.events(id,from-86400,to,200000)
            fun values(kind: String, lo: Long=from, hi: Long=to): List<Double> =
                events.filter { it.kind=="helio_"+kind && it.ts in lo..hi }
                    .mapNotNull { runCatching { JSONObject(it.payloadJSON ?: "").getDouble("value") }.getOrNull()?.takeIf { n -> n.isFinite() } }
            fun median(v: List<Double>): Double? = v.sorted().let { if(it.isEmpty()) null else (it[(it.size-1)/2]+it[it.size/2])/2 }
            val sleeps = repo.sleepSessionsForDevice(id,from-86400,to,128).filter { it.endTs in from..to }
            val main = sleeps.maxByOrNull { it.endTs-it.startTs }
            val lo = main?.startTs
            val hi = main?.endTs
            fun night(kind: String): Double? = if(lo!=null && hi!=null) median(values(kind,lo,hi)) else null
            val steps = values("minute_steps").takeIf { it.isNotEmpty() }?.sum()?.roundToInt()
            val rhr = median(values("rhr"))?.roundToInt() ?: night("rhr_realtime")?.roundToInt()
            val hrv = night("rmssd")
            val sdnn = night("sdnn")
            val temp = night("temp_c")
            val oxygen = night("sleep_spo2") ?: night("spo2")
            val respiratory = night("resp")
            val old = repo.dailyMetrics(id,day.toString(),day.toString()).firstOrNull() ?: DailyMetric(id,day.toString())
            if (main != null && (hrv!=null || rhr!=null)) repo.upsertSleepSessions(listOf(main.copy(restingHr=rhr?:main.restingHr, avgHrv=hrv?:main.avgHrv)))
            val durations = mutableMapOf<String,Double>()
            for (sleep in sleeps) {
                val seg = runCatching { JSONArray(sleep.stagesJSON ?: "[]") }.getOrDefault(JSONArray())
                for (i in 0 until seg.length()) {
                    val s=seg.getJSONObject(i)
                    val name=s.getString("stage")
                    val min=(s.getLong("end")-s.getLong("start"))/60.0
                    if (min>0) durations[name]=(durations[name]?:0.0)+min
                }
            }
            val total = if(durations.isEmpty()) null else listOf("light","deep","rem").sumOf { durations[it]?:0.0 }
            val updated = old.copy(
                totalSleepMin=total?:old.totalSleepMin, efficiency=main?.efficiency?:old.efficiency,
                deepMin=durations["deep"]?:old.deepMin, lightMin=durations["light"]?:old.lightMin, remMin=durations["rem"]?:old.remMin,
                restingHr=rhr?:old.restingHr, avgHrv=hrv?:old.avgHrv, avgSdnn=sdnn?:old.avgSdnn,
                spo2Pct=oxygen?:old.spo2Pct, skinTempC=temp?:old.skinTempC, respRateBpm=respiratory?:old.respRateBpm, steps=steps?:old.steps
            )
            if (updated != old) repo.upsertDailyMetrics(listOf(updated))
        }
    }
}

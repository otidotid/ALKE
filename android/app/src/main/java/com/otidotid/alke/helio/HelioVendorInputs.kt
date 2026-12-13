package com.otidotid.alke.helio

import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.ai.CloudActivityProtocol
import org.json.JSONObject

/** Categorical vendor observations, not synthetic accelerometry or RR. */
internal object HelioVendorInputs {
    data class Minute(val ts: Long, val mode: Int, val steps: Int?)
    data class Span(val start: Long, val end: Long)
    const val ORIGIN_PREFIX = "helio-vendor:"
    suspend fun minutes(repo: WhoopRepository, from: Long, to: Long): List<Minute> {
        if (to <= from || to-from>172800L) return emptyList()
        val id = HelioLab.ID
        val steps = repo.stepEvidenceEvents(id,"helio_minute_steps",from,to-1L,3000)
            .mapNotNull { row ->
                val n = runCatching { JSONObject(row.payloadJSON).getInt("value") }.getOrNull()
                if (n != null && n in 0..254) row.ts to n else null
            }.toMap()
        val wear = repo.stepEvidenceEvents(id,"helio_minute_wear",from,to-1L,3000)
            .filter { runCatching { JSONObject(it.payloadJSON).getInt("value") == 1 }.getOrDefault(false) }
            .map { it.ts }.toSet()
        return repo.stepEvidenceEvents(id,"helio_activity_detail",from,to-1L,3000)
            .mapNotNull { row ->
                val mode = runCatching { JSONObject(row.payloadJSON).getInt("mode") }.getOrNull()
                if (row.ts < from || row.ts > to-60L || row.ts !in wear || mode == null || mode !in 0..9) null
                else Minute(row.ts,mode,steps[row.ts])
            }.distinctBy { it.ts }.sortedBy { it.ts }
    }

    fun ambulatory(minutes: List<Minute>): List<Long> =
        minutes.filter { it.mode in 1..2 && (it.steps ?: 0) > 0 }.map { it.ts }.distinct().sorted()

    fun walkingSpans(minutes: List<Minute>, minimumMinutes: Int): List<Span> {
        val result = ArrayList<Span>()
        val times = minutes.filter { it.mode == 1 && (it.steps ?: 0) > 0 }.map { it.ts }.distinct().sorted()
        var start: Long? = null
        var last: Long? = null
        fun finish() {
            val a = start ?: return
            val b = (last ?: return)+60L
            if (b-a >= maxOf(2,minimumMinutes)*60L) result += Span(a,b)
        }
        for (ts in times) {
            if (last == null || ts != last!!+60L) { finish(); start=ts }
            last=ts
        }
        finish()
        return result
    }
    fun walkingEvents(minutes: List<Minute>, minimumMinutes: Int): List<CloudActivityProtocol.Event> =
        walkingSpans(minutes,minimumMinutes).map { span ->
            val key = ORIGIN_PREFIX + CloudActivityProtocol.sha256("walking:${span.start}:${span.end}")
            CloudActivityProtocol.Event(key,"WALKING",span.start,span.end,false)
        }

    suspend fun coachSummary(repo: WhoopRepository, from: Long, to: Long): String? {
        if (to<=from || to-from>172800L) return null
        val id=HelioLab.ID
        suspend fun rows(kind:String, limit:Int=128)=repo.stepEvidenceEvents(id,kind,from,to-1L,limit)
        fun value(payload:String?,key:String): Double? = runCatching { JSONObject(payload).optDouble(key) }.getOrNull()?.takeIf { it.isFinite() }
        val lines=ArrayList<String>()
        val minutes=minutes(repo,from,to)
        if (minutes.isNotEmpty()) lines += "Helio: ${minutes.size} confirmed-wear minute records, ${ambulatory(minutes).size} recorded walking/running minutes with positive steps; not full-day coverage."
        val max=rows("helio_daily_max_exercise_hr").mapNotNull { value(it.payloadJSON,"value")?.takeIf { n -> n in 30.0..220.0 } }.maxOrNull()
        if(max!=null) lines += "Vendor observed daily exercise peak ${max.toInt()} bpm; not physiological maximum HR."
        val baseline=rows("helio_rhr_baseline_raw").lastOrNull()?.let { value(it.payloadJSON,"baseline")?.takeIf { n -> n in 30.0..120.0 } }
        if(baseline!=null) lines += "Vendor resting-HR baseline ${baseline.toInt()} bpm, comparison only; ALKE uses its own baseline."
        val pai=rows("helio_pai_vendor").lastOrNull()
        if(pai!=null) value(pai.payloadJSON,"dailyPai")?.takeIf { it>=0 }?.let { lines += "Vendor daily PAI $it; not ALKE Effort or HUNT activity index." }
        val workout=rows("helio_workout_summary_vendor").lastOrNull()
        if(workout!=null) {
            val load=value(workout.payloadJSON,"trainingLoad")
            val vo2=value(workout.payloadJSON,"vo2max")
            val ae=value(workout.payloadJSON,"aerobicTrainingEffect")
            val an=value(workout.payloadJSON,"anaerobicTrainingEffect")
            lines += "Most recent vendor workout estimates: load ${load ?: "unknown"}, VO2max ${vo2?.takeIf { it>0 } ?: "unknown"}, aerobic effect ${ae ?: "unknown"}, anaerobic effect ${an ?: "unknown"}; separate from ALKE scoring."
        }
        val effects=rows("helio_sport_effect_vendor").lastOrNull()
        if(effects!=null) value(effects.payloadJSON,"recoveryTimeMinutes")?.takeIf { it>=0 }?.let { lines += "Vendor workout recovery estimate $it minutes; not ALKE readiness or medical guidance." }
        val recovery=rows("helio_recovery_hr_raw")
        if(recovery.isNotEmpty()) lines += "Vendor recovery HR stream present for ${recovery.size} track IDs; sample timing unverified; do not infer HRR from raw stream."
        val ext=rows("helio_extended_activity_raw",3000)
        if(ext.isNotEmpty()) lines += "Extended activity present (${ext.size} records); duration/calorie semantics and coverage not verified; do not add to steps or calories."
        val quality=rows("helio_resp_quality_raw",3000)
        val oxygen=rows("helio_sleep_spo2_quality_raw",3000)
        if(quality.isNotEmpty()||oxygen.isNotEmpty()) lines += "Vendor quality metadata: ${quality.size} respiration and ${oxygen.size} oxygen records; quality thresholds unverified."
        val resp=rows("helio_respiratory_event_raw")
        val odi=rows("helio_odi_result")
        if(resp.isNotEmpty()||odi.isNotEmpty()) lines += "Raw respiratory-event/ODI records available; timing/units unverified; not apnea/hypopnea counts."
        val sleep=rows("helio_sleep_result_vendor").lastOrNull()
        if(sleep!=null) value(sleep.payloadJSON,"sleepScore")?.takeIf { it in 0.0..100.0 }?.let { lines += "Vendor sleep score $it, separate from ALKE Sleep Performance." }
        return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }
}

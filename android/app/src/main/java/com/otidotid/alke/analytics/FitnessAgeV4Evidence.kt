package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.SleepSession
import com.otidotid.alke.data.WorkoutRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/**
 * V4 evidence, not a validated clinical age estimator.
 * Sleep timing: PMID 37738616, 37131603; not a minute-by-minute SRI.
 * Fat-free mass: PMID 33437985 and GLIM consensus DOI 10.1002/jcsm.12383.
 * Activity: WHO 2020 DOI 10.1136/bjsports-2020-102955; intensity evidence
 * DOI 10.1038/s41467-025-63475-2. No claim that wearable zones equal VT1/LT1.
 * All numeric age conversion parameters are explicit ALKE product policy.
 */
internal object FitnessAgeV4Evidence {
    private const val MIN_TIMING_NIGHTS = 14
    private const val MIN_ADJACENT_PAIRS = 10
    private const val TIMING_SCALE_MINUTES = 180.0
    private const val MIN_ACTIVITY_DAYS = 7
    const val MAX_ACTIVITY_SESSIONS = 250
    const val MAX_HR_SAMPLES = 20000

    data class Timing(val nights: Int, val pairs: Int, val onsetShiftMinutes: Double,
                      val wakeShiftMinutes: Double, val consistency: Double)

    /** One longest non-sparse, non-nap session per wake date; true circular local-clock distance. */
    fun timing(rows: List<SleepSession>, anchor: LocalDate, zone: ZoneId): Timing? {
        val from = anchor.minusDays(89)
        val nights = rows.filter {
            val date = Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate()
            date in from..anchor && it.endTs - it.effectiveStartTs in 3L*3600..16L*3600 &&
                it.stagingSparse != true && it.cloudEpisodeType?.contains("nap", ignoreCase = true) != true
        }.groupBy { Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate() }
            .mapValues { (_, v) -> v.maxWithOrNull(compareBy<SleepSession> { it.userEdited }
                .thenBy { it.endTs-it.effectiveStartTs })!! }.toSortedMap()
        if (nights.size < MIN_TIMING_NIGHTS) return null
        fun shift(a: Long,b: Long): Double {
            val x = Instant.ofEpochSecond(a).atZone(zone).toLocalTime().toSecondOfDay()
            val y = Instant.ofEpochSecond(b).atZone(zone).toLocalTime().toSecondOfDay()
            val diff = abs(x-y)
            return minOf(diff,86400-diff)/60.0
        }
        val pairs = nights.entries.zipWithNext().filter { (a,b) -> a.key.plusDays(1)==b.key }
        if (pairs.size < MIN_ADJACENT_PAIRS) return null
        val onset = pairs.map { (a,b) -> shift(a.value.effectiveStartTs,b.value.effectiveStartTs) }.average()
        val wake = pairs.map { (a,b) -> shift(a.value.endTs,b.value.endTs) }.average()
        return Timing(nights.size,pairs.size,onset,wake,
            (1.0-(onset+wake)/2.0/TIMING_SCALE_MINUTES).coerceIn(0.0,1.0))
    }

    /** Fat-free mass includes water, bone and organs; not measured skeletal muscle.
     * Only matched, normalized, same-day lab values. No profile defaults. */
    data class Lean(val day: String,val fatFreeKg: Double,val ffmi: Double,val reference: Double)
    fun lean(weight: LabCalculationContract.Resolved?,height: LabCalculationContract.Resolved?,
             fat: LabCalculationContract.Resolved?,sex: String,anchor: LocalDate): Lean? {
        val w = weight ?: return null
        val h = height ?: return null
        val f = fat ?: return null
        if (w.sourceDay != h.sourceDay || w.sourceDay != f.sourceDay) return null
        val day = runCatching { LocalDate.parse(w.sourceDay) }.getOrNull() ?: return null
        if (day !in anchor.minusDays(89)..anchor) return null
        if (w.markerKey != "weight" || h.markerKey != "height" || f.markerKey != "body_fat") return null
        val c = FitnessAgeV2Evidence.composition(w.normalizedValue,h.normalizedValue,f.normalizedValue) ?: return null
        val ref = when(sex.trim().lowercase(Locale.ROOT)) { "male" -> 17.0; "female" -> 15.0; else -> return null }
        if (c.ffmi !in 8.0..40.0) return null
        return Lean(day.toString(),c.leanKg,c.ffmi,ref)
    }

    enum class Kind { RUN, WALK, CYCLE, SWIM, OTHER_AEROBIC, STRENGTH, HIIT, UNKNOWN }
    fun kind(sport: String): Kind {
        val s = com.otidotid.alke.ui.WorkoutEditing.displaySport(sport).trim().lowercase(Locale.ROOT)
            .replace('_',' ').replace('-',' ').replace(Regex("\\s+")," ")
        return when(s) {
            "run","running","outdoor running","indoor running","treadmill","treadmill run","treadmill running",
            "trail running","track running","jogging" -> Kind.RUN
            "walk","walking","outdoor walking","indoor walking","hiking","treadmill walking" -> Kind.WALK
            "cycling","biking","bike","stationary bike","indoor cycling","outdoor cycling","spinning" -> Kind.CYCLE
            "swim","swimming","pool swimming","open water swimming" -> Kind.SWIM
            "rowing","elliptical","cross trainer","stair climbing","stairs" -> Kind.OTHER_AEROBIC
            "strength","strength training","traditional strength training","functional strength training","weight training",
            "weightlifting","weight lifting","powerlifting","resistance training","bodyweight training","calisthenics" -> Kind.STRENGTH
            "hiit","high intensity interval training","interval training" -> Kind.HIIT
            else -> Kind.UNKNOWN
        }
    }
    fun isAerobic(k: Kind) = k in setOf(Kind.RUN,Kind.WALK,Kind.CYCLE,Kind.SWIM,Kind.OTHER_AEROBIC)

    data class Session(val kind: Kind,val day: LocalDate,val zones: List<Long>,
        val moderate: Long,val vigorous: Long,val elapsed: Long,val energyKcal: Double?,
        val distanceM: Double?)
    /** Actual adaptive-display zones plus separate 40/60% HRR intensity proxy.
     * Don't count strength/HIIT/unknown as aerobic from HR alone. Gap >10s never inferred.
     * 70% measured coverage is an engineering gate, not a clinical cutoff. */
    fun session(row: WorkoutRow,samples: List<HrSample>,model: AdaptivePhysiologicalHr.Model,zone: ZoneId): Session? {
        val elapsed = row.endTs-row.startTs
        if (elapsed !in 60L..8L*3600L || samples.size >= MAX_HR_SAMPLES) return null
        if (model.lower.size != 5 || model.lower.zipWithNext().any { (a,b)->a>=b }) return null
        val k = kind(row.sport)
        val bins = AdaptivePhysiologicalHr.measuredSeconds(samples,
            AdaptivePhysiologicalHr.Span(row.startTs,row.endTs),model)
        if (bins.sum() < elapsed*0.70 || bins.sum()>elapsed) return null
        val rest = model.restingHr?.takeIf { it in 25..120 && model.maxHr-it>=40 }
        val max = model.maxHr
        var moderate = 0L
        var vigorous = 0L
        if (rest != null && max in 100..230 && isAerobic(k)) {
            val sorted = samples.filter { it.ts>=row.startTs && it.ts<row.endTs }.distinctBy { it.ts }.sortedBy { it.ts }
            for ((a,b) in sorted.zipWithNext()) {
                val gap = b.ts-a.ts
                if (gap !in 1L..10L || a.bpm !in 25..250 || b.bpm !in 25..250) continue
                val hrr = (a.bpm-rest).toDouble()/(max-rest)
                if (hrr>=0.60) vigorous+=gap else if(hrr>=0.40) moderate+=gap
            }
        }
        return Session(k,Instant.ofEpochSecond(row.startTs).atZone(zone).toLocalDate(),bins,moderate,vigorous,
            elapsed,row.energyKcal?.takeIf { it.isFinite() && it>0.0 },row.distanceM?.takeIf { it.isFinite() && it>0.0 })
    }

    /** Only whole, disjoint sessions. Ambiguous cross-category overlap is excluded, not double-counted. */
    fun nonoverlapping(rows: List<WorkoutRow>): List<WorkoutRow> {
        val sorted = rows.filter { it.endTs>it.startTs }.sortedBy { it.startTs }
        return sorted.filterIndexed { i,r -> sorted.indices.none { j ->
            j!=i && r.startTs<sorted[j].endTs && sorted[j].startTs<r.endTs
        } }
    }

    data class Activity(val sessions: List<Session>,val days: Int,val equivalentMinutesPerWeekLowerBound: Double?,
                        val zoneModel: String? = null) {
        fun summary(): String = sessions.groupBy { it.kind }.entries.sortedBy { it.key.name }.joinToString(" | ") { (k,v) ->
            val z=(0..5).map { i -> v.sumOf { it.zones[i] }/60.0 }
            val kcals=v.mapNotNull { it.energyKcal }
            val distances=v.mapNotNull { it.distanceM }
            "${k.name}: sessions=${v.size}, duration min=${v.sumOf { it.elapsed }/60.0}, measured zone minutes Z0-Z5=${z.joinToString("/")}, " +
                "recorded kcal=${kcals.takeIf { it.isNotEmpty() }?.sum()}, kcal sessions=${kcals.size}, " +
                "recorded distance m=${distances.takeIf { it.isNotEmpty() }?.sum()}, distance sessions=${distances.size}"
        }
    }

    /** Positive observed lower bound, normalized over 89 complete days (not just logged days). */
    fun activity(sessions: List<Session>,anchor: LocalDate): Activity {
        val valid = sessions.filter { it.day in anchor.minusDays(89)..anchor.minusDays(1) }
        val aerobic = valid.filter { isAerobic(it.kind) && it.moderate+it.vigorous>0 }
        val days = aerobic.map { it.day }.distinct().size
        val equivalent = aerobic.sumOf { it.moderate+2*it.vigorous }/60.0*7.0/89.0
        return Activity(valid,days,equivalent.takeIf { days>=MIN_ACTIVITY_DAYS && it>0.0 })
    }
}

package com.otidotid.alke.analytics

import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.SleepSession
import com.otidotid.alke.data.WorkoutRow
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.PI

/**
 * Read-only evidence preparation for the V2 research candidate.
 * All timestamps are clipped to a calendar window; no future leakage.
 * Missing measurement is null, not a negative exposure.
 * No hazard coefficients or production headline are assigned here.
 */
internal object FitnessAgeV2Evidence {
    data class Daily(
        val observedDays: Int,
        val rhrDays: Int,
        val medianRhr: Double?,
        val sleepDays: Int,
        val meanSleepHours: Double?,
        val stepDays: Int,
        val meanSteps: Double?,
        val hrvDays: Int = 0,
        val medianHrv: Double? = null,
        val durationConsistency: Double? = null,
    )
    data class Span(val start: Long, val end: Long)
    data class ZoneExposure(
        val observedSeconds: Long,
        val lowToModerateSeconds: Long,
        val vigorousSeconds: Long,
        val moderateGuidelineSeconds: Long = 0,
        val vigorousGuidelineSeconds: Long = 0,
    )
    data class SleepTiming(
        val nights: Int,
        val onsetConcentration: Double,
        val wakeConcentration: Double,
    )
    data class Composition(val leanKg: Double, val fatKg: Double, val ffmi: Double, val fmi: Double)

    private fun median(xs: List<Double>): Double? {
        val s = xs.sorted()
        if (s.isEmpty()) return null
        return if (s.size % 2 == 1) s[s.size / 2]
        else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }

    fun daily(rows: List<DailyMetric>, anchor: LocalDate): Daily {
        val window = FitnessAgeV2Research.window(anchor)
        // Caller supplies merged day rows; duplicates must never increase coverage.
        val valid = rows.filter { row ->
            runCatching { LocalDate.parse(row.day) }.getOrNull()?.let(window::contains) == true
        }.associateBy { it.day }.values
        val rhr = valid.mapNotNull { it.restingHr?.toDouble()?.takeIf { v -> v in 30.0..120.0 } }
        val sleep = valid.mapNotNull { it.totalSleepMin?.takeIf { v -> v.isFinite() && v > 0 && v <= 1440 } }
        val steps = valid.mapNotNull { it.steps?.takeIf { v -> v >= 0 } }
        val hrv = valid.mapNotNull { it.avgHrv?.takeIf { v -> v.isFinite() && v in 1.0..300.0 } }
        return Daily(valid.size, rhr.size, median(rhr),
            sleep.size, sleep.takeIf { it.isNotEmpty() }?.average()?.div(60.0),
            steps.size, steps.takeIf { it.isNotEmpty() }?.average(),
            hrv.size, median(hrv), VitalityEngine.sleepConsistency(sleep.map { it / 60.0 }))
    }

    fun bounds(anchor: LocalDate, zone: ZoneId): Span {
        val window = FitnessAgeV2Research.window(anchor)
        return Span(window.from.atStartOfDay(zone).toEpochSecond(),
            anchor.plusDays(1).atStartOfDay(zone).toEpochSecond())
    }

    fun union(spans: List<Span>, bounds: Span): List<Span> {
        val sorted = spans.map { Span(maxOf(it.start, bounds.start), minOf(it.end, bounds.end)) }
            .filter { it.end > it.start }.sortedBy { it.start }
        val merged = ArrayList<Span>()
        for (s in sorted) {
            val last = merged.lastOrNull()
            if (last != null && s.start <= last.end)
                merged[merged.lastIndex] = Span(last.start, maxOf(last.end, s.end))
            else merged.add(s)
        }
        return merged
    }

    private val strengthNames = setOf("strength", "strength training", "weightlifting",
        "weight lifting", "weight training", "traditional strength training", "functional strength training", "powerlifting", "resistance training", "bodyweight training",
        "calisthenics")

    /**
     * Conservative lower bound of recorded strength days, not a count of
     * workouts. Overlapping sources and sessions on the same day count once.
     * Fully contained sessions only: never infer timing outside the window.
     */
    fun strengthDays(workouts: List<WorkoutRow>, anchor: LocalDate, zone: ZoneId): Int {
        val bounds = bounds(anchor, zone)
        val qualifying = workouts.filter {
            com.otidotid.alke.ui.WorkoutEditing.displaySport(it.sport).trim().lowercase(Locale.ROOT) in strengthNames &&
                it.startTs >= bounds.start && it.endTs <= bounds.end && it.endTs > it.startTs
        }
        return union(qualifying.map { Span(it.startTs, it.endTs) }, bounds)
            .map { Instant.ofEpochSecond(it.start).atZone(zone).toLocalDate() }
            .distinct().size
    }

    /** A positive lower bound may establish sufficient recorded frequency;
     *  missing or sparse logs never establish non-adherence. */
    fun strengthGuidelineEvidence(workouts: List<WorkoutRow>, anchor: LocalDate, zone: ZoneId): Boolean? =
        true.takeIf { strengthDays(workouts, anchor, zone) * 7L >= 2L * FitnessAgeV2Research.WINDOW_DAYS }

    /** Only explicit, verified labels; no assumption based on HR or generic HIIT. */
    fun strengthSeconds(workouts: List<WorkoutRow>, bounds: Span): Long? {
        val qualifying = workouts.filter { com.otidotid.alke.ui.WorkoutEditing.displaySport(it.sport).trim().lowercase(Locale.ROOT) in strengthNames }
        val spans = union(qualifying.map { Span(it.startTs, it.endTs) }, bounds)
        if (spans.isEmpty()) return null // no log is not proof of zero strength exercise
        return spans.sumOf { it.end - it.start }
    }

    /**
     * Measured HR reserve exposure within recorded workout windows.
     * Explicit 30-<70% and >=70% HRR bands are research definitions, not
     * the existing configurable UI zones or WHOOP's proprietary boundaries.
     * Gaps longer than five seconds are not inferred.
     */
    fun hrExposure(
        samples: List<HrSample>, workouts: List<WorkoutRow>, bounds: Span,
        rhr: Double, maxHr: Double,
    ): ZoneExposure? {
        if (!rhr.isFinite() || !maxHr.isFinite() || rhr !in 30.0..120.0 ||
            maxHr !in 100.0..230.0 || maxHr - rhr < 40) return null
        val windows = union(workouts.map { Span(it.startTs, it.endTs) }, bounds)
        if (windows.isEmpty()) return null
        val sorted = samples.filter { it.bpm in 30..230 && it.ts >= bounds.start && it.ts < bounds.end }
            .distinctBy { it.ts }.sortedBy { it.ts }
        var observed = 0L
        var low = 0L
        var vigorous = 0L
        var guidelineModerate = 0L
        var guidelineVigorous = 0L
        var windowIndex = 0
        for (i in 0 until sorted.lastIndex) {
            val s = sorted[i]
            val next = sorted[i + 1]
            val gap = next.ts - s.ts
            if (gap !in 1L..5L) continue
            while (windowIndex < windows.size && windows[windowIndex].end <= s.ts) windowIndex++
            var j = windowIndex
            while (j < windows.size && windows[j].start < next.ts) {
                val w = windows[j]
                val seconds = (minOf(next.ts, w.end) - maxOf(s.ts, w.start)).coerceAtLeast(0)
                val fraction = (s.bpm - rhr) / (maxHr - rhr)
                observed += seconds
                if (fraction >= 0.70) vigorous += seconds
                else if (fraction >= 0.30) low += seconds
                // ACSM relative intensity proxy, separate from the legacy research bands.
                if (fraction >= 0.60) guidelineVigorous += seconds
                else if (fraction >= 0.40) guidelineModerate += seconds
                j++
            }
        }
        return if (observed > 0) ZoneExposure(observed, low, vigorous,
            guidelineModerate, guidelineVigorous) else null
    }

    /**
     * Positive-only 90-day average of measured aerobic activity.
     * Caller MUST restrict the workout windows to independently verified aerobic
     * exercise, use canonical HR samples and validated HRR inputs. HR alone
     * cannot classify resistance exercise as aerobic. Missing coverage never
     * establishes non-adherence. This is a wearable proxy, not equivalence to
     * the self-reported exposure in the joint cohort.
     * ACSM/ESSA doi:10.1249/mss.0000000000003795; WHO 150 moderate or 75 vigorous min/week.
     */
    fun aerobicGuidelineEvidence(exposure: ZoneExposure?): Boolean? {
        if (exposure == null || exposure.observedSeconds <= 0 ||
            exposure.moderateGuidelineSeconds < 0 || exposure.vigorousGuidelineSeconds < 0 ||
            exposure.moderateGuidelineSeconds > exposure.observedSeconds ||
            exposure.vigorousGuidelineSeconds > exposure.observedSeconds - exposure.moderateGuidelineSeconds ||
            exposure.observedSeconds > FitnessAgeV2Research.WINDOW_DAYS * 25L * 3600L) return null
        val equivalentSeconds = exposure.moderateGuidelineSeconds + 2 * exposure.vigorousGuidelineSeconds
        return true.takeIf { equivalentSeconds * 7 >= 150L * 60 * FitnessAgeV2Research.WINDOW_DAYS }
    }

    /**
     * Circular timing concentration of the longest candidate per local wake date.
     * This is an onset/wake timing proxy, NOT Sleep Regularity Index.
     * Caller must supply reconciled main sleep sessions, not naps.
     */
    fun timing(mainSleep: List<SleepSession>, anchor: LocalDate, zone: ZoneId): SleepTiming? {
        val window = FitnessAgeV2Research.window(anchor)
        val nights = mainSleep.filter {
            val duration = it.endTs - it.effectiveStartTs
            duration in 3L * 3600..16L * 3600 &&
                window.contains(Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate())
        }.groupBy { Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate() }
            .values.map { blocks -> blocks.maxByOrNull { it.endTs - it.effectiveStartTs }!! }
        if (nights.size < 3) return null
        fun concentration(times: List<Long>): Double {
            val angles = times.map { Instant.ofEpochSecond(it).atZone(zone).toLocalTime().toSecondOfDay() * 2 * PI / 86400 }
            val x = angles.map { cos(it) }.average()
            val y = angles.map { sin(it) }.average()
            return sqrt(x * x + y * y).coerceIn(0.0, 1.0)
        }
        return SleepTiming(nights.size, concentration(nights.map { it.effectiveStartTs }),
            concentration(nights.map { it.endTs }))
    }

    /** Same-date validated input only. Do not mix unrelated body measurements. */
    fun composition(weightKg: Double, heightCm: Double, bodyFatPct: Double): Composition? {
        if (weightKg !in 20.0..350.0 || heightCm !in 100.0..250.0 || bodyFatPct !in 3.0..65.0)
            return null
        val fat = weightKg * bodyFatPct / 100.0
        val lean = weightKg - fat
        val height = heightCm / 100.0
        return Composition(lean, fat, lean / (height * height), fat / (height * height))
    }
}

package com.otidotid.alke.analytics

import com.otidotid.alke.data.WorkoutRow
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import java.util.Locale

/**
 * V3 evidence layer, not a validated combined age model.
 * Recorded duration is not measured intensity. Missing sessions are unknown.
 * WHO 2020: 150–300 moderate or 75–150 vigorous min/week, strength >=2 days.
 * BJSM 2022 (doi:10.1136/bjsports-2021-105061 and
 * doi:10.1136/bjsports-2022-105519): nonlinear training associations.
 * Saturation below is a guidance policy, not a mortality or age coefficient.
 */
internal object FitnessAgeV3Evidence {
    private val strengthNames = setOf("strength", "strength training", "weightlifting",
        "weight lifting", "weight training", "traditional strength training", "functional strength training", "powerlifting", "resistance training", "bodyweight training", "calisthenics")
    private val runningNames = setOf("run", "running", "outdoor running", "indoor running",
        "treadmill", "treadmill run", "treadmill running", "trail running", "track running", "jogging")
    private val aerobicNames = runningNames + setOf("cycling", "biking", "bike", "swimming",
        "rowing", "elliptical", "walking", "hiking", "stationary bike")
    private fun label(row: WorkoutRow) = com.otidotid.alke.ui.WorkoutEditing.displaySport(row.sport).trim().lowercase(Locale.ROOT)

    data class Dose(
        val aerobicMinutesPerWeek: Double?,
        val runningMinutesPerWeek: Double?,
        val strengthMinutesPerWeek: Double?,
        val strengthDaysPerWeek: Double?,
    ) {
        // Conservative duration-only guard. Not proof of moderate/vigorous HR-zone exposure.
        val highRecordedAerobic: Boolean get() = (runningMinutesPerWeek ?: 0.0) >= 150.0 ||
            (aerobicMinutesPerWeek ?: 0.0) >= 300.0
        val highRecordedStrength: Boolean get() = (strengthMinutesPerWeek ?: 0.0) >= 120.0
        val prioritizeRecovery: Boolean get() = highRecordedAerobic && highRecordedStrength
    }

    fun dose(workouts: List<WorkoutRow>, from: LocalDate, through: LocalDate, zone: ZoneId): Dose {
        val days = java.time.temporal.ChronoUnit.DAYS.between(from, through) + 1
        require(days in 1L..90L)
        val bounds = FitnessAgeV2Evidence.Span(from.atStartOfDay(zone).toEpochSecond(),
            through.plusDays(1).atStartOfDay(zone).toEpochSecond())
        val rows = workouts.filter { it.startTs >= bounds.start && it.endTs <= bounds.end &&
            it.endTs > it.startTs }
        fun minutes(labels: Set<String>): Double? {
            val spans = FitnessAgeV2Evidence.union(rows.filter { label(it) in labels }
                .map { FitnessAgeV2Evidence.Span(it.startTs, it.endTs) }, bounds)
            return spans.takeIf { it.isNotEmpty() }?.sumOf { it.end - it.start }
                ?.let { it / 60.0 * 7.0 / days }
        }
        val strengthDays = rows.filter { label(it) in strengthNames }
            .map { Instant.ofEpochSecond(it.startTs).atZone(zone).toLocalDate() }.distinct().size
        return Dose(minutes(aerobicNames), minutes(runningNames), minutes(strengthNames),
            strengthDays.takeIf { it > 0 }?.let { it * 7.0 / days })
    }

    /** A bounded, descriptive comparison to FRIEND median VO2 reference.
     * No extrapolation outside the measured age range, no mortality-to-age conversion.
     * The endpoint is a bound, not an exact physiological age.
     */
    data class CardioComparison(val ageMidpoint: Double, val atReferenceBoundary: Boolean)
    fun cardioReference(vo2: Double, sex: String): CardioComparison? {
        if (!vo2.isFinite() || vo2 !in 15.0..85.0) return null
        val anchors = (0..6).map { 24.5 + 10 * it }
        val refs = anchors.map { FitnessAgeV2Candidate.referenceVo2(it, sex) ?: return null }
        if (vo2 >= refs.first()) return CardioComparison(anchors.first(), true)
        if (vo2 <= refs.last()) return CardioComparison(anchors.last(), true)
        for (i in 0 until refs.lastIndex) {
            if (vo2 in refs[i+1]..refs[i]) {
                val fraction = (refs[i] - vo2) / (refs[i] - refs[i+1])
                return CardioComparison(anchors[i] + 10 * fraction, false)
            }
        }
        return null
    }

    /** Existing V2 secondary wellness policy is retained for the development
     * sensitivity comparison only. No extrapolated combined age is published.
     * These factors are not fitted to each other; do not add their marginal risks.
     */
    data class Assessment(val cardio: CardioComparison?, val dose: Dose,
        val sleepHours: Double?, val rhr: Double?, val hrv: Double?, val steps: Double?)
    fun assess(daily: FitnessAgeV2Evidence.Daily, vo2: Double?, sex: String,
        dose: Dose): Assessment = Assessment(vo2?.let { cardioReference(it, sex) }, dose,
        daily.meanSleepHours?.takeIf { daily.sleepDays >= 28 },
        daily.medianRhr?.takeIf { daily.rhrDays >= 28 },
        daily.medianHrv?.takeIf { daily.hrvDays >= 28 },
        daily.meanSteps?.takeIf { daily.stepDays >= 28 })
}

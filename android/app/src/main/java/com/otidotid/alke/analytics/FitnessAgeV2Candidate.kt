package com.otidotid.alke.analytics

import java.time.LocalDate
import kotlin.math.ln

/**
 * Evidence-linked provisional model, not a clinically calibrated joint risk model.
 * FRIEND 2022 Table 3 (treadmill, RER >= 1.0) supplies the reference medians.
 * CRF effect: BJSM 2024 umbrella review, doi:10.1136/bjsports-2023-107849.
 * Physical activity: doi:10.1016/j.jshs.2022.07.003, Table 2, recommended
 * sleep stratum. It jointly evaluates aerobic and muscle-strengthening
 * activity rather than multiplying two marginal risk ratios.
 *
 * All individual contrasts are displayed as sensitivity estimates. The
 * midpoint of the range of overlapping contrasts is an explicit research
 * heuristic, NOT a fitted combination or an individual mortality prediction.
 * No production score is published by this object.
 */
internal object FitnessAgeV2Candidate {
    const val VERSION = "fitness-age-v2-90d-provisional-1"
    private val maleMedians = doubleArrayOf(46.5, 39.7, 35.3, 29.2, 24.6, 20.6, 17.6)
    private val femaleMedians = doubleArrayOf(36.6, 28.3, 25.7, 22.9, 19.6, 17.2, 15.4)
    private const val MIN_VO2_POINTS = 3
    private const val MIN_SLEEP_DAYS = 28

    data class Vo2(val day: LocalDate, val estimated: Double)
    data class Contrast(val key: String, val years: Double)
    data class Result(
        val estimatedAge: Double,
        val sensitivityLow: Double,
        val sensitivityHigh: Double,
        val contrasts: List<Contrast>,
        val vo2Median: Double,
        val referenceVo2: Double,
        val vo2Weeks: Int,
        val observedDays: Int,
    )

    /** Linear interpolation across decade midpoints is an ALKE policy, not a FRIEND formula. */
    fun referenceVo2(age: Double, sex: String): Double? {
        if (!age.isFinite() || age < 20.0 || age >= 90.0) return null
        val values = when (sex.trim().lowercase(java.util.Locale.ROOT)) {
            "male" -> maleMedians
            "female" -> femaleMedians
            else -> return null
        }
        val index = ((age - 24.5) / 10.0).coerceIn(0.0, values.lastIndex.toDouble())
        val left = index.toInt()
        val right = (left + 1).coerceAtMost(values.lastIndex)
        return values[left] + (values[right] - values[left]) * (index - left)
    }

    fun validVo2(points: List<Vo2>, anchor: LocalDate): List<Vo2> {
        val w = FitnessAgeV2Research.window(anchor)
        return points.filter { w.contains(it.day) && it.estimated in 15.0..85.0 }
            .groupBy { it.day.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.SATURDAY)) }
            .values.map { group -> group.maxByOrNull { it.day }!! }
            .sortedBy { it.day }
    }

    private fun median(xs: List<Double>): Double {
        val sorted = xs.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** Only classify when logging coverage can actually establish the exposure. */
    fun behaviorLogHazard(
        aerobicGuidelineMet: Boolean?,
        strengthGuidelineMet: Boolean?,
        sleepHours: Double?,
        sleepDays: Int,
    ): Double? {
        if (aerobicGuidelineMet == null || strengthGuidelineMet == null ||
            sleepHours == null || !sleepHours.isFinite() ||
            sleepDays < MIN_SLEEP_DAYS || sleepHours !in 7.0..9.0) return null
        // Exact adjusted estimates from the recommended-duration reference stratum.
        // Other sleep strata are NOT interpolated or treated as a causal penalty.
        val hazard = when {
            aerobicGuidelineMet && strengthGuidelineMet -> 1.0
            aerobicGuidelineMet -> 1.21
            strengthGuidelineMet -> 1.56
            else -> 1.68
        }
        return ln(hazard)
    }

    /**
     * Existing estimated VO2 only: RHR and strain are upstream of Nes/Uth
     * and must NOT be added again. Steps, sleep regularity, composition and
     * labs remain evidence until their incremental effects are established.
     * Unknown activity classification never becomes sedentary.
     */
    fun calculate(
        age: Double, sex: String, anchor: LocalDate, vo2: List<Vo2>,
        daily: FitnessAgeV2Evidence.Daily,
        aerobicGuidelineMet: Boolean? = null,
        strengthGuidelineMet: Boolean? = null,
    ): Result? {
        val reference = referenceVo2(age, sex) ?: return null
        val points = validVo2(vo2, anchor)
        if (points.size < MIN_VO2_POINTS) return null
        val observed = median(points.map { it.estimated })
        val primary = FitnessAgeV2Research.ageDelta(
            FitnessAgeV2Research.cardioLogHazard(observed, reference),
            FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR) ?: return null
        val alternate = FitnessAgeV2Research.ageDelta(
            FitnessAgeV2Research.cardioLogHazard(observed, reference,
                FitnessAgeV2Research.ALTERNATE_CRF_HR_PER_MET),
            FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR) ?: return null
        val contrasts = mutableListOf(Contrast("crf", primary))
        val behavior = FitnessAgeV2Research.ageDelta(
            behaviorLogHazard(aerobicGuidelineMet, strengthGuidelineMet,
                daily.meanSleepHours, daily.sleepDays),
            FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR)
        if (behavior != null) contrasts.add(Contrast("joint_activity_sleep", behavior))
        // These studies do not mutually adjust for every variable. Do NOT
        // multiply their risk ratios or count sleep/strength as extra terms.
        val scenarios = contrasts.map { it.years } + alternate
        val center = if (behavior == null) primary else (primary + behavior) / 2.0
        return Result((age + center).coerceIn(20.0, 80.0),
            (age + scenarios.minOrNull()!!).coerceIn(20.0, 80.0),
            (age + scenarios.maxOrNull()!!).coerceIn(20.0, 80.0),
            contrasts, observed, reference, points.size, daily.observedDays)
    }
}

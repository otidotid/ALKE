package com.otidotid.alke.analytics

import java.time.LocalDate
import kotlin.math.ln

/**
 * Evidence-linked provisional model, not a clinically calibrated joint risk model.
 * FRIEND 2022 Table 3 (treadmill, RER >= 1.0) supplies the reference medians.
 * CRF effect: BJSM 2024 umbrella review, doi:10.1136/bjsports-2023-107849.
 * Physical activity: doi:10.1016/j.jshs.2022.07.003, Table 2, age-specific
 * sleep strata. It jointly evaluates aerobic and muscle-strengthening
 * activity rather than multiplying two marginal risk ratios.
 *
 * All individual contrasts are displayed as sensitivity estimates. The
 * primary CRF contrast anchors a bounded product wellness policy; the joint behavior contrast is
 * a separate sensitivity scenario, NOT a fitted combined model or prediction.
 * No production score is published by this object.
 */
internal object FitnessAgeV2Candidate {
    const val VERSION = "fitness-age-v2-90d-product-policy-1"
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
        val adjustments: List<Contrast> = emptyList(),
        val adjustmentTotal: Double = 0.0,
        val algorithmVersion: String = VERSION,
        val strengthMinutes: Double? = null,
        val cardioReferenceAge: Double? = null,
        val cardioBoundary: Boolean = false,
        val metabolicAi: Boolean = false,
        val v4Evidence: String? = null,
        val v4Scored: Set<String> = emptySet(),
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
        age: Double = 40.0,
    ): Double? {
        if (aerobicGuidelineMet == null || strengthGuidelineMet == null ||
            sleepHours == null || !sleepHours.isFinite() || sleepHours !in 0.1..24.0 ||
            sleepDays < MIN_SLEEP_DAYS || !age.isFinite() || age !in 18.0..84.0) return null
        // Table 2 of the joint cohort. The NHIS categories were reported in
        // integer hours; leave fractional gaps unclassified instead of inventing
        // an interpolation. The older group has a different reference duration.
        val upper = if (age > 64.0) 8.0 else 9.0
        val stratum = when {
            sleepHours <= 6.0 -> 1
            sleepHours in 7.0..upper -> 0
            sleepHours >= upper + 1.0 -> 2
            else -> return null
        }
        val hazard = when {
            aerobicGuidelineMet && strengthGuidelineMet -> doubleArrayOf(1.00, 1.08, 1.40)
            aerobicGuidelineMet -> doubleArrayOf(1.21, 1.28, 1.54)
            strengthGuidelineMet -> doubleArrayOf(1.56, 1.43, 2.32)
            else -> doubleArrayOf(1.68, 1.59, 2.20)
        }[stratum]
        return ln(hazard)
    }

    data class MetabolicEvidence(val bodyFatPct: Double? = null, val glucoseDelta: Double? = null)

    /** Owner-authorized wellness policy. Existing Vitality factor shapes,
     * excluding RHR and VO2, are shrunk by 50%; group and total caps limit
     * overlap. Neutral or missing factors do not average toward chrono age.
     * These are product adjustments, not fitted clinical coefficients.
     */
    internal fun policyAdjustments(age: Double, sex: String, daily: FitnessAgeV2Evidence.Daily,
                                   strength: Boolean?, metabolic: MetabolicEvidence): List<Contrast> {
        val sleep = daily.meanSleepHours?.takeIf { daily.sleepDays >= 28 && it in 1.0..16.0 }
        val consistency = daily.durationConsistency?.takeIf { sleep != null && it in 0.0..1.0 }
        val hrv = daily.medianHrv?.takeIf { daily.hrvDays >= 28 && it in 1.0..300.0 }
        val steps = daily.meanSteps?.takeIf { daily.stepDays >= 28 && it in 0.0..100000.0 }
        val parts = VitalityEngine.contributions(VitalityEngine.Inputs(
            chronoAge = age, sleepHours = sleep, sleepConsistency = consistency,
            rmssd = hrv, rmssdNorm = VitalityEngine.rmssdNorm(age), steps = steps,
        )).associateBy { it.key }
        fun group(vararg keys: String): Double? {
            val measured = keys.mapNotNull { parts[it]?.lnHazard }
            return measured.takeIf { it.isNotEmpty() }?.sum()
                ?.let { (0.5 * it / FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR).coerceIn(-1.5, 1.5) }
        }
        return buildList {
            group("sleep", "consistency")?.let { add(Contrast("sleep_policy", it)) }
            group("hrv")?.let { add(Contrast("hrv_policy", it)) }
            group("steps")?.let { add(Contrast("steps_policy", it)) }
            strength?.let { add(Contrast("strength_policy", if (it) -0.5 else 0.5)) }
            val fat = metabolic.bodyFatPct?.takeIf { it in 3.0..65.0 }
            val glucose = metabolic.glucoseDelta?.takeIf { it.isFinite() && it >= 0.0 }
            val upper = if (sex.equals("male", ignoreCase = true)) 25.0 else 32.0
            val fatDelta = fat?.let { ((it - upper).coerceAtLeast(0.0) * 0.15).coerceAtMost(4.0) }
            if (fatDelta != null || glucose != null)
                add(Contrast("metabolic_policy", (0.5 * ((fatDelta ?: 0.0) + (glucose ?: 0.0))).coerceIn(0.0, 2.0)))
        }
    }

    /**
     * Existing estimated VO2 only: RHR and strain are upstream of Nes/Uth
     * and must NOT be added again. Secondary factors use explicitly bounded product-policy adjustments.
     * Unknown activity classification never becomes sedentary.
     */
    fun calculate(
        age: Double, sex: String, anchor: LocalDate, vo2: List<Vo2>,
        daily: FitnessAgeV2Evidence.Daily,
        aerobicGuidelineMet: Boolean? = null,
        strengthGuidelineMet: Boolean? = null,
        metabolic: MetabolicEvidence = MetabolicEvidence(),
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
                daily.meanSleepHours, daily.sleepDays, age),
            FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR)
        if (behavior != null) contrasts.add(Contrast("joint_activity_sleep", behavior))
        // These studies do not mutually adjust for every variable. Do NOT
        // multiply their risk ratios or count sleep/strength as extra terms.
        // A zero behavior contrast must not move a healthy CRF estimate back
        // toward chronological age. The studies have different reference groups;
        // averaging the estimates would imply a joint model we do not have.
        val adjustments = policyAdjustments(age, sex, daily, strengthGuidelineMet, metabolic)
        val adjustment = adjustments.sumOf { it.years }.coerceIn(-4.0, 4.0)
        val center = primary + adjustment
        return Result((age + center).coerceIn(20.0, 80.0),
            (age + minOf(primary, alternate) + adjustment).coerceIn(20.0, 80.0),
            (age + maxOf(primary, alternate) + adjustment).coerceIn(20.0, 80.0),
            contrasts, observed, reference, points.size, daily.observedDays, adjustments, adjustment)
    }
}

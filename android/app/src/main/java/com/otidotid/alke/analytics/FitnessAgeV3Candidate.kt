package com.otidotid.alke.analytics

/**
 * Explicit ALKE wellness policy, NOT clinically calibrated biological age.
 * FRIEND median-equivalent cardio reference is bounded to observed age groups,
 * not extrapolated and not a mortality-to-age conversion. Retain the historical
 * 60% core weight (anchored to chronological age), existing secondary V2 policy
 * and its 4-year bound. Preserve the former half-year strength credit at 120
 * min/week, now as a continuous curve rather than a threshold. No coefficient
 * is fit to a particular user's score. Aerobic volume/RHR are contextual: they
 * already influence the estimated VO2 engine. No duplicate age credit.
 */
internal object FitnessAgeV3Candidate {
    const val VERSION = "fitness-age-v3-reference-dose-policy-1"
    const val AI_VERSION = "fitness-age-v3-reference-dose-ai-metabolic-1"
    const val STRENGTH_BUDGET_YEARS = 1.0

    fun calculate(age: Double, sex: String, base: FitnessAgeV2Candidate.Result,
        dose: FitnessAgeV3Evidence.Dose, metabolicAiDelta: Double? = null): FitnessAgeV2Candidate.Result? {
        val cardio = FitnessAgeV3Evidence.cardioReference(base.vo2Median, sex) ?: return null
        if (!age.isFinite() || age < 20.0 || age >= 90.0) return null
        val core = AlkeWeightedFitnessAge.CORE_WEIGHT * (cardio.ageMidpoint - age)
        val strength = FitnessAgeV3DoseResponse.strengthCredit(dose.strengthMinutesPerWeek)
            ?.let { -STRENGTH_BUDGET_YEARS * it }
        val ai = metabolicAiDelta?.takeIf { it.isFinite() &&
            it in MetabolicFitnessAge.MIN_DELTA_YEARS..MetabolicFitnessAge.MAX_DELTA_YEARS }
        val other = base.adjustments.filterNot {
            it.key == "strength_policy" || (ai != null && it.key == "metabolic_policy")
        }.toMutableList()
        if (ai != null) other.add(FitnessAgeV2Candidate.Contrast("metabolic_policy",
            AlkeWeightedFitnessAge.METABOLIC_WEIGHT * ai))
        val boundedOther = other.sumOf { it.years }.coerceIn(-4.0, 4.0)
        if (strength != null) other.add(FitnessAgeV2Candidate.Contrast("strength_policy", strength))
        val adjustment = boundedOther + (strength ?: 0.0)
        val result = (age + core + adjustment).coerceIn(20.0, 80.0)
        return base.copy(estimatedAge = result, sensitivityLow = result, sensitivityHigh = result,
            contrasts = listOf(FitnessAgeV2Candidate.Contrast("crf", core)),
            adjustments = other, adjustmentTotal = adjustment,
            algorithmVersion = if (ai != null) AI_VERSION else VERSION,
            strengthMinutes = dose.strengthMinutesPerWeek,
            cardioReferenceAge = cardio.ageMidpoint, cardioBoundary = cardio.atReferenceBoundary,
            metabolicAi = ai != null)
    }

    fun isV3(version: String?): Boolean = version == VERSION || version == AI_VERSION
    fun longitudinal(version: String?): Boolean = isV3(version) || FitnessAgeV4Candidate.isV4(version) ||
        version?.startsWith("fitness-age-v2-") == true
}

package com.otidotid.alke.analytics

import com.otidotid.alke.data.ScoreInputProvenanceRow

/**
 * Read-only counterfactual for the actual published V2 policy. Never predicts
 * how a training change will affect VO2, HRV, strength or recovery. No score writes.
 * A reduced-volume scenario preserves the measured strength-frequency category
 * and all upstream physiology by assumption; recompute using the same capped sum.
 * Refuse unrecognized or inconsistent provenance rather than fabricate precision.
 */
internal object FitnessAgeWhatIf {
    data class Scenario(
        val baselineAge: Double,
        val projectedAge: Double,
        val runningMinutesBefore: Double,
        val runningMinutesAfter: Double,
        val strengthMinutesBefore: Double,
        val strengthMinutesAfter: Double,
        val releasedMinutesPerWeek: Double,
    )

    fun reducedVolume(
        chronologicalAge: Double,
        publishedAge: Double,
        trace: ScoreInputProvenanceRow?,
        dose: FitnessAgeV3Evidence.Dose,
        reduction: Double = 0.15,
    ): Scenario? {
        if (!chronologicalAge.isFinite() || chronologicalAge <= 0 ||
            !publishedAge.isFinite() || trace == null ||
            (trace.algorithmVersion != FitnessAgeV2Candidate.VERSION && !FitnessAgeV3Candidate.isV3(trace.algorithmVersion) && !FitnessAgeV4Candidate.isV4(trace.algorithmVersion)) ||
            trace.key != "fitness_age" || !dose.prioritizeRecovery ||
            !reduction.isFinite() || reduction !in 0.05..0.25) return null
        val run = dose.runningMinutesPerWeek ?: return null
        val strength = dose.strengthMinutesPerWeek ?: return null
        val days = dose.strengthDaysPerWeek ?: return null
        if (!run.isFinite() || !strength.isFinite() || !days.isFinite() ||
            days < 2 || run <= 0 || strength <= 0) return null
        val evidence = trace.observedInputs.orEmpty()
        fun numeric(name: String): Double? = evidence.substringAfter(name, "")
            .substringBefore(";").substringBefore(",").trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() }
        val primary = numeric("contrasts (not additive)=crf=") ?: return null
        val bounded = numeric("bounded adjustment=") ?: return null
        val v4 = FitnessAgeV4Candidate.isV4(trace.algorithmVersion)
        // Reducing run time can alter the measured movement substitution; do not claim
        // a precise scenario unless that input is fixed by the recorded method.
        if (v4 && evidence.substringAfter("v4 scored=", "").substringBefore(";").split(",").contains("activity")) return null
        val v3 = FitnessAgeV3Candidate.isV3(trace.algorithmVersion) || v4
        val minAdjustment = if (v3) -5.0 else -4.0
        if (bounded !in minAdjustment..4.0) return null
        // Require the strength category to actually have been scored. If logs
        // are incomplete, a held score or an unknown strength input cannot be
        // presented as a no-sacrifice simulation.
        val offsets = evidence.substringAfter("product adjustments=", "").substringBefore(";")
        val scoredStrength = if (v3) {
            val minutes = numeric("strength minutes/week=") ?: return null
            val expected = FitnessAgeV3DoseResponse.strengthCredit(minutes)
                ?.let { -it * FitnessAgeV3Candidate.STRENGTH_BUDGET_YEARS } ?: return null
            val recorded = offsets.split(",").map { it.trim() }
                .firstOrNull { it.startsWith("strength_policy=") }
                ?.substringAfter("=")?.toDoubleOrNull() ?: return null
            if (kotlin.math.abs(recorded - expected) > 1e-9) return null
            minutes
        } else {
            if (!Regex("(?:^|,\\s*)strength_policy=-0\\.5(?:,|$)").containsMatchIn(offsets)) return null
            null
        }
        val replay = (chronologicalAge + primary + bounded).coerceIn(20.0, 80.0)
        if (kotlin.math.abs(replay - publishedAge) > 0.01) return null
        val afterRun = run * (1.0 - reduction)
        val afterStrength = strength * (1.0 - reduction)
        if (afterRun < 150.0 || afterStrength < 120.0) return null
        // V3: a sustained proportional reduction over the full score window
        // reduces strength credit; all other physiology/score inputs are fixed.
        val delta = scoredStrength?.let {
            val comparison = FitnessAgeV3DoseResponse.compareStrength(it, it * (1.0 - reduction))
                ?: return null
            FitnessAgeV3DoseResponse.candidateYearDelta(comparison,
                FitnessAgeV3Candidate.STRENGTH_BUDGET_YEARS) ?: return null
        } ?: 0.0
        val projected = (chronologicalAge + primary + bounded + delta).coerceIn(20.0, 80.0)
        return Scenario(replay, projected, run, afterRun, strength, afterStrength,
            run + strength - afterRun - afterStrength)
    }
}

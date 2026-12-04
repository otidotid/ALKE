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
            !publishedAge.isFinite() || trace?.algorithmVersion != FitnessAgeV2Candidate.VERSION ||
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
        if (bounded !in -4.0..4.0) return null
        // Require the strength category to actually have been scored. If logs
        // are incomplete, a held score or an unknown strength input cannot be
        // presented as a no-sacrifice simulation.
        val offsets = evidence.substringAfter("product adjustments=", "").substringBefore(";")
        if (!Regex("(?:^|,\\s*)strength_policy=-0\\.5(?:,|$)").containsMatchIn(offsets)) return null
        val replay = (chronologicalAge + primary + bounded).coerceIn(20.0, 80.0)
        if (kotlin.math.abs(replay - publishedAge) > 0.01) return null
        val afterRun = run * (1.0 - reduction)
        val afterStrength = strength * (1.0 - reduction)
        if (afterRun < 150.0 || afterStrength < 120.0) return null
        // V2 does not score minutes directly; unchanged frequency and all
        // measured inputs => same result. This is an algebraic scenario only.
        return Scenario(replay, replay, run, afterRun, strength, afterStrength,
            run + strength - afterRun - afterStrength)
    }
}

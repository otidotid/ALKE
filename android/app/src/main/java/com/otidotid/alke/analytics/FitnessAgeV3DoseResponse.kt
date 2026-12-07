package com.otidotid.alke.analytics

/**
 * Experimental strength-duration credit, not a mortality or biological-age model.
 * PMID 41343037 supports diminishing returns for strength outcomes (weekly sets,
 * not minutes); PMID 35228201 and 42230125 show uncertain high-dose mortality
 * associations. They do not calibrate a minute-to-age conversion.
 *
 * The half-saturation of 120 recorded minutes/week is an explicit ALKE design
 * parameter for testing, not a clinical optimum or a hard cap. The curve is
 * strictly increasing and concave; recovery and actual fitness are separate.
 * Missing recordings remain unknown. Do not count aerobic duration again on top
 * of VO2 inferred from activity until overlap has been independently calibrated.
 */
internal object FitnessAgeV3DoseResponse {
    const val VERSION = "fitness-age-v3-strength-dose-shadow-1"
    const val STRENGTH_HALF_SATURATION_MINUTES = 120.0

    /** Normalized credit in [0,1); no unit of age, no hard threshold. */
    fun credit(minutesPerWeek: Double?, halfSaturationMinutes: Double): Double? {
        val m = minutesPerWeek ?: return null
        if (!m.isFinite() || m < 0.0 || !halfSaturationMinutes.isFinite() ||
            halfSaturationMinutes <= 0.0) return null
        // Realistic recorded duration is bounded by the number of minutes in a week.
        if (m > 7.0 * 24.0 * 60.0) return null
        return m / (m + halfSaturationMinutes)
    }

    fun strengthCredit(minutesPerWeek: Double?): Double? =
        credit(minutesPerWeek, STRENGTH_HALF_SATURATION_MINUTES)

    data class Comparison(
        val beforeMinutes: Double,
        val afterMinutes: Double,
        val beforeCredit: Double,
        val afterCredit: Double,
        val freedMinutes: Double,
    ) {
        val creditDelta: Double get() = afterCredit - beforeCredit
    }

    /** Hold other inputs fixed; this is a mathematical comparison, not a
     * prediction that reducing training will maintain strength or health. */
    fun compareStrength(before: Double?, after: Double?): Comparison? {
        val initial = before ?: return null
        val alternative = after ?: return null
        val a = strengthCredit(initial) ?: return null
        val b = strengthCredit(alternative) ?: return null
        return Comparison(initial, alternative, a, b, initial - alternative)
    }

    /** A future calibrated year budget may be applied without changing the
     * response curve. No default coefficient: do not publish as age until
     * the independent model calibration and correlation checks pass. */
    fun candidateYearDelta(comparison: Comparison, calibratedYears: Double?): Double? {
        val years = calibratedYears ?: return null
        if (!years.isFinite() || years < 0.0) return null
        return -comparison.creditDelta * years
    }
}

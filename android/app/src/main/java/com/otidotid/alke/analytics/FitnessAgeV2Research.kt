package com.otidotid.alke.analytics

import java.time.LocalDate
import kotlin.math.ln

/**
 * Research foundation for Fitness Age V2. Not a production score and not a
 * validated individual mortality model. Do not wire into the headline until
 * the referent population, coverage, correlated exposures and provenance pass
 * the integration contract.
 *
 * CRF: 2024 BJSM umbrella review, doi:10.1136/bjsports-2023-107849,
 * reports HR 0.89 and 0.83 per 1 MET higher CRF across meta-analyses.
 * The conservative 0.89 sensitivity scenario is explicitly selectable;
 * neither coefficient is a combined risk model.
 */
internal object FitnessAgeV2Research {
    const val WINDOW_DAYS = 180L
    const val MET_VO2 = 3.5
    const val CONSERVATIVE_CRF_HR_PER_MET = 0.89
    const val ALTERNATE_CRF_HR_PER_MET = 0.83
    // Illustrative log-linear age slope, not a fitted ALKE population parameter.
    const val EXAMPLE_LOG_HAZARD_PER_YEAR = 0.1

    data class Window(val from: LocalDate, val through: LocalDate) {
        fun contains(day: LocalDate): Boolean = day >= from && day <= through
    }

    fun window(through: LocalDate): Window =
        Window(through.minusDays(WINDOW_DAYS - 1), through)

    /** Calendar days, not the last 180 rows. Missing days are not zeros. */
    fun observedDays(days: Iterable<LocalDate>, through: LocalDate): Int {
        val w = window(through)
        return days.filter(w::contains).distinct().size
    }

    /** Conditional CRF log-hazard contrast, NOT a measured individual risk. */
    fun cardioLogHazard(
        vo2: Double?,
        referentVo2: Double?,
        hazardPerMet: Double = CONSERVATIVE_CRF_HR_PER_MET,
    ): Double? {
        if (vo2 == null || referentVo2 == null) return null
        if (!vo2.isFinite() || !referentVo2.isFinite() ||
            vo2 <= 0 || referentVo2 <= 0 ||
            !hazardPerMet.isFinite() || hazardPerMet <= 0 || hazardPerMet >= 1) return null
        return ((vo2 - referentVo2) / MET_VO2 * ln(hazardPerMet))
            .takeIf { it.isFinite() }
    }

    /** Translate one calibrated log-hazard contrast; never sum unadjusted factors here. */
    fun ageDelta(logHazard: Double?, ageSlope: Double): Double? {
        if (logHazard == null || !logHazard.isFinite() ||
            !ageSlope.isFinite() || ageSlope <= 0) return null
        return (logHazard / ageSlope).takeIf { it.isFinite() }
    }
}

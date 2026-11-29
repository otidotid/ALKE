package com.otidotid.alke.analytics

import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.MetricSeriesRow
import java.time.LocalDate

/**
 * Read-only weekly adapter. Inputs are the existing canonical merged daily
 * rows and the existing VO2 output rows, including the current publication
 * candidate. No source engine, schema, UI, or original score is changed.
 * The caller must use the exact Saturday anchor of the production pipeline.
 */
internal object FitnessAgeV2WeeklyCandidate {
    fun compare(
        saturday: String,
        age: Double,
        sex: String,
        daily: List<DailyMetric>,
        historicalVo2: List<MetricSeriesRow>,
        currentVo2: MetricSeriesRow?,
        aerobicGuidelineMet: Boolean? = null,
        strengthGuidelineMet: Boolean? = null,
    ): FitnessAgeV2Candidate.Result? {
        val anchor = runCatching { LocalDate.parse(saturday) }.getOrNull() ?: return null
        if (anchor.dayOfWeek != java.time.DayOfWeek.SATURDAY) return null
        val history = (historicalVo2 + listOfNotNull(currentVo2))
            .filter { it.key == "vo2max_est" }
            .associateBy { it.day }.values.mapNotNull { row ->
                runCatching { LocalDate.parse(row.day) }.getOrNull()?.let {
                    FitnessAgeV2Candidate.Vo2(it, row.value)
                }
            }
        return FitnessAgeV2Candidate.calculate(age, sex, anchor, history,
            FitnessAgeV2Evidence.daily(daily, anchor),
            aerobicGuidelineMet, strengthGuidelineMet)
    }
}

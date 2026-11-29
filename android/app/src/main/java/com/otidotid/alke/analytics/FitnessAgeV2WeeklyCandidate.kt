package com.otidotid.alke.analytics

import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.WhoopRepository
import java.time.LocalDate

/**
 * Read-only weekly adapter. Inputs are the existing canonical merged daily
 * rows and the existing VO2 output rows, including the current publication
 * candidate. No source engine, schema, UI, or original score is changed.
 * The caller must use the exact Saturday anchor of the production pipeline.
 */
internal object FitnessAgeV2WeeklyCandidate {
    /**
     * Read the canonical repository's existing outputs, never raw HR or snapshots.
     * Called only for an eligible Saturday; no write, no source-engine invocation.
     * The production caller must still supply validated behavioral evidence before
     * replacing a headline. This read path does not activate the candidate.
     */
    suspend fun read(
        repo: WhoopRepository,
        importedDeviceId: String,
        saturday: String,
        age: Double,
        sex: String,
        currentVo2: MetricSeriesRow?,
        freshDaily: List<DailyMetric> = emptyList(),
        aerobicGuidelineMet: Boolean? = null,
        strengthGuidelineMet: Boolean? = null,
    ): FitnessAgeV2Candidate.Result? {
        val anchor = runCatching { LocalDate.parse(saturday) }.getOrNull() ?: return null
        if (anchor.dayOfWeek != java.time.DayOfWeek.SATURDAY) return null
        val from = FitnessAgeV2Research.window(anchor).from.toString()
        val daily = (repo.daysMerged(importedDeviceId) + freshDaily)
            .filter { it.day in from..saturday }.associateBy { it.day }.values.toList()
        val vo2 = repo.metricSeriesComputedUnion(importedDeviceId, "vo2max_est", from, saturday)
        return compare(saturday, age, sex, daily, vo2, currentVo2,
            aerobicGuidelineMet, strengthGuidelineMet)
    }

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

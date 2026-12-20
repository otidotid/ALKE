package com.otidotid.alke.analytics

import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.ScoreInputProvenanceRow
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV2WeeklyCandidateTest {
    @Test fun onlySaturdayUsesExistingOutputAndCurrentPointWins() {
        val rows = listOf(
            MetricSeriesRow("s", "2026-11-14", "vo2max_est", 48.0),
            MetricSeriesRow("s", "2026-11-21", "vo2max_est", 49.0),
            MetricSeriesRow("s", "2026-11-28", "vo2max_est", 30.0),
            MetricSeriesRow("s", "2026-11-28", "fitness_age", 10.0),
            MetricSeriesRow("s", "2026-12-05", "vo2max_est", 80.0))
        val current = MetricSeriesRow("s", "2026-11-28", "vo2max_est", 50.0)
        val d = listOf(DailyMetric("s", "2026-11-28", restingHr = 48))
        val result = FitnessAgeV2WeeklyCandidate.compare("2026-11-28", 40.0, "male", d, rows, current)!!
        assertEquals(49.0, result.vo2Median, 1e-9)
        assertEquals(3, result.vo2Weeks)
        assertNull(FitnessAgeV2WeeklyCandidate.compare("2026-11-29", 40.0, "male", d, rows, current))
    }
    @Test fun publicationChangesOnlyCurrentHeadlineAndItsProvenance() {
        val sat = "2026-11-28"
        val old = MetricSeriesRow("s", "2026-11-21", "fitness_age", 40.0)
        val age = MetricSeriesRow("s", sat, "fitness_age", 41.0)
        val vo2 = MetricSeriesRow("s", sat, "vo2max_est", 50.0)
        val factor = MetricSeriesRow("s", sat, "fitness_factor_metabolic_delta", 0.0)
        val rows = listOf(old, age, vo2, factor)
        val traces = rows.map { ScoreInputProvenanceRow(
            deviceId = it.deviceId, day = it.day, key = it.key,
            sourceId = it.deviceId, algorithmVersion = "legacy", observedInputs = "original",
        ) }
        val result = FitnessAgeV2WeeklyCandidate.compare(sat, 40.0, "male", emptyList(),
            listOf(MetricSeriesRow("s", "2026-11-14", "vo2max_est", 48.0),
                MetricSeriesRow("s", "2026-11-21", "vo2max_est", 49.0)), vo2)!!
        val (updated, updatedTraces) = FitnessAgeV2WeeklyCandidate.publication(rows, traces, sat, result)
        assertEquals(listOf(old, age.copy(value = result.estimatedAge), vo2, factor), updated)
        assertEquals(traces.filterIndexed { i, _ -> i != 1 },
            updatedTraces.filterIndexed { i, _ -> i != 1 })
        assertEquals(FitnessAgeV2Candidate.VERSION, updatedTraces[1].algorithmVersion)
        assertTrue(updatedTraces[1].observedInputs!!.contains("illustrative age slope"))
        assertEquals(rows to traces, FitnessAgeV2WeeklyCandidate.publication(rows, traces, sat, null))
        assertEquals(rows to traces, FitnessAgeV2WeeklyCandidate.publication(rows, traces, "2026-11-29", result))
        val withoutTrace = traces.filter { it.day != sat || it.key != "fitness_age" }
        assertEquals(rows to withoutTrace,
            FitnessAgeV2WeeklyCandidate.publication(rows, withoutTrace, sat, result))
    }
    @Test fun historicalVo2NeedsAnExactKnownEstimatorTrace() {
        val row = MetricSeriesRow("s", "2026-11-21", "vo2max_est", 49.0)
        fun trace(source: String, version: String) = ScoreInputProvenanceRow(
            deviceId = row.deviceId, day = row.day, key = row.key,
            sourceId = source, algorithmVersion = version, observedInputs = "estimate",
        )
        val nes = trace("nes", FitnessAgeEngine.ALGORITHM_VERSION)
        assertTrue(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, nes))
        assertTrue(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row,
            trace("uth", "vo2max-uth-hr-ratio-v1")))
        assertTrue(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row,
            trace("pace", WorkoutPaceVo2Engine.ALGORITHM_VERSION)))
        assertTrue(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, trace("pace", WorkoutPaceVo2Engine.LEGACY_VERSION)))
        assertFalse(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, null))
        assertFalse(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, nes.copy(day = "2026-11-14")))
        assertFalse(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, nes.copy(deviceId = "other")))
        assertFalse(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, nes.copy(key = "fitness_age")))
        assertFalse(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, nes.copy(algorithmVersion = "unknown")))
        assertFalse(FitnessAgeV2WeeklyCandidate.hasKnownEstimator(row, nes.copy(sourceId = "cpET")))
    }
    @Test fun missingCandidateDoesNotOverwritePreviousScoreOrItsFactors() {
        val day = "2026-12-05"
        val rows = listOf(
            MetricSeriesRow("s", day, "fitness_age", 35.0),
            MetricSeriesRow("s", day, "fitness_age_confidence", 1.0),
            MetricSeriesRow("s", day, "fitness_factor_metabolic_delta", 0.0),
            MetricSeriesRow("s", day, "vo2max_est", 52.0))
        val traces = rows.map { ScoreInputProvenanceRow(
            deviceId = it.deviceId, day = it.day, key = it.key,
            sourceId = "nes", algorithmVersion = "legacy",
        ) }
        val result = FitnessAgeV2WeeklyCandidate.publicationOrHold(rows, traces, day, null)
        assertEquals(listOf(rows.last()), result.first)
        assertEquals(listOf(traces.last()), result.second)
    }

    @Test fun missingPreviouslyMeasuredFactorHoldsHeadline() {
        val day = "2026-12-05"
        val points = listOf("2026-11-21", "2026-11-28", day).map {
            MetricSeriesRow("s", it, "vo2max_est", 52.0)
        }
        val candidate = FitnessAgeV2WeeklyCandidate.compare(
            day, 40.0, "male", emptyList(), points.dropLast(1), points.last())!!
        val previous = ScoreInputProvenanceRow(
            deviceId = "s", day = "2026-11-28", key = "fitness_age",
            sourceId = "v2", algorithmVersion = FitnessAgeV2Candidate.VERSION,
            observedInputs = "product adjustments=hrv_policy=-0.4; bounded adjustment=-0.4",
        )
        assertFalse(FitnessAgeV2WeeklyCandidate.retainsMeasuredFactors(previous, candidate))
        assertTrue(FitnessAgeV2WeeklyCandidate.retainsMeasuredFactors(previous,
            candidate.copy(adjustments = listOf(FitnessAgeV2Candidate.Contrast("hrv_policy", 0.4)))))
    }

    @Test fun legacyGapFillPreservesCurrentMeasuredZeroAndDeduplicatesDates() {
        val fresh = DailyMetric("s-alke", "2026-11-12", restingHr = 50, steps = 0)
        val legacy = DailyMetric("s-noop", "2026-11-12", restingHr = 70, avgHrv = 45.0, steps = 5000)
        val old = DailyMetric("s-noop", "2026-11-11", restingHr = 51)
        val merged = com.otidotid.alke.data.WhoopRepository.unionByDay(
            listOf(listOf(fresh), listOf(legacy, old)))
        assertEquals(2, merged.size)
        val same = merged.single { it.day == fresh.day }
        assertEquals(50, same.restingHr)
        assertEquals(0, same.steps)
        assertEquals(45.0, same.avgHrv!!, 1e-9)
    }
}

package com.otidotid.alke.analytics

import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.DailyMetric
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
}

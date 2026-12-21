package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Single-pass aggregation guards. These tests require Gradle to execute. */
class DailyEffortV725RegressionTest {
    private val baselineHr = 60.0
    private val maxHr = 180.0
    // One 20-min imported workout at HRR 40%, 20-min non-workout Z1.
    private val samples = (0 until 2400).map { i ->
        HrSample("d", 1700000000L + i, if (i < 1200) 108 else 126)
    }

    @Test fun missingProvenanceIsExactlyLegacy() {
        val old = StrainScorer.strain(samples, maxHr, baselineHr)!!
        val optInEmpty = StrainScorer.strain(samples, maxHr, baselineHr,
            verifiedWorkoutWindows = emptyList())!!
        assertEquals(old, optInEmpty, 0.0)
    }

    @Test fun actualWindowRaisesOnlyLowHrrWorkoutPart() {
        val legacy = StrainScorer.strain(samples, maxHr, baselineHr)!!
        val corrected = StrainScorer.strain(samples, maxHr, baselineHr,
            verifiedWorkoutWindows = listOf(1700000000L..1700001199L))!!
        assertTrue(corrected > legacy)
        assertTrue(corrected < 100.0)
        val outsideOnly = StrainScorer.strain(samples, maxHr, baselineHr,
            verifiedWorkoutWindows = listOf(1700001200L..1700002399L))!!
        assertEquals(legacy, outsideOnly, 0.0)
    }

    @Test fun overlappingWindowsDoNotDoubleCount() {
        val single = StrainScorer.strain(samples, maxHR = maxHr, restingHR = baselineHr,
            verifiedWorkoutWindows = listOf(1700000000L..1700001199L))!!
        val overlap = StrainScorer.strain(samples, maxHR = maxHr, restingHR = baselineHr,
            verifiedWorkoutWindows = listOf(1700000000L..1700001199L, 1700000300L..1700000900L))!!
        assertEquals(single, overlap, 0.0)
    }
}


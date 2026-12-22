package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression guards for experimental opt-in calculation; not a production switch. */
class StrainLowHrrWorkoutGuardTest {
    private val samples = listOf(HrSample("d", 1000L, 100), HrSample("d", 1060L, 110))

    @Test fun missingWorkoutMaskNeverAddsLoad() {
        val durations = listOf(1.0, 1.0)
        val original = StrainScorer.edwardsTRIMP(samples, 60.0, 120.0, durations)
        val corrected = StrainScorer.edwardsWorkoutAwareTRIMP(samples, 60.0, 120.0, durations, listOf(false, false))
        assertEquals(original, corrected, 0.0)
    }

    @Test fun workoutAddsOnlyBelowExistingZone() {
        val durations = listOf(1.0, 1.0)
        val original = StrainScorer.edwardsTRIMP(samples, 60.0, 120.0, durations)
        val corrected = StrainScorer.edwardsWorkoutAwareTRIMP(samples, 60.0, 120.0, durations, listOf(true, true))
        assertTrue(corrected > original)
        assertTrue(corrected <= 2.0)
    }

    @Test fun highZoneUnchanged() {
        val s = listOf(HrSample("d", 1000L, 170), HrSample("d", 1060L, 175))
        val d = listOf(1.0, 1.0)
        assertEquals(StrainScorer.edwardsTRIMP(s, 60.0, 120.0, d),
            StrainScorer.edwardsWorkoutAwareTRIMP(s, 60.0, 120.0, d, listOf(true, true)), 0.0)
    }
}

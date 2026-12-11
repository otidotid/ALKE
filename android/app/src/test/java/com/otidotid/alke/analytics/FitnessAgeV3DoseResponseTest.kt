package com.otidotid.alke.analytics

import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV3DoseResponseTest {
    @Test fun everyAdditionalHourStillCountsAfterTwoHours() {
        val c = (0..12).map { FitnessAgeV3DoseResponse.strengthCredit(it * 60.0)!! }
        assertEquals(0.0, c.first(), 1e-12)
        assertEquals(0.5, c[2], 1e-12)
        assertTrue(c.zipWithNext().all { (a, b) -> b > a && b < 1.0 })
        val increments = c.zipWithNext { a, b -> b - a }
        assertTrue(increments.zipWithNext().all { (a, b) -> b < a })
    }

    @Test fun sixToFivePointOneHoursRetainsMostButNotAllCredit() {
        val c = FitnessAgeV3DoseResponse.compareStrength(360.0, 306.0)!!
        assertEquals(0.75, c.beforeCredit, 1e-12)
        assertEquals(306.0 / 426.0, c.afterCredit, 1e-12)
        assertEquals(54.0, c.freedMinutes, 1e-12)
        assertTrue(c.creditDelta < 0.0)
        assertTrue(c.afterCredit / c.beforeCredit > 0.95)
        assertNull(FitnessAgeV3DoseResponse.candidateYearDelta(c, null))
        assertTrue(FitnessAgeV3DoseResponse.candidateYearDelta(c, 1.0)!! > 0.0)
    }

    @Test fun missingOrInvalidDataCannotBecomeZero() {
        assertNull(FitnessAgeV3DoseResponse.strengthCredit(null))
        assertNull(FitnessAgeV3DoseResponse.strengthCredit(-1.0))
        assertNull(FitnessAgeV3DoseResponse.strengthCredit(Double.NaN))
        assertNull(FitnessAgeV3DoseResponse.strengthCredit(Double.POSITIVE_INFINITY))
        assertNull(FitnessAgeV3DoseResponse.compareStrength(360.0, null))
        assertNull(FitnessAgeV3DoseResponse.credit(120.0, 0.0))
        assertNull(FitnessAgeV3DoseResponse.strengthCredit(11000.0))
    }
}

package com.otidotid.alke.analytics

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ln

class FitnessAgeV2CandidateTest {
    private val m = FitnessAgeV2Candidate
    private val anchor = LocalDate.parse("2026-11-28")
    private val daily = FitnessAgeV2Evidence.Daily(80, 70, 48.0, 70, 8.0, 75, 7000.0)
    private fun points(v: Double) = (0L..4L).map { FitnessAgeV2Candidate.Vo2(anchor.minusWeeks(it), v) }

    @Test fun friendMediansAndSexAreExplicit() {
        assertEquals(35.3, m.referenceVo2(44.5, "male")!!, 1e-9)
        assertEquals(25.7, m.referenceVo2(44.5, "female")!!, 1e-9)
        assertNull(m.referenceVo2(44.5, ""))
        assertNull(m.referenceVo2(19.0, "male"))
    }

    @Test fun highFitnessNotForcedToAnyTargetAge() {
        val good = m.calculate(44.5, "male", anchor, points(50.0), daily)!!
        val normal = m.calculate(44.5, "male", anchor, points(35.3), daily)!!
        val poor = m.calculate(44.5, "male", anchor, points(25.0), daily)!!
        assertTrue(good.estimatedAge < normal.estimatedAge)
        assertEquals(44.5, normal.estimatedAge, 1e-9)
        assertTrue(poor.estimatedAge > normal.estimatedAge)
        assertTrue(good.sensitivityLow <= good.estimatedAge)
        assertTrue(good.sensitivityHigh >= good.estimatedAge)
    }

    @Test fun unknownBehaviorIsNotInactivityAndNoRhrDoubleCount() {
        val a = m.calculate(44.5, "male", anchor, points(50.0), daily)!!
        val b = m.calculate(44.5, "male", anchor, points(50.0),
            daily.copy(medianRhr = 65.0))!!
        assertEquals(a.estimatedAge, b.estimatedAge, 1e-9)
        assertEquals(listOf("crf"), a.contrasts.map { it.key })
        assertNull(m.behaviorLogHazard(null, false, 8.0, 80))
        assertNull(m.behaviorLogHazard(false, false, 8.0, 5))
        assertNull(m.behaviorLogHazard(false, false, 9.5, 80))
        assertEquals(ln(2.20), m.behaviorLogHazard(false, false, 10.0, 80)!!, 1e-9)
    }

    @Test fun jointlyEstimatedBehaviorNotProductOfMarginalHazards() {
        assertEquals(ln(1.68), m.behaviorLogHazard(false, false, 8.0, 80)!!, 1e-9)
        assertEquals(ln(1.21), m.behaviorLogHazard(true, false, 8.0, 80)!!, 1e-9)
        assertEquals(ln(1.56), m.behaviorLogHazard(false, true, 8.0, 80)!!, 1e-9)
        assertEquals(0.0, m.behaviorLogHazard(true, true, 8.0, 80)!!, 1e-9)
        val result = m.calculate(44.5, "male", anchor, points(50.0), daily, true, true)!!
        assertEquals(2, result.contrasts.size)
        assertEquals(m.calculate(44.5, "male", anchor, points(50.0), daily)!!.estimatedAge - 0.5,
            result.estimatedAge, 1e-9)
    }

    @Test fun historicalVo2DoesNotLeakOrMultiplyDuplicateWeeks() {
        val data = points(45.0) + FitnessAgeV2Candidate.Vo2(anchor.plusDays(1), 80.0) +
            FitnessAgeV2Candidate.Vo2(anchor.minusDays(90), 80.0) + FitnessAgeV2Candidate.Vo2(anchor.minusDays(7), 45.0)
        val result = m.calculate(44.5, "male", anchor, data, daily)!!
        assertEquals(5, result.vo2Weeks)
        assertEquals(45.0, result.vo2Median, 1e-9)
        assertNull(m.calculate(44.5, "male", anchor, data.take(2), daily))
    }

    @Test fun ageSpecificSleepStrataMatchPublishedTable() {
        assertEquals(ln(1.08), m.behaviorLogHazard(true, true, 6.0, 80, 40.0)!!, 1e-9)
        assertEquals(ln(1.40), m.behaviorLogHazard(true, true, 9.0, 80, 70.0)!!, 1e-9)
        assertEquals(0.0, m.behaviorLogHazard(true, true, 9.0, 80, 40.0)!!, 1e-9)
        assertEquals(ln(2.32), m.behaviorLogHazard(false, true, 10.0, 80, 40.0)!!, 1e-9)
        assertNull(m.behaviorLogHazard(true, true, 6.5, 80, 40.0))
        assertNull(m.behaviorLogHazard(true, true, 8.5, 80, 70.0))
    }
    @Test fun secondaryFactorsAreBoundedAndNeverPullNeutralAgeTowardChronologicalAge() {
        val missing = daily.copy(sleepDays = 0, stepDays = 0)
        val core = m.calculate(44.5, "male", anchor, points(50.0), missing)!!
        val neutral = m.calculate(44.5, "male", anchor, points(50.0), daily,
            metabolic = FitnessAgeV2Candidate.MetabolicEvidence(20.0, 0.0))!!
        assertEquals(core.estimatedAge, neutral.estimatedAge, 1e-9)
        val good = m.calculate(44.5, "male", anchor, points(50.0),
            daily.copy(meanSteps = 11000.0, hrvDays = 80, medianHrv = 70.0,
                durationConsistency = 1.0), strengthGuidelineMet = true)!!
        assertTrue(good.estimatedAge < core.estimatedAge)
        val poor = m.calculate(44.5, "male", anchor, points(50.0),
            daily.copy(meanSteps = 1000.0, meanSleepHours = 3.0, hrvDays = 80, medianHrv = 5.0,
                durationConsistency = 0.1), strengthGuidelineMet = false,
            metabolic = FitnessAgeV2Candidate.MetabolicEvidence(50.0, 4.0))!!
        assertTrue(poor.estimatedAge > core.estimatedAge)
        assertEquals(4.0, poor.adjustmentTotal, 1e-9)
        assertTrue(good.adjustmentTotal >= -4.0)
    }
}

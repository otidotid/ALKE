package com.otidotid.alke.analytics

import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.ScoreInputProvenanceRow
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV3CandidateTest {
    private val base = FitnessAgeV2Candidate.Result(
        34.0, 30.0, 34.0, emptyList(), 52.5, 37.28, 6, 71,
        listOf(FitnessAgeV2Candidate.Contrast("hrv_policy", -0.5),
            FitnessAgeV2Candidate.Contrast("sleep_policy", 0.4),
            FitnessAgeV2Candidate.Contrast("steps_policy", -0.6),
            FitnessAgeV2Candidate.Contrast("strength_policy", -0.5),
            FitnessAgeV2Candidate.Contrast("metabolic_policy", 0.0)), -1.2)
    private fun dose(minutes: Double?) =
        FitnessAgeV3Evidence.Dose(720.0, 720.0, minutes, 5.0)

    @Test fun higherStrengthDoseContinuesToAffectActualCandidateWithDiminishingReturns() {
        val scores = (0..10).map {
            FitnessAgeV3Candidate.calculate(40.0, "male", base, dose(it * 60.0))!!.estimatedAge
        }
        assertTrue(scores.zipWithNext().all { (a,b) -> b < a })
        val gains = scores.zipWithNext { a,b -> a-b }
        assertTrue(gains.zipWithNext().all { (a,b) -> b < a })
        assertEquals(29.25, scores[6], 1e-9)
        assertEquals(0.75, FitnessAgeV3DoseResponse.strengthCredit(360.0)!!, 1e-9)
    }

    @Test fun acceptedAiScalarRemainsExactlyFifteenPercentAndNotAddedTwice() {
        val local = FitnessAgeV3Candidate.calculate(40.0, "male", base, dose(360.0))!!
        val ai = FitnessAgeV3Candidate.calculate(40.0, "male", base, dose(360.0), 2.0)!!
        assertEquals(0.3, ai.estimatedAge - local.estimatedAge, 1e-9)
        assertEquals(FitnessAgeV3Candidate.AI_VERSION, ai.algorithmVersion)
        assertEquals(1, ai.adjustments.count { it.key == "metabolic_policy" })
    }

    @Test fun publishedV3ScenarioMatchesRecalculationAndMissingDoseHolds() {
        val day = "2026-12-05"
        val result = FitnessAgeV3Candidate.calculate(40.0, "male", base, dose(360.0))!!
        val row = MetricSeriesRow("s", day, "fitness_age", 35.0)
        val trace = ScoreInputProvenanceRow(deviceId = "s", day = day, key = row.key,
            sourceId = "s", algorithmVersion = "legacy", observedInputs = "original")
        val (rows, traces) = FitnessAgeV2WeeklyCandidate.publicationOrHold(
            listOf(row), listOf(trace), day, result)
        assertEquals(FitnessAgeV3Candidate.VERSION, traces.single().algorithmVersion)
        assertEquals(result.estimatedAge, rows.single().value, 1e-9)
        val replay = FitnessAgeWhatIf.reducedVolume(40.0, result.estimatedAge, traces.single(), dose(360.0))!!
        val alternative = FitnessAgeV3Candidate.calculate(40.0, "male", base, dose(306.0))!!
        assertEquals(alternative.estimatedAge, replay.projectedAge, 1e-9)
        assertTrue(replay.projectedAge > replay.baselineAge)
        val missing = FitnessAgeV3Candidate.calculate(40.0, "male", base, dose(null))!!
        assertFalse(FitnessAgeV2WeeklyCandidate.retainsMeasuredFactors(traces.single(), missing))
    }

    @Test fun legacyReadinessIsExplicitAndCannotBeUsedAsLongitudinalFallback() {
        val day = "2026-12-05"
        val row = MetricSeriesRow("s", day, "fitness_age", 35.0)
        val trace = ScoreInputProvenanceRow(deviceId = "s", day = day, key = row.key,
            sourceId = "s", algorithmVersion = AlkeWeightedFitnessAge.ALGORITHM_VERSION)
        assertEquals(listOf(row) to listOf(trace),
            FitnessAgeV2WeeklyCandidate.publicationOrHold(listOf(row), listOf(trace), day, null, true))
        assertTrue(FitnessAgeV2WeeklyCandidate.publicationOrHold(
            listOf(row), listOf(trace), day, null).first.isEmpty())
    }
}

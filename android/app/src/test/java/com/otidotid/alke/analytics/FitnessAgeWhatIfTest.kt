package com.otidotid.alke.analytics

import com.otidotid.alke.data.ScoreInputProvenanceRow
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeWhatIfTest {
    private val dose = FitnessAgeV3Evidence.Dose(720.0, 720.0, 360.0, 5.0)
    private val trace = ScoreInputProvenanceRow(
        deviceId = "s", day = "2026-12-05", key = "fitness_age",
        sourceId = "s", algorithmVersion = FitnessAgeV2Candidate.VERSION,
        observedInputs = "contrasts (not additive)=crf=-5.0; product adjustments=hrv_policy=-0.5, strength_policy=-0.5; bounded adjustment=-1.0;",
    )

    @Test fun sameInputsAndStrengthFrequencyPreserveScoreAtReducedDose() {
        val result = FitnessAgeWhatIf.reducedVolume(40.0, 34.0, trace, dose)!!
        assertEquals(34.0, result.projectedAge, 1e-9)
        assertEquals(612.0, result.runningMinutesAfter, 1e-9)
        assertEquals(306.0, result.strengthMinutesAfter, 1e-9)
        assertEquals(162.0, result.releasedMinutesPerWeek, 1e-9)
    }

    @Test fun neverPredictFromUnknownOrInconsistentScore() {
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 33.0, trace, dose))
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 34.0, null, dose))
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 34.0, trace.copy(algorithmVersion = "legacy"), dose))
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 34.0, trace, dose.copy(strengthDaysPerWeek = null)))
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 34.0, trace, dose.copy(runningMinutesPerWeek = 100.0)))
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 34.0, trace.copy(
            observedInputs = "contrasts (not additive)=crf=-5.0; product adjustments=hrv_policy=-1.0; bounded adjustment=-1.0;"), dose))
        assertNull(FitnessAgeWhatIf.reducedVolume(40.0, 34.0, trace, dose, 0.8))
    }
}

package com.otidotid.alke.analytics

import com.otidotid.alke.analytics.WearAwareStepsFusion.Provider
import com.otidotid.alke.analytics.WearAwareStepsFusion.Sample
import com.otidotid.alke.analytics.WearAwareStepsFusion.Wear
import org.junit.Assert.*
import org.junit.Test

class WearAwareStepsFusionTest {
    private fun h(t: Long, n: Double?, wear: Wear = Wear.WORN) = Sample(t, Provider.HELIO, wear, n)
    private fun w(t: Long, n: Double?, wear: Wear = Wear.WORN) = Sample(t, Provider.WHOOP, wear, n)

    @Test fun rotationAddsDisjointMinutesNotOverlappingDevices() {
        val rows = listOf(
            h(0, 80.0), w(0, 200.0, Wear.OFF_BODY),
            h(1, 100.0, Wear.OFF_BODY), w(1, 70.0),
            h(2, 90.0), w(2, 120.0),
            w(3, 50.0), h(3, 90.0, Wear.OFF_BODY)
        )
        val r = WearAwareStepsFusion.resolve(rows, 0, 4)
        assertEquals(290L, r.total)
        assertEquals(4, r.coveredMinutes)
        assertEquals(listOf(Provider.HELIO,Provider.WHOOP,Provider.HELIO,Provider.WHOOP),r.minutes.map { it.selected })
    }

    @Test fun allOrderedPairsOfWearConditionsAreSupported() {
        for (a in 1..3) for (b in 1..3) {
            fun rows(t: Long, state: Int) = listOf(
                h(t, 10.0, if (state == 2) Wear.OFF_BODY else Wear.WORN),
                w(t, 20.0, if (state == 1) Wear.OFF_BODY else Wear.WORN)
            )
            val r = WearAwareStepsFusion.resolve(rows(0,a)+rows(1,b),0,2)
            assertEquals((if(a==2)20L else 10L)+(if(b==2)20L else 10L),r.total)
        }
    }

    @Test fun repeatedBothWornSamplesNeverDoubleCount() {
        val rows = listOf(h(0,30.0),w(0,50.0),h(1,40.0),w(1,60.0))
        assertEquals(70L,WearAwareStepsFusion.resolve(rows+rows,0,2).total)
    }

    @Test fun validMeasuredZeroWinsButMissingHelioFallsBack() {
        val r = WearAwareStepsFusion.resolve(listOf(h(0,0.0),w(0,50.0),h(1,null),w(1,25.0)),0,2)
        assertEquals(25L,r.total)
        assertEquals(listOf(Provider.HELIO,Provider.WHOOP),r.minutes.map { it.selected })
    }

    @Test fun unknownAndOffBodyAreNotProofOfWearOrZeroSteps() {
        val r = WearAwareStepsFusion.resolve(listOf(h(0,10.0,Wear.UNKNOWN),w(0,20.0,Wear.OFF_BODY)),0,2)
        assertNull(r.total)
        assertEquals(2,r.unresolvedMinutes)
    }

    @Test fun conflictingSameMinuteRecordsCannotInflateCount() {
        val r = WearAwareStepsFusion.resolve(listOf(h(0,30.0),h(0,40.0),w(0,25.0),h(1,30.0),h(1,30.0,Wear.OFF_BODY)),0,2)
        assertEquals(25L,r.total)
        assertEquals(1,r.unresolvedMinutes)
    }

    @Test fun bothConfirmedOffBodyIsZeroButAbsentWearIsUnknown() {
        val r = WearAwareStepsFusion.resolve(listOf(h(0,null,Wear.OFF_BODY),w(0,null,Wear.OFF_BODY)),0,2)
        assertEquals(0L,r.total)
        assertEquals(1,r.coveredMinutes)
        assertNull(r.minutes[1].steps)
    }

    @Test fun whoopMotionUsesOriginalCoefficientWithoutCrossingHelioMinute() {
        fun g(t:Long,x:Double) = com.otidotid.alke.data.GravitySample("w",t,x,0.0,0.0)
        val cal = StepsEstimateEngine.Calibration(10.0,3,0.8,false)
        val worn = listOf(WearAwareStepsInputs.WearEvent(0,Wear.WORN))
        val gravity = listOf(g(1,0.0),g(61,2.0),g(121,5.0),g(181,9.0))
        val raw = WearAwareStepsInputs.whoop(gravity,worn,cal,0,4)
        assertEquals(90L,WearAwareStepsFusion.resolve(raw,0,4).total)
        val filtered = WearAwareStepsInputs.whoop(gravity,worn,cal,0,4,setOf(1L))
        val r = WearAwareStepsFusion.resolve(filtered + h(1,15.0),0,4)
        assertEquals(55L,r.total)
        assertNull(r.minutes[2].steps)
    }

    @Test fun unknownWearAndDoNotCarryMotionOverRemoval() {
        fun g(t:Long,x:Double) = com.otidotid.alke.data.GravitySample("w",t,x,0.0,0.0)
        val cal = StepsEstimateEngine.Calibration(10.0,3,0.8,false)
        val gravity = listOf(g(1,0.0),g(61,2.0),g(121,100.0),g(181,102.0),g(241,105.0))
        val events = listOf(WearAwareStepsInputs.WearEvent(0,Wear.WORN),
            WearAwareStepsInputs.WearEvent(120,Wear.OFF_BODY),
            WearAwareStepsInputs.WearEvent(180,Wear.WORN))
        val r = WearAwareStepsFusion.resolve(WearAwareStepsInputs.whoop(gravity,events,cal,0,5),0,5)
        assertEquals(50L,r.total)
        assertNull(r.minutes[2].steps)
        assertNull(r.minutes[3].steps)
        assertNull(WearAwareStepsFusion.resolve(WearAwareStepsInputs.whoop(gravity,emptyList(),cal,0,5),0,5).total)
    }

    @Test fun legacyWearMinutesRequireActualValidStepRecordAndExplicitEvidenceWins() {
        val confirmed = WearAwareStepsInputs.confirmedHelioMinutes(
            listOf(60L to 0.0,120L to -1.0,180L to 1.0,180L to 0.0,240L to 1.0),
            listOf(0L to 0.0,60L to 12.0,120L to 1.0,180L to 4.0,
                300L to 255.0,360L to 1.5,420L to null)
        )
        assertEquals(setOf(0L,4L),confirmed)
    }

    @Test fun explicitHelioOffBodyOverridesLegacyStepEvidence() {
        val sample = WearAwareStepsInputs.helio(60L,100.0,Wear.OFF_BODY)
        assertNull(WearAwareStepsFusion.resolve(listOf(sample),1,2).total)
        val legacy = WearAwareStepsInputs.helio(60L,12.0,null)
        assertEquals(12L,WearAwareStepsFusion.resolve(listOf(legacy),1,2).total)
    }

    @Test fun partialHelioCannotReplaceLegacyWholeDayEstimate() {
        val p = WearAwareStepsSelection
        val partial = WearAwareStepsSelection.Candidate(924,120,700,120,0)
        val estimate = WearAwareStepsSelection.Reading(11000,"my-whoop-alke",true)
        val selected = p.choose(partial,null,null,estimate,null)
        assertEquals(11000,selected?.value)
        assertFalse(selected!!.wearVerified)
        assertTrue(selected.estimated)
        assertEquals("On-device · legacy estimate",selected.source)
    }

    @Test fun completeFusionWinsWithoutAddingLegacyTotal() {
        val p = WearAwareStepsSelection
        val fused = WearAwareStepsSelection.Candidate(11000,700,700,300,400)
        val estimate = WearAwareStepsSelection.Reading(10000,"my-whoop-alke",true)
        val selected = p.choose(fused,null,null,estimate,null)
        assertEquals(11000,selected?.value)
        assertTrue(selected!!.wearVerified)
        assertFalse(selected.partial)
        assertTrue(selected.estimated)
    }

    @Test fun partialCandidateIsLabelledWhenNoFallbackExists() {
        val p = WearAwareStepsSelection
        val selected = p.choose(WearAwareStepsSelection.Candidate(924,120,700,120,0),null,null,null,null)
        assertEquals(924,selected?.value)
        assertTrue(selected!!.partial)
        assertNull(p.choose(WearAwareStepsSelection.Candidate(924,800,700,120,0),null,null,null,null))
    }

    @Test fun onlyRequestedMinutesAreIncludedAndEstimatesRoundOnce() {
        val r = WearAwareStepsFusion.resolve(listOf(h(-1,100.0),w(0,0.6),w(1,0.6),h(2,100.0)),0,2)
        assertEquals(1L,r.total)
        assertEquals(2,r.coveredMinutes)
    }
}

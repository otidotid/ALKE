package com.otidotid.alke.analytics

import com.otidotid.alke.data.GravitySample
import com.otidotid.alke.data.RrInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** No synthetic input may become a patient diagnosis; these are algorithm shape tests only. */
class SleepHypopneaRiskEngineTest {
    private val start = 1_792_000_000L
    private val length = 4L * 3600L
    private val end = start + length

    private fun beats(pattern: (Int) -> Int): List<RrInterval> {
        val out = ArrayList<RrInterval>()
        for (bucket in 0 until (length / 5L).toInt()) {
            val ms = pattern(bucket * 5)
            repeat(4) { j ->
                out.add(RrInterval("my-whoop", start + bucket * 5 + j, ms))
            }
        }
        return out
    }

    @Test fun vendorEvidenceAddsPositiveSupportWithoutInventingCoverageOrCountingOverlap() {
        val engine = SleepHypopneaRiskEngine
        val low = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.LOW,0.0,240)
        val wear = (start/60L..(end-1L)/60L).toSet()
        val events = (0 until 20).map { start + 60L + it*300L }
        val input = events + events + events.map { it+5L } + listOf(start-1L,end)
        val result = engine.withVendorEvidence(low,start,end,input,wear)
        assertEquals(20,result.vendorDesaturationRecords)
        assertEquals(5.0,result.vendorRecordsPerSessionHour!!,0.0001)
        assertEquals(SleepHypopneaRiskEngine.Risk.MEDIUM,result.risk)
        assertTrue(result.vendorBreathingSupport)
        assertEquals(low.validMinutes,result.validMinutes)
        assertEquals(low.cvhrPatternsPerHour,result.cvhrPatternsPerHour)
        assertEquals(low,engine.withVendorEvidence(low,start,end,emptyList(),wear))
        val insufficient = low.copy(validMinutes=119)
        assertFalse(engine.withVendorEvidence(insufficient,start,end,input,wear).vendorBreathingSupport)
        val partialWear = (start/60L..(start+3600L-1L)/60L).toSet()
        assertFalse(engine.withVendorEvidence(low,start,end,input,partialWear).vendorBreathingSupport)
    }

    @Test fun coverageReportsActualUsableBinsAndSupportRatherThanMissingHistory() {
        val engine = SleepHypopneaRiskEngine
        val hr = (start until end step 5L).map {
            com.otidotid.alke.data.HrBucket(bucket = it, avgBpm = 65.0, minBpm = 65.0, maxBpm = 65.0)
        }
        val dense = engine.inputCoverage(start, end, beats { 840 }, hr, true)
        assertEquals(1.0, dense.rrFraction, 0.0001)
        assertEquals(1.0, dense.hrFraction, 0.0001)
        assertTrue(dense.rrEligible)
        assertTrue(dense.hrEligible)
        val sparse = engine.inputCoverage(start, end, emptyList(), hr.filterIndexed { i, _ -> i % 12 == 0 }, true)
        assertEquals(1.0 / 12.0, sparse.hrFraction, 0.0001)
        assertFalse(sparse.hrEligible)
        assertFalse(engine.inputCoverage(start, end, emptyList(), hr, false).hrEligible)
        val flagged = engine.inputCoverage(start, end, beats { 840 }.map { it.copy(tsSuspect = 1) }, emptyList(), false)
        assertEquals(0.0, flagged.rrFraction, 0.0001)
        assertFalse(flagged.rrEligible)
    }

    @Test fun helioSparseSummariesNeverFabricateAClassification() {
        val result = SleepHypopneaRiskEngine.assessHelio(start, end, end + 3600L,
            emptyList(), emptySet(), 240, 240)
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE, result.risk)
        assertEquals(240, result.spo2Samples)
        assertEquals(240, result.respiratorySamples)
        assertFalse(result.usedRr)
    }

    @Test fun helioDenseHrNeedsConfirmedWearAndDoesNotPretendToBeRr() {
        val hr = (start until end step 5L).map {
            com.otidotid.alke.data.HrBucket(bucket = it, avgBpm = 65.0, minBpm = 65.0, maxBpm = 65.0)
        }
        val wear = (start / 60L until end / 60L).toSet()
        val now = end + 3600L
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE,
            SleepHypopneaRiskEngine.assessHelio(start, end, now, hr, emptySet(), 0, 0).risk)
        val ready = SleepHypopneaRiskEngine.assessHelio(start, end, now, hr, wear, 0, 0)
        assertEquals(SleepHypopneaRiskEngine.Risk.LOW, ready.risk)
        assertFalse(ready.usedRr)
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE,
            SleepHypopneaRiskEngine.assessHelio(start, end, now, hr.filterIndexed { i, _ -> i % 12 == 0 }, wear, 100, 100).risk)
    }

    @Test fun sourceSelectionDoesNotCombineOrAverageIndependentSensors() {
        val engine = SleepHypopneaRiskEngine
        val pulse = engine.assessHelio(start, end, end + 3600L, emptyList(), emptySet(), 100, 100)
        val ready = engine.assess(start, end, end + 3600L, beats { 840 }, emptyList())
        assertEquals(ready, engine.selectSource(listOf(pulse, ready)))
        assertEquals(pulse, engine.selectSource(listOf(SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE), pulse)))
    }

    @Test fun rrFractionAloneMustNotHideEligiblePulseFallback() {
        val shortEnd = start + 3L * 3600L
        val rr = beats { 840 }.filter { it.ts < start + 6600L }
        val hr = (start until shortEnd step 5L).map {
            com.otidotid.alke.data.HrBucket(it, 65.0, 65.0, 65.0)
        }
        val result = SleepHypopneaRiskEngine.assess(start, shortEnd, end + 3600L,
            rr, hr, confirmedWearSupport = true)
        assertTrue(result.isReady)
        assertFalse(result.usedRr)
    }

    @Test fun rotationUsesDisjointWornPulseSectionsInEitherDirection() {
        val e = SleepHypopneaRiskEngine
        val stop = start + 4L * 3600L
        val switch = start + 90L * 60L
        fun input(name: String, from: Long, to: Long, bpm: Double): SleepHypopneaRiskEngine.RotationInput {
            val hr = (from until to step 5L).map {
                com.otidotid.alke.data.HrBucket(bucket=it, avgBpm=bpm, minBpm=bpm, maxBpm=bpm)
            }
            val worn = (from / 60L..(to - 1L) / 60L).toSet()
            return SleepHypopneaRiskEngine.RotationInput(name,hr,worn)
        }
        val a = input("WHOOP",start,switch,60.0)
        val b = input("Helio",switch,stop,80.0)
        val result = e.assessRotatedPulse(start,stop,stop+3600L,listOf(a,b))
        assertTrue(result.isReady)
        assertEquals(240,result.validMinutes)
        assertEquals(0.0,result.cvhrPatternsPerHour!!,0.001)
        assertEquals(result,e.assessRotatedPulse(start,stop,stop+3600L,listOf(b,a)))
        assertFalse(e.assessRotatedPulse(start,stop,stop+3600L,listOf(a,b.copy(wornMinutes=emptySet()))).isReady)
        val overlapping = input("Helio",start+60L*60L,stop,80.0)
        val overlap = e.assessRotatedPulse(start,stop,stop+3600L,listOf(a,overlapping))
        assertEquals(240,overlap.validMinutes)
        assertEquals(0.0,overlap.cvhrPatternsPerHour!!,0.001)
        assertFalse(e.assessRotatedPulse(start,stop,stop+3600L,listOf(a,a.copy(source="alias"))).isReady)
    }

    @Test fun partialNightUsesOnlyContinuousRecordedSegments() {
        val e = SleepHypopneaRiskEngine
        val longerEnd = start + 8L * 3600L
        val twoHours = beats { 840 }.filter { it.ts < start + 7200L }
        val a = e.assess(start, longerEnd, longerEnd + 3600L, twoHours, emptyList())
        assertTrue(a.isReady)
        assertTrue(a.partialCoverage)
        assertEquals(120, a.validMinutes)
        val coverage = e.inputCoverage(start, longerEnd, twoHours, emptyList(), false)
        assertTrue(coverage.rrEligible)
        val fragmented = beats { 840 }.filter { ((it.ts - start) / 300L) % 2L == 0L }
        assertFalse(e.assess(start, longerEnd, longerEnd + 3600L, fragmented, emptyList()).isReady)
    }

    @Test fun fullPulseSourceWinsOverPartialBeatSource() {
        val e = SleepHypopneaRiskEngine
        val partial = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.LOW, validMinutes = 120, usedRr = true, partialCoverage = true)
        val full = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.LOW, validMinutes = 300, usedRr = false)
        assertEquals(full, e.selectSource(listOf(partial, full)))
    }

    @Test fun missingNightIsUnavailableRatherThanReportedLow() {
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L, emptyList(), emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE, a.risk)
        assertFalse(a.isReady)
    }

    @Test fun unfinishedSleepIsNeverAnalyzed() {
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 100L,
            beats { 820 }, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.WAITING, a.risk)
        assertFalse(a.isReady)
    }

    @Test fun shortNapIsNotAFullNightRiskCategory() {
        val a = SleepHypopneaRiskEngine.assess(start, start + 1800L, end + 3600L,
            beats { 820 }, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE, a.risk)
    }

    @Test fun stableHighCoverageBeatIntervalsProduceLowPatternEstimate() {
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L,
            beats { 840 }, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.LOW, a.risk)
        assertTrue(a.isReady)
        assertTrue((a.cvhrPatternsPerHour ?: -1.0) < 5.0)
    }

    @Test fun recurringSixtySecondBeatIntervalDipsYieldHighPatternEstimate() {
        // Repeatable illustrative CVHR-like shape: 40s-wide interval dip each 60s.
        // This is not a medical severity or sensitivity/specificity test.
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L,
            beats { t ->
                val d = abs(t % 60 - 30)
                860 - (240.0 * max(0.0, 1.0 - d / 20.0)).toInt()
            }, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.HIGH, a.risk)
        assertTrue(a.isReady)
    }

    @Test fun singlePulseDipCannotSatisfyAutocorrelationRule() {
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L,
            beats { t ->
                val d = abs(t - 4000)
                860 - (240.0 * max(0.0, 1.0 - d / 20.0)).toInt()
            }, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.LOW, a.risk)
    }

    @Test fun insufficientCoverageDoesNotBecomeLow() {
        val truncated = beats { 840 }.filter { it.ts < start + 3600L }
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L,
            truncated, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE, a.risk)
    }

    @Test fun flaggedBeatsDoNotCreateRiskEvidence() {
        val invalid = beats { 840 }.map { it.copy(tsSuspect = 1) }
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L,
            invalid, emptyList())
        assertEquals(SleepHypopneaRiskEngine.Risk.UNAVAILABLE, a.risk)
    }

    @Test fun strongMotionSuppressesPulseDipPattern() {
        val motion = (0 until length.toInt() step 5).map {
            GravitySample("my-whoop", start + it, 0.0, 0.0, 1.0, dynAccel = 0.6)
        }
        val a = SleepHypopneaRiskEngine.assess(start, end, end + 3600L,
            beats { t ->
                val d = abs(t % 60 - 30)
                860 - (240.0 * max(0.0, 1.0 - d / 20.0)).toInt()
            }, emptyList(), motion = motion)
        assertEquals(SleepHypopneaRiskEngine.Risk.LOW, a.risk)
    }
}

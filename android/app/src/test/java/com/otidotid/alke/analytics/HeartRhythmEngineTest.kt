package com.otidotid.alke.analytics

import org.junit.Assert.*
import org.junit.Test
import com.otidotid.alke.data.RrInterval
import com.otidotid.alke.data.GravitySample

class HeartRhythmEngineTest {
    private val e = HeartRhythmEngine
    private val start = 1_800_000_000L
    private fun window(offset: Int, pattern: HeartRhythmEngine.Pattern, source: String = "a") =
        HeartRhythmEngine.Window(start+offset*300L,source,pattern,HeartRhythmEngine.Features(0.0,0.0,0.0))

    @Test fun aiCanDescribePartialMeasuredRhythmButNotInventMissingBeats() {
        val d = com.otidotid.alke.ui.HeartRhythmData
        val n = com.otidotid.alke.ui.HeartRhythmData.NormalizedEvidence.REGULAR
        val i = com.otidotid.alke.ui.HeartRhythmData.NormalizedEvidence.IRREGULAR
        val partial = HeartRhythmEngine.Summary(start,start+21600,listOf(window(0,HeartRhythmEngine.Pattern.LOW)))
        assertEquals("No Arrhythmia Detected",d.aiCategory(partial,n))
        assertEquals("Not Assessed",d.aiCategory(partial,i))
        val high = partial.copy(windows=listOf(window(0,HeartRhythmEngine.Pattern.HIGH)))
        assertEquals("Arrhythmia Risk",d.aiCategory(high,i))
        val pulse = partial.copy(windows=emptyList(),helioRecordedInput=true)
        assertEquals("Not Assessed",d.aiCategory(pulse,n))
        assertEquals("Not Assessed",d.aiCategory(pulse,i))
        assertEquals("No Data",d.aiCategory(pulse.copy(helioRecordedInput=false),n))
    }

    @Test fun helioPulseOnlyPreservesUnknownRiskAndSourceSpecificExplanation() {
        val trend = HeartRhythmEngine.PulseTrend(360,55.0,44.0,82.0)
        val pulseOnly = HeartRhythmEngine.Summary(start,start+21600,emptyList(),
            pulseTrend=trend,helioRecordedInput=true)
        assertEquals("Limited Assessment",pulseOnly.displayStatus)
        assertEquals("-",HeartRhythmEngine.Summary(start,start+21600,emptyList()).displayStatus)
        assertTrue(pulseOnly.hasRecordedInput)
        assertTrue(pulseOnly.helioLimitedRhythm)
        assertFalse(pulseOnly.copy(helioRecordedInput=false).helioLimitedRhythm)
        val full = pulseOnly.copy(windows=(0..71).map { window(it,HeartRhythmEngine.Pattern.LOW) })
        assertEquals("Normal",full.displayStatus)
        assertFalse(full.helioLimitedRhythm)
    }

    @Test fun missingAndBriefCoverageCannotBeReportedRegular() {
        assertEquals(HeartRhythmEngine.Status.INSUFFICIENT, HeartRhythmEngine.Summary(start,start+86400,emptyList()).status)
        assertEquals(HeartRhythmEngine.Status.INSUFFICIENT, HeartRhythmEngine.Summary(start,start+86400,listOf(window(0,HeartRhythmEngine.Pattern.LOW))).status)
        assertEquals(HeartRhythmEngine.Status.REGULAR,HeartRhythmEngine.Summary(start,start+86400,(0..5).map{window(it,HeartRhythmEngine.Pattern.LOW)}).status)
    }

    @Test fun partialWindowUsesActualDurationAndKeepsMotionGate() {
        val beats = (30..269).map { RrInterval("a",start+it,1000) }
        val motion = (30..269).map { GravitySample("a",start+it,0.0,0.0,1.0) }
        val w = e.evaluate(start,"a",beats,motion,true)!!
        assertEquals(240L,w.observedSeconds)
        assertEquals(4,HeartRhythmEngine.Summary(start,start+86400,listOf(w)).analyzedMinutes)
        assertNull(e.evaluate(start,"a",beats,motion.filterIndexed { i,_ -> i%60==0 },true))
        assertNull(e.evaluate(start,"a",beats.drop(1),motion,true))
    }

    @Test fun actualContactCanConfirmWearButConflictsAndResetCannot() {
        fun evidence(offset: Long, worn: Boolean?) = HeartRhythmEngine.WearEvidence(start+offset,worn)
        assertTrue(e.confirmedWear(start,start+300,listOf(evidence(-10,true))))
        assertFalse(e.confirmedWear(start,start+300,emptyList()))
        assertFalse(e.confirmedWear(start,start+300,listOf(evidence(-10,true),evidence(-10,false))))
        assertFalse(e.confirmedWear(start,start+300,listOf(evidence(-10,true),evidence(100,null))))
        assertTrue(e.confirmedWear(start,start+300,listOf(evidence(-30,false),evidence(-10,true))))
    }

    @Test fun unknownContactUsesRealSignalQualityRegardlessOfSource() {
        val beats = (0..299).map { RrInterval("a",start+it,1000) }
        val motion = (0..299).map { GravitySample("a",start+it,0.0,0.0,1.0) }
        assertNull(e.wearState(start,start+300,emptyList()))
        assertNotNull(e.evaluate(start,"arbitrary",beats,motion,null))
        assertNull(e.evaluate(start,"arbitrary",beats,emptyList(),null))
        val reset = listOf(HeartRhythmEngine.WearEvidence(start-20,true),HeartRhythmEngine.WearEvidence(start-10,null))
        assertNull(e.wearState(start,start+300,reset))
        assertNotNull(e.evaluate(start,"arbitrary",beats,motion,e.wearState(start,start+300,reset)))
        val off = listOf(HeartRhythmEngine.WearEvidence(start-20,false),HeartRhythmEngine.WearEvidence(start-10,null))
        assertEquals(false,e.wearState(start,start+300,off))
        assertNull(e.evaluate(start,"arbitrary",beats,motion,e.wearState(start,start+300,off)))
    }

    @Test fun aiNormalizationCannotUpgradeUnsupportedRhythmCategory() {
        val normal = HeartRhythmEngine.Summary(start,start+3600,
            (0..5).map { window(it,HeartRhythmEngine.Pattern.LOW) })
        val data = com.otidotid.alke.ui.HeartRhythmData
        val parsed = data.parseExplanation("EVIDENCE: REGULAR\nMeasured intervals were stable.")
        assertEquals(com.otidotid.alke.ui.HeartRhythmData.NormalizedEvidence.REGULAR,parsed?.normalized)
        assertEquals("Normal",data.finalCategory(normal,parsed?.normalized))
        assertEquals("Limited Assessment",data.finalCategory(normal.copy(to=start+3601),parsed?.normalized))
        assertEquals("Limited Assessment",data.finalCategory(normal,com.otidotid.alke.ui.HeartRhythmData.NormalizedEvidence.AF_LIKE))
        assertNull(data.parseExplanation("EVIDENCE: DIAGNOSIS\nInvalid"))
    }

    @Test fun completedSleepWindowMayCrossMidnight() {
        val zone = java.time.ZoneId.of("Asia/Jakarta")
        val onset = java.time.ZonedDateTime.of(2026,12,12,21,40,0,0,zone).toEpochSecond()
        val wake = java.time.ZonedDateTime.of(2026,12,13,4,43,0,0,zone).toEpochSecond()
        assertTrue(com.otidotid.alke.ui.HeartRhythmData.validSleepWindow(onset,wake))
        assertEquals(423L*60L,wake-onset)
        assertFalse(com.otidotid.alke.ui.HeartRhythmData.validSleepWindow(wake,onset))
        assertFalse(com.otidotid.alke.ui.HeartRhythmData.validSleepWindow(onset,onset+60L))
        val evidence = com.otidotid.alke.ui.HeartRhythmData.evidence(
            HeartRhythmEngine.Summary(onset,wake,emptyList()))
        assertTrue(evidence.contains("Completed main sleep session"))
        assertTrue(evidence.contains("50% is an assessment-completeness threshold only"))
        assertTrue(evidence.contains("partial measured windows may inform a limited screening interpretation"))
    }

    @Test fun rhythmHeadlineRequiresHalfOfRequestedObservation() {
        val windows = (0..5).map { window(it,HeartRhythmEngine.Pattern.LOW) }
        val half = HeartRhythmEngine.Summary(start,start+3600,windows)
        assertEquals(0.5,half.rhythmCoverage,0.0001)
        assertEquals("Normal",half.displayStatus)
        assertEquals("Limited Assessment",half.copy(to=start+3601).displayStatus)
    }

    @Test fun measuredPulseTrendDeduplicatesMinutesAndNeverClassifiesRhythm() {
        val samples = listOf(
            HeartRhythmEngine.PulseMinute(1,60.0,55.0,65.0),
            HeartRhythmEngine.PulseMinute(1,80.0,75.0,85.0),
            HeartRhythmEngine.PulseMinute(2,90.0,85.0,95.0),
            HeartRhythmEngine.PulseMinute(3,999.0,999.0,999.0))
        val trend = e.pulseTrend(samples)!!
        assertEquals(2,trend.minutes)
        assertEquals(80.0,trend.average,0.001)
        assertEquals(55.0,trend.minimum,0.001)
        assertEquals(95.0,trend.maximum,0.001)
        assertEquals(trend,e.pulseTrend(samples.reversed()))
        assertNull(e.pulseTrend(emptyList()))
        val summary = HeartRhythmEngine.Summary(start,start+86400,emptyList(),pulseTrend=trend)
        assertTrue(summary.hasRecordedInput)
        assertEquals(HeartRhythmEngine.Status.INSUFFICIENT,summary.status)
        assertEquals(0,summary.dashEligibleWindows)
        assertEquals("Limited Assessment",summary.displayStatus)
        assertEquals("Screening estimate",summary.displayDetail)
    }

    @Test fun realPulseWithoutBeatCoverageRemainsVisibleButNotRegular() {
        val pulse = HeartRhythmEngine.PulseObservation("Helio",400,42.0,120.0)
        val summary = HeartRhythmEngine.Summary(start,start+86400,emptyList(),pulseObservations=listOf(pulse))
        assertTrue(summary.hasRecordedInput)
        assertEquals(400,summary.pulseObservations.single().observedMinutes)
        assertEquals(HeartRhythmEngine.Status.INSUFFICIENT,summary.status)
    }

    @Test fun recurrenceRequiresAdjacentWindowsFromSameSource() {
        val high = HeartRhythmEngine.Pattern.HIGH
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,HeartRhythmEngine.Summary(start,start+86400,listOf(window(0,high),window(2,high))).status)
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,HeartRhythmEngine.Summary(start,start+86400,listOf(window(0,high),window(1,high,"b"))).status)
        assertEquals(HeartRhythmEngine.Status.IRREGULAR,HeartRhythmEngine.Summary(start,start+86400,listOf(window(0,high),window(1,high))).status)
    }

    @Test fun overlappingSourcesAreNotCountedTwiceAndDisagreementAbstains() {
        val result = e.resolve(listOf(window(0,HeartRhythmEngine.Pattern.LOW),window(0,HeartRhythmEngine.Pattern.HIGH,"b")))
        assertEquals(1,result.size)
        assertEquals(HeartRhythmEngine.Pattern.AMBIGUOUS,result.single().pattern)
    }

    @Test fun descriptiveFeaturesRejectShortAndOutOfRangeIntervals() {
        assertNull(e.features(List(99){1000}))
        assertNull(e.features(List(100){if(it==1) 100 else 1000}))
        val stable = e.features(List(300){1000})!!
        assertEquals(0.0,stable.nrmssd,1e-9)
        assertEquals(0.0,stable.entropy,1e-9)
    }

    @Test fun windowRejectsMissingWearAndMotionAndFlaggedIntervals() {
        val beats = (0..299).map { RrInterval("a",start+it,1000) }
        val motion = (0..299).map { GravitySample("a",start+it,0.0,0.0,1.0) }
        assertEquals(HeartRhythmEngine.Pattern.LOW,e.evaluate(start,"a",beats,motion,true)?.pattern)
        assertNull(e.evaluate(start,"a",beats,motion,false))
        assertNull(e.evaluate(start,"a",beats,emptyList(),true))
        assertNull(e.evaluate(start,"a",beats.map{it.copy(tsSuspect=1)},motion,true))
        assertNull(e.evaluate(start,"a",beats,motion.map{it.copy(dynAccel=0.5)},true))
    }
}

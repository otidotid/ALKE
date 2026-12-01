package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import org.junit.Assert.*
import org.junit.Test

class AdaptivePhysiologicalHrTest {
    private val now = 1_800_000_000L
    private val e = AdaptivePhysiologicalHr
    private fun samples(hr: Int) = (0L..39L).map { HrSample("test",it,hr) }
    private fun days(a: Int,b: Int) = listOf(AdaptivePhysiologicalHr.DayPeak("2026-01-01",a),AdaptivePhysiologicalHr.DayPeak("2026-01-02",b))

    @Test fun sustainedPeakRejectsSingleSpikeAndSparseData() {
        assertEquals(175,e.sustainedPeak(samples(175).map { if (it.ts == 12L) it.copy(bpm=230) else it }))
        assertNull(e.sustainedPeak(listOf(HrSample("test",0,220),HrSample("test",10,220),HrSample("test",20,220))))
        assertNull(e.sustainedPeak((0L..2L).map { HrSample("test",it,220) }))
    }

    @Test fun maxRequiresIndependentWorkoutDaysAndEasyTrainingCannotReduceMax() {
        val duplicate = e.calibrate(now,180,null,List(14){50},listOf(AdaptivePhysiologicalHr.DayPeak("a",199),AdaptivePhysiologicalHr.DayPeak("a",198)))
        assertNull(duplicate.maxHr)
        val confirmed = e.calibrate(now,180,null,List(14){50},days(195,192))
        assertEquals(192,confirmed.maxHr)
        assertTrue(confirmed.confirmed)
        val easy = e.calibrate(now+e.WEEK,180,confirmed,List(14){48},days(170,172))
        assertEquals(192,easy.maxHr)
        assertFalse(easy.confirmed)
        assertEquals("LOW",e.model(180,0,null,easy,now+e.WEEK).confidence)
    }

    @Test fun restingHrReductionChangesLowerZonesWithoutChangingMax() {
        val before=e.calibrate(now,180,null,List(14){65},days(182,180))
        val after=e.calibrate(now+e.WEEK,180,before,List(14){45},days(182,180))
        assertEquals(listOf(123,134,146,157,169),e.model(180,0,null,before,now).lower)
        val model=e.model(180,0,null,after,now+e.WEEK)
        assertEquals("HRR",model.method)
        assertEquals(listOf(113,126,140,153,167),model.lower)
        assertEquals(0,model.zones.zoneNumber(112.0))
        assertEquals(1,model.zones.zoneNumber(113.0))
        assertEquals(2,model.zones.zoneNumber(126.0))
    }

    @Test fun manualAndCustomPrecedenceAndMissingEvidence() {
        val fallback=e.model(180,0,null,null,now)
        assertEquals(listOf(90,108,126,144,162),fallback.lower)
        assertEquals("MAX_HR",fallback.method)
        assertEquals("LOW",fallback.confidence)
        val c=AdaptivePhysiologicalHr.Calibration(now,192,50,true)
        val manual=e.model(180,185,null,c,now)
        assertEquals(185,manual.maxHr)
        assertEquals("MANUAL",manual.maxSource)
        val custom=e.model(180,185,listOf(100,115,135,150,170),c,now)
        assertEquals("CUSTOM",custom.method)
        assertEquals(listOf(100,115,135,150,170),custom.lower)
        assertEquals("MAX_HR",e.model(180,0,null,c,now+22*e.DAY).method)
    }

    @Test fun overlapMissingTimeAndBelowZoneOneAreNotDoubleCounted() {
        assertEquals(listOf(AdaptivePhysiologicalHr.Span(0,100),AdaptivePhysiologicalHr.Span(120,130)),e.union(listOf(AdaptivePhysiologicalHr.Span(0,80),AdaptivePhysiologicalHr.Span(30,100),AdaptivePhysiologicalHr.Span(120,130))))
        val m=e.model(180,0,null,AdaptivePhysiologicalHr.Calibration(now,180,45,true),now)
        val data=listOf(HrSample("test",0,100),HrSample("test",5,126),
            HrSample("test",5,126),HrSample("test",10,140),HrSample("test",50,140),
            HrSample("test",55,160),HrSample("test",60,160))
        val counted=e.measuredSeconds(data,AdaptivePhysiologicalHr.Span(0,60),m)
        assertEquals(listOf(5L,0L,5L,5L,0L,0L),counted)
        assertEquals(15L,counted.sum())
    }
}

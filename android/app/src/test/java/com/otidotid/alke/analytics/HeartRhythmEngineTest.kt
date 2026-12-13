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

    @Test fun missingAndBriefCoverageCannotBeReportedRegular() {
        assertEquals(HeartRhythmEngine.Status.INSUFFICIENT, HeartRhythmEngine.Summary(start,start+86400,emptyList()).status)
        assertEquals(HeartRhythmEngine.Status.INSUFFICIENT, HeartRhythmEngine.Summary(start,start+86400,listOf(window(0,HeartRhythmEngine.Pattern.LOW))).status)
        assertEquals(HeartRhythmEngine.Status.REGULAR,HeartRhythmEngine.Summary(start,start+86400,(0..5).map{window(it,HeartRhythmEngine.Pattern.LOW)}).status)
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

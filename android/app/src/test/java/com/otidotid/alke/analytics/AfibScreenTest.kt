package com.otidotid.alke.analytics

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class AfibScreenTest {
    @Test fun regularIntervalsDoNotMatch() {
        val s = AfibScreen.statistics(List(128){1000})!!
        assertEquals(0.0,s.nrmssd,1e-9)
        assertEquals(0.0,s.entropy,1e-9)
        assertFalse(s.matches)
        assertFalse(AfibScreen.evaluate(List(300){1000})!!.matches)
    }
    @Test fun alternatingEctopyLikePatternDoesNotMatch() {
        val rr = List(300){if(it%2==0) 600 else 1400}
        assertFalse(AfibScreen.evaluate(rr)!!.matches)
    }
    @Test fun randomnessAndDispersionAreRequiredTogether() {
        val random = Random(17)
        val rr = List(512){random.nextInt(450,1450)}
        assertTrue(AfibScreen.evaluate(rr)!!.matches)
        assertNull(AfibScreen.evaluate(List(127){900}))
        assertNull(AfibScreen.evaluate(List(300){if(it==3) 20 else 900}))
    }
    @Test fun rdrCountsActualOrderedTransitionsAndRejectsRepetitivePatterns() {
        assertNull(AfibScreen.rdrOccupiedCells(List(128){900}))
        assertEquals(1,AfibScreen.rdrOccupiedCells(List(129){900}))
        assertEquals(2,AfibScreen.rdrOccupiedCells(List(129){if(it%2==0) 600 else 1200}))
        assertEquals(3,AfibScreen.rdrOccupiedCells(List(129){listOf(600,1200,900)[it%3]}))
        assertFalse(AfibScreen.evaluate(List(350){listOf(600,1200,900)[it%3]})!!.matches)
        val random = Random(31)
        val rr = List(512){random.nextInt(450,1450)}
        val e = AfibScreen.evaluate(rr, includeResearchComparator = true)!!
        assertTrue(e.rdrBlocks > 0)
        assertTrue(e.rdrComparatorMatches)
        assertEquals(0,AfibScreen.evaluate(rr)!!.rdrBlocks)
        assertFalse(AfibScreen.evaluate(List(128){900})!!.matches)
    }

    @Test fun experimentalDashEvidenceDoesNotPromoteUnvalidatedRhythmStatus() {
        val f = HeartRhythmEngine.Features(0.0,0.0,0.0)
        val evidence = AfibScreen.Evidence(2,2,2,2,0)
        val a = HeartRhythmEngine.Window(0,"a",HeartRhythmEngine.Pattern.HIGH,f,evidence)
        val b = HeartRhythmEngine.Window(300,"a",HeartRhythmEngine.Pattern.HIGH,f,evidence)
        val summary = HeartRhythmEngine.Summary(0,86400,listOf(a,b))
        assertEquals(2,summary.dashEligibleWindows)
        assertEquals(10,summary.dashMatchingMinutes)
        assertEquals(10,summary.longestDashMatchingMinutes)
        assertEquals(HeartRhythmEngine.Status.IRREGULAR,summary.status)
        val nonmatch = evidence.copy(rawMatches=0)
        val resolved = HeartRhythmEngine.resolve(listOf(a,a.copy(source="b",afEvidence=nonmatch)))
        assertNull(resolved.single().afEvidence)
        assertEquals(0,HeartRhythmEngine.Summary(0,86400,resolved).dashEligibleWindows)
    }

    @Test fun failedCandidateCannotPublishAfibOrAlterGenericRhythm() {
        val f = HeartRhythmEngine.Features(0.0,0.0,0.0)
        val p = HeartRhythmEngine.Pattern.AF_LIKE
        val w = HeartRhythmEngine.Window(0,"source-a",p,f)
        fun status(vararg windows: HeartRhythmEngine.Window) =
            HeartRhythmEngine.Summary(0,86400,windows.toList()).status
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,status(w))
        assertFalse(HeartRhythmEngine.AFIB_SCREEN_VALIDATED)
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,status(w,w.copy(start=300)))
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,status(w,w.copy(start=300,source="source-b")))
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,status(w,w.copy(start=600)))
        assertEquals(HeartRhythmEngine.Status.CANNOT_DETERMINE,status(w,w.copy(start=300,pattern=HeartRhythmEngine.Pattern.HIGH)))
        val resolved = HeartRhythmEngine.resolve(listOf(w,w.copy(source="source-b",pattern=HeartRhythmEngine.Pattern.LOW)))
        assertEquals(HeartRhythmEngine.Pattern.AMBIGUOUS,resolved.single().pattern)
    }
}

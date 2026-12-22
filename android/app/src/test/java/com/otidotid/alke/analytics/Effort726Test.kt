package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.ui.AlkeSynthesisAi
import org.junit.Assert.*
import org.junit.Test

class Effort726Test {
    private fun row(source: String, start: Long = 100, end: Long = 3700) =
        WorkoutRow("d", start, end, "RUNNING", source)
    private val hr = (100L until 3700L).map { HrSample("d", it, 100) }

    @Test fun recoveryIsNotTraining() {
        for (sport in listOf("Warm Bath", "Cold Bath", "SAUNA", "Meditation")) {
            assertTrue(EffortWindows.from(listOf(row("manual").copy(sport=sport))).isEmpty())
            assertTrue(EffortWindows.recorded(sport, 0, 3600).isEmpty())
        }
    }

    @Test fun realSessionsOnly() {
        for (source in listOf("manual","health-connect","cloud-ai-alke","auto-detected"))
            assertEquals(listOf(100L..3699L), EffortWindows.from(listOf(row(source))))
        for (source in listOf("cloud-ai-daily","unknown",""))
            assertTrue(EffortWindows.from(listOf(row(source))).isEmpty())
        assertTrue(EffortWindows.from(listOf(row("manual",500,500))).isEmpty())
    }

    @Test fun lateImportChangesBothDayAndCycleKey() {
        val windows = EffortWindows.from(listOf(row("health-connect")))
        val key = EffortWindows.key(windows)
        assertNotEquals(EffortWindows.key(emptyList()), key)
        assertNotEquals(key, EffortWindows.key(EffortWindows.slice(windows,101,3700)))
        assertEquals("", EffortWindows.key(EffortWindows.slice(windows,3700,4000)))
    }

    @Test fun crossingBoundarySplitExactlyOnce() {
        val spans = EffortWindows.from(listOf(row("manual", 10,25),row("cloud-ai-alke", 20,40),row("health-connect", 40,50)))
        assertEquals(listOf(10L..49L), spans)
        assertEquals(listOf(10L..29L), EffortWindows.slice(spans, 0,30))
        assertEquals(listOf(30L..49L), EffortWindows.slice(spans, 30,60))
    }

    @Test fun allPathsSameCurveAndNoOverlapBonus() {
        fun score(vararg rows: WorkoutRow) = StrainScorer.strain(hr,160.0,60.0,
            verifiedWorkoutWindows = EffortWindows.from(rows.toList()))!!
        assertEquals(0.0,score(),0.0)
        assertEquals(41.70,score(row("manual")),0.01)
        assertEquals(score(row("manual")),score(row("cloud-ai-alke"),row("health-connect")),0.0)
        assertEquals(score(row("health-connect")),score(row("manual"),row("manual")),0.0)
    }

    @Test fun sparseHrDoesNotExtendTheWorkout() {
        val one = listOf(HrSample("d", 100,100))
        val clipped = StrainScorer.edwardsWorkoutAwareTRIMP(one,60.0,100.0,listOf(2.0),
            listOf(true),endExclusive=longArrayOf(101))
        val second = StrainScorer.edwardsWorkoutAwareTRIMP(one,60.0,100.0,listOf(1.0/60),listOf(true))
        assertEquals(second,clipped,1e-9)
    }

    @Test fun banisterUnchanged() {
        val base = StrainScorer.strain(hr,160.0,60.0,StrainScorer.Method.BANISTER)
        assertEquals(base,StrainScorer.strain(hr,160.0,60.0,StrainScorer.Method.BANISTER,
            verifiedWorkoutWindows = EffortWindows.from(listOf(row("manual")))))
    }

    @Test fun focusKeepsCompleteActionBeyond280() {
        val text = "Your charge is on the higher side while effort remains moderate and rest is very good. " +
            "That suggests your body is in a fairly rested state but the overall daily load is a bit high, " +
            "which can keep the nervous system engaged. Try a short 10-minute calming activity—such as deep breathing."
        assertTrue(text.length>280)
        assertEquals(text, AlkeSynthesisAi.focusText(text))
        assertEquals("Rest is good.", AlkeSynthesisAi.focusText("Rest is good. Try deep brea"))
        assertEquals("", AlkeSynthesisAi.focusText("Try 1.5 minutes of brea"))
        assertEquals("Istirahat cukup. Coba bernapas perlahan!", AlkeSynthesisAi.focusText("Istirahat cukup. Coba bernapas perlahan!"))
    }
}

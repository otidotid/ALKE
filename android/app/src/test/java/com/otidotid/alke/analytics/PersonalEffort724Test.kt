package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.WorkoutRow
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PersonalEffort724Test {
    private val today = LocalDate.of(2026,12,21)
    private val row = WorkoutRow("strap",0L,3600L,"Strength","manual")
    private val samples = (0L until 3600L).map { HrSample("strap",it,110) }
    private val minutes = List(samples.size){1.0/60}
    private fun evidence(days: Int, peak: Int, hard: Boolean=true) =
        TrainingEvidence.Evidence(today.minusDays(days.toLong()),peak,hard)

    @Test fun sessionWeightsOnlyInsideExerciseAndNoDuplicateMinutes() {
        val spans = PersonalEffort.intervals(listOf(row,row.copy(startTs=600L),row.copy(source="health-connect")),0,3600)
        assertEquals(listOf(0L..3599L),spans)
        assertEquals(120.0,PersonalEffort.integrate(samples,minutes,52.0,181.0,spans),0.001)
        assertEquals(0.0,PersonalEffort.integrate(samples,minutes,52.0,181.0,emptyList()),0.001)
        assertEquals(60.0,PersonalEffort.integrate(samples,minutes,52.0,181.0,listOf(0L until 1800)),0.001)
    }
    @Test fun noCreditFromDurationOrInferredAndBathRecords() {
        assertTrue(PersonalEffort.intervals(listOf(row.copy(sport="Warm Bath"),row.copy(source="cloud-ai-alke")),0,3600).isEmpty())
        assertNull(StrainScorer.strain(emptyList(),training=listOf(0L until 3600)))
        assertNull(LiftMetrics.sessionLoad(null,3600))
        assertEquals(300.0,LiftMetrics.sessionLoad(5.0,3600)!!,0.01)
    }
    @Test fun noAgeFloorOnPersonalMaxOrManualOverride() {
        val cal = AdaptivePhysiologicalHr.Calibration(100L,175,52,true)
        assertEquals(175,AdaptivePhysiologicalHr.model(180,0,null,cal,100L).maxHr)
        assertEquals(188,AdaptivePhysiologicalHr.model(180,188,null,cal,100L).maxHr)
    }
    @Test fun olderThan250AndSameDayRepetition() {
        val data = List(300) { evidence(1,198) }
        assertNull(TrainingEvidence.review(today,180,null,data))
        assertEquals(185, TrainingEvidence.review(today,180,null,data+evidence(61,185)))
        assertNull(TrainingEvidence.review(today,180,null,data+evidence(91,185)))
    }
    @Test fun declineOnlyOnRepeatedHardDays() {
        val days = listOf(evidence(1,180),evidence(10,179),evidence(22,181))
        assertEquals(184,TrainingEvidence.review(today,180,185,days))
        assertEquals(185,TrainingEvidence.review(today,180,185,days.map { it.copy(hard=false) }))
        assertEquals(185,TrainingEvidence.review(today,180,185,days+evidence(12,185)))
        assertEquals(185,TrainingEvidence.review(today,180,185,days.take(2)))
    }
    @Test fun rejectsConflictsAndFlatlines() {
        val run = row.copy(sport="Running",source="health-connect",maxHr=185,avgHr=170)
        val hr = samples.map { it.copy(bpm=if(it.ts>3500) 185 else 170) }
        assertTrue(TrainingEvidence.screen(run,today,listOf(hr),185)!!.hard)
        assertNull(TrainingEvidence.screen(run,today,listOf(hr,hr.map { it.copy(bpm=it.bpm-30) }),185))
        assertNull(TrainingEvidence.screen(run,today,listOf(samples),185))
        assertNull(TrainingEvidence.screen(run.copy(maxHr=140),today,listOf(hr),185))
    }
    @Test fun historyExcludesTodayAndNeverZeroFills() {
        val history = (0..100).associate { today.minusDays(it.toLong()).toString() to 55.0 }
        val result = PersonalEffort.compare(today,30.0,history)
        assertEquals(90,result.count)
        assertEquals("Light so far",result.level)
        assertEquals(55.0,result.acute!!,0.001)
        assertNull(PersonalEffort.compare(today,30.0,history - today.minusDays(2).toString()).acute)
        assertNull(PersonalEffort.compare(today,30.0,emptyMap()).level)
    }
}

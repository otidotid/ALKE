package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.SleepSession
import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.ScoreInputProvenanceRow
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV4CandidateTest {
    private val anchor = LocalDate.parse("2026-12-05")
    private val zone = ZoneOffset.UTC
    private val daily = FitnessAgeV2Evidence.Daily(71,70,52.0,70,7.5,38,12000.0,70,45.0,0.9)
    private val v3base = FitnessAgeV2Candidate.Result(35.0,35.0,35.0,emptyList(),52.5,37.28,6,71,
        listOf(FitnessAgeV2Candidate.Contrast("sleep_policy",-0.3375),
            FitnessAgeV2Candidate.Contrast("hrv_policy",-0.5),
            FitnessAgeV2Candidate.Contrast("steps_policy",-0.6),
            FitnessAgeV2Candidate.Contrast("metabolic_policy",0.0)))
    private val dose = FitnessAgeV3Evidence.Dose(720.0,720.0,360.0,5.0)
    private fun v3(ai: Double? = null) = FitnessAgeV3Candidate.calculate(40.0,"male",v3base,dose,ai)!!
    private fun calc(timing: FitnessAgeV4Evidence.Timing?=null,lean: FitnessAgeV4Evidence.Lean?=null,
        activity: FitnessAgeV4Evidence.Activity?=null,ai: Double?=null) =
        FitnessAgeV4Candidate.calculate(40.0,v3(ai),daily,timing,lean,activity)
    @Test fun missingInputsAreNeutralAndCoreIsUnchanged() {
        val old=v3()
        val new=calc()
        assertEquals(old.estimatedAge,new.estimatedAge,1e-9)
        assertEquals(old.contrasts,new.contrasts)
        assertTrue(new.v4Scored.isEmpty())
    }
    @Test fun timingUsesMidnightSafeClockDistanceAndRequiresCoverage() {
        val rows=(0..13).map { i ->
            val wake=anchor.minusDays((13-i).toLong()).atStartOfDay(zone).toEpochSecond()+7*3600
            val onset=wake-7*3600+(if(i%2==0) -600 else 600)
            SleepSession("s",onset,wake)
        }
        val t=FitnessAgeV4Evidence.timing(rows,anchor,zone)!!
        assertEquals(14,t.nights)
        assertEquals(13,t.pairs)
        assertEquals(20.0,t.onsetShiftMinutes,1e-9)
        assertEquals(0.0,t.wakeShiftMinutes,1e-9)
        assertNull(FitnessAgeV4Evidence.timing(rows.take(13),anchor,zone))
        val good=calc(timing=FitnessAgeV4Evidence.Timing(14,13,0.0,0.0,1.0))
        val irregular=calc(timing=FitnessAgeV4Evidence.Timing(14,13,180.0,180.0,0.0))
        assertTrue(good.estimatedAge<irregular.estimatedAge)
        assertEquals(1,good.adjustments.count { it.key=="sleep_policy" })
    }
    @Test fun movementUsesDiminishingReturnsAndNeverStacksWithSteps() {
        val a=calc(activity=FitnessAgeV4Evidence.Activity(emptyList(),10,150.0))
        val b=calc(activity=FitnessAgeV4Evidence.Activity(emptyList(),10,300.0))
        val c=calc(activity=FitnessAgeV4Evidence.Activity(emptyList(),10,450.0))
        assertTrue(b.estimatedAge<a.estimatedAge)
        assertTrue(a.estimatedAge-b.estimatedAge>b.estimatedAge-c.estimatedAge)
        assertEquals(-0.64,a.adjustments.single { it.key=="steps_policy" }.years,1e-9)
        assertEquals(1,a.adjustments.count { it.key=="steps_policy" })
        assertEquals(v3().estimatedAge,calc(activity=FitnessAgeV4Evidence.Activity(emptyList(),3,null)).estimatedAge,1e-9)
    }
    @Test fun leanUsesValidatedSameDateValuesAndDoesNotDoubleCountAi() {
        fun lab(k:String,v:Double,d:String=anchor.toString()) =
            LabCalculationContract.Resolved("id",k,d,v,"unit",v,"unit","verified")
        val lean=FitnessAgeV4Evidence.lean(lab("weight",55.0),lab("height",175.0),lab("body_fat",22.0),"male",anchor)!!
        assertEquals(42.9,lean.fatFreeKg,1e-9)
        assertNull(FitnessAgeV4Evidence.lean(lab("weight",55.0),lab("height",175.0,"2026-12-04"),lab("body_fat",22.0),"male",anchor))
        val local=calc(lean=lean)
        assertTrue(local.estimatedAge>v3().estimatedAge)
        val ai=calc(lean=lean,ai=2.0)
        assertEquals(v3(2.0).estimatedAge,ai.estimatedAge,1e-9)
        assertFalse("lean" in ai.v4Scored)
    }
    @Test fun activityDoesNotInventAerobicLoadFromStrengthOrAverageHr() {
        val model=AdaptivePhysiologicalHr.Model(180,50,listOf(115,128,141,154,167),"HRR","MANUAL","MEDIAN_14D","MODERATE",0L)
        val start=anchor.minusDays(1).atStartOfDay(zone).toEpochSecond()
        fun row(sport:String) = WorkoutRow("s",start,start+600,sport,"manual",avgHr=160)
        val samples=(0..119).map { HrSample("s",start+it*5,160) }
        val run=FitnessAgeV4Evidence.session(row("Running"),samples,model,zone)!!
        assertTrue(run.vigorous>0)
        assertEquals(0L,FitnessAgeV4Evidence.session(row("Weight Training"),samples,model,zone)!!.vigorous)
        assertEquals(0L,FitnessAgeV4Evidence.session(row("Workout"),samples,model,zone)!!.vigorous)
        assertNull(FitnessAgeV4Evidence.session(row("Running"),emptyList(),model,zone))
        assertTrue(FitnessAgeV4Evidence.nonoverlapping(listOf(row("Running"),row("Walking"))).isEmpty())
        assertEquals(FitnessAgeV4Evidence.Kind.STRENGTH,FitnessAgeV4Evidence.kind("TraditionalStrengthTraining"))
        assertEquals(60.0,FitnessAgeV3Evidence.dose(listOf(row("Weight Training").copy(endTs=start+3600)),anchor.minusDays(7),anchor.minusDays(1),zone).strengthMinutesPerWeek!!,1e-9)
    }
    @Test fun publishedV4EvidenceMatchesScoreAndLostMeasuredTimingHolds() {
        val result=calc(timing=FitnessAgeV4Evidence.Timing(14,13,0.0,0.0,1.0))
        val row=MetricSeriesRow("s",anchor.toString(),"fitness_age",34.0)
        val trace=ScoreInputProvenanceRow("s",row.day,row.key,"s","legacy","legacy")
        val (rows,traces)=FitnessAgeV2WeeklyCandidate.publicationOrHold(listOf(row),listOf(trace),row.day,result)
        assertEquals(result.estimatedAge,rows.single().value,1e-9)
        val snapshot=FitnessAgeV4Snapshot.from(traces.single(),"s",row.day)!!
        assertTrue(snapshot.timingScored)
        assertNull(FitnessAgeV4Snapshot.from(traces.single(),"other",row.day))
        assertFalse(FitnessAgeV2WeeklyCandidate.retainsMeasuredFactors(traces.single(),calc()))
    }
}

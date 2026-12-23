package com.otidotid.alke.ingest

import com.otidotid.alke.analytics.WorkoutPaceVo2Engine
import com.otidotid.alke.data.WorkoutRow
import androidx.health.connect.client.records.ExerciseSessionRecord
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class HealthConnectDistanceTest {
    private fun r(s:String,a:Long,b:Long,m:Double)=HealthConnectDistance.Reading(s,a,b,m)
    @Test fun sourceAndOverlapsAreNotAddedTwice() {
        val data=listOf(r("zepp",1000,4600,10000.0),r("zepp",1000,4600,10000.0),
            r("zepp",1000,2800,5000.0),r("phone",1000,4600,12500.0))
        assertEquals(10000.0,HealthConnectDistance.resolve("zepp",1000,4600,data)!!,0.01)
        assertEquals(10000.0,HealthConnectDistance.resolve("zepp",1000,4600,data.reversed())!!,0.01)
    }
    @Test fun segmentSeriesAndUniqueRelay() {
        val data=listOf(r("relay",1000,2800,5000.0),r("relay",2800,4600,5000.0))
        assertEquals(10000.0,HealthConnectDistance.resolve("zepp",1000,4600,data)!!,0.01)
        assertNull(HealthConnectDistance.resolve("zepp",1000,4600,data+data.map{it.copy(source="phone")}))
        assertNull(HealthConnectDistance.resolve("zepp",1000,4600,listOf(r("phone",1000,1100,100.0))))
    }
    @Test fun noSourceDataOrUnrelatedDailyDistanceIsUnknown() {
        assertNull(HealthConnectDistance.resolve("zepp",1000,4600,emptyList()))
        assertNull(HealthConnectDistance.resolve("zepp",1000,4600,listOf(r("zepp",0,86400,17000.0))))
        assertNull(HealthConnectDistance.resolve("zepp",1000,4600,listOf(r("zepp",1000,4600,Double.NaN))))
    }
    @Test fun treadmillDistancePaceAndOutdoorCalibrationRemainSeparate() {
        assertEquals("Treadmill run",HealthConnectImporter.runningTypeName(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL))
        assertEquals("Running",HealthConnectImporter.runningTypeName(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING))
        val run=WorkoutRow("hc",1000,4600,"Treadmill run","health-connect",3600.0,avgHr=150,maxHr=175,distanceM=10000.0)
        assertEquals(360.0,WorkoutPaceVo2Engine.paceSecPerKm(run)!!,0.01)
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(run,50.0,190.0))
        assertNull(WorkoutPaceVo2Engine.paceSecPerKm(run.copy(distanceM=null)))
    }
    @Test fun exactLegacyTreadmillDoesNotBecomeDuplicate() {
        val old=WorkoutRow("health-connect",1000,4600,"Running","health-connect",3600.0,notes="Running",distanceM=null)
        val fresh=old.copy(sport="Treadmill run",distanceM=10000.0)
        val plan=HealthConnectWorkoutEnrichment.split(listOf(fresh),listOf(old),listOf("Running"))
        assertTrue(plan.additions.isEmpty())
        assertEquals(old,plan.changes.single().original)
        assertEquals("Treadmill run",plan.changes.single().incoming.sport)
        assertEquals(10000.0,plan.updates.single().distanceM!!,0.0)
        assertEquals(old.notes,plan.updates.single().notes)
    }
}

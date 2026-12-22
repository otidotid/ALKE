package com.otidotid.alke.analytics

import com.otidotid.alke.data.WorkoutRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Pace calibration must never alter a previously matching Nes/Uth number without credible GPS runs. */
class WorkoutPaceVo2EngineTest {
    private val baseStart = 1_792_000_000L

    private fun run(index: Int, withRoute: Boolean = true, avgHr: Int = 150): WorkoutRow {
        val points = (0..50).map { j ->
            RouteMath.LatLng(-6.20, 106.80 + j * 0.00056)
        }
        val start = baseStart + index * 86400L
        return WorkoutRow(
            deviceId = "my-whoop",
            startTs = start,
            endTs = start + 1320,
            durationS = 1320.0,
            sport = "Running",
            source = "manual",
            avgHr = avgHr,
            maxHr = 170,
            distanceM = RouteMath.totalMeters(points),
            routePolyline = if (withRoute) RouteMath.encode(points) else null,
        )
    }

    @Test fun averagePaceComesFromRecordedActiveDurationAndGPSDistance() {
        val r = run(0)
        val pace = WorkoutPaceVo2Engine.paceSecPerKm(r)
        assertNotNull(pace)
        assertEquals(1320.0 / (r.distanceM!! / 1000.0), pace!!, 1e-8)
    }

    @Test fun noPaceReturnsNoAdjustmentAndPreservesExistingBaseline() {
        assertNull(WorkoutPaceVo2Engine.estimate(
            emptyList(), 52.5, 60.0, 180.0, baseStart + 10 * 86400L
        ))
        assertNull(WorkoutPaceVo2Engine.estimate(
            (0..2).map { run(it, withRoute = false) },
            52.5, 60.0, 180.0, baseStart + 10 * 86400L
        ))
    }

    @Test fun oneOrTwoRunsAreNotEvidenceEnough() {
        assertNull(WorkoutPaceVo2Engine.estimate(
            listOf(run(0), run(1)), 52.5, 60.0, 180.0, baseStart + 10 * 86400L
        ))
    }

    @Test fun multipleQualifiedRunsApplyOnlySmallCorrectionToExistingEstimate() {
        val actual = WorkoutPaceVo2Engine.estimate(
            listOf(run(0), run(1), run(2), run(3)),
            baseline = 52.5,
            restingHr = 60.0,
            hrMax = 180.0,
            asOfEpochSeconds = baseStart + 5 * 86400L,
        )
        assertNotNull(actual)
        assertEquals(52.5, actual!!.baseline, 0.0)
        assertTrue(actual.runsUsed >= 3)
        assertTrue(abs(actual.value - 52.5) <= 0.500000001)
        assertTrue(actual.medianPaceSecPerKm in 200.0..700.0)
    }

    @Test fun implausibleHRAndFutureOrStaleSessionsDoNotCount() {
        val sessions = listOf(run(0), run(1), run(2))
        assertNull(WorkoutPaceVo2Engine.estimate(
            sessions, 52.5, 60.0, 180.0, baseStart + 1 * 86400L
        ))
        assertNull(WorkoutPaceVo2Engine.estimate(
            sessions, 52.5, 60.0, 180.0, baseStart + 80 * 86400L
        ))
        assertNull(WorkoutPaceVo2Engine.estimate(
            listOf(run(0, avgHr = 90), run(1, avgHr = 90), run(2, avgHr = 90)),
            52.5, 60.0, 180.0, baseStart + 5 * 86400L
        ))
    }

    @Test fun importedZeppHealthConnectDistanceAndHrQualifyWithoutRoute() {
        val imported = listOf(0, 1, 2).map {
            run(it, withRoute = false).copy(deviceId = "health-connect", source = "health-connect")
        }
        assertNotNull(WorkoutPaceVo2Engine.qualifiedRun(imported.first(), 60.0, 180.0))
        val est = WorkoutPaceVo2Engine.estimate(
            imported, 52.5, 60.0, 180.0, baseStart + 5 * 86400L,
        )
        assertNotNull(est)
        assertTrue(abs(est!!.value - 52.5) <= 0.500000001)
    }

    @Test fun otherImportSourcesAreNotRestrictedToZepp() {
        val apple = run(0, withRoute = false).copy(deviceId = "apple-health", source = "apple-health")
        assertNotNull(WorkoutPaceVo2Engine.qualifiedRun(apple, 60.0, 180.0))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(apple.copy(avgHr = null), 60.0, 180.0))
    }

    @Test fun untrustedManualDistanceCannotBeUsedAsGPSRunningEvidence() {
        val fake = run(0, withRoute = false)
        assertFalse(WorkoutPaceVo2Engine.qualifiedRun(fake, 60.0, 180.0) != null)
        val treadmill = run(1).copy(sport = "Treadmill run")
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(treadmill, 60.0, 180.0))
    }
    private fun gpsImport(i: Int): WorkoutRow {
        val route = RouteMath.encode((0..600).map { RouteMath.LatLng(-6.20,106.80 + it * 0.00015) })
        return run(i).copy(source = "health-connect", distanceM = null, routePolyline = route,
            durationS = 3600.0, endTs = baseStart + i * 86400L + 3600L)
    }

    @Test fun recordedRouteRecoversMissingDistanceWithoutMutatingWorkout() {
        val r = gpsImport(0)
        val e = WorkoutPaceVo2Engine.qualifiedRun(r, 60.0, 180.0)!!
        assertTrue(e.fromRoute)
        assertTrue(e.paceSecPerKm in 350.0..370.0)
        assertNull(r.distanceM)
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(routePolyline = null), 60.0, 180.0))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(routePolyline = run(0).routePolyline), 60.0, 180.0))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(avgHr = null), 60.0, 180.0))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(source = "manual"), 60.0, 180.0))
        val jump = r.routePolyline!! + RouteMath.encode(listOf(RouteMath.LatLng(0.0, 0.01)))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(routePolyline = jump), 60.0, 180.0))
    }

    @Test fun onlyIndependentDaysCountAndDuplicatesDoNotChangeResult() {
        val rows = (0..7).map { gpsImport(it) }
        fun estimate(rs: List<WorkoutRow>) = WorkoutPaceVo2Engine.estimate(rs,52.5,60.0,180.0,baseStart+8*86400L)
        assertNull(estimate(rows.take(2) + rows.first().copy(deviceId = "copy")))
        val e = estimate(rows)!!
        assertEquals(e, estimate(rows.reversed() + rows.map { it.copy(deviceId = "duplicate") }))
        assertEquals(8, e.gpsDistances)
        assertTrue(e.value in 51.0..51.99)
    }

    @Test fun stableRunsCanMoveBothWaysAndOutlierDoesNotControlEstimate() {
        val rows = (0..7).map { gpsImport(it) }
        fun estimate(rs: List<WorkoutRow>, base: Double) =
            WorkoutPaceVo2Engine.estimate(rs,base,60.0,180.0,baseStart+8*86400L)!!
        val median = estimate(rows,52.5).medianRunVo2max
        assertEquals(median,estimate(rows, median).value, 1e-9)
        assertTrue(estimate(rows,median-6).value > median - 5.5)
        assertEquals(7, estimate(rows.drop(1) + rows.first().copy(avgHr = 126),52.5).runsUsed)
    }

    @Test fun easyRunsRequireRouteAndEnoughDuration() {
        val r = gpsImport(0).copy(avgHr = 126)
        assertNotNull(WorkoutPaceVo2Engine.qualifiedRun(r,60.0,180.0))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(routePolyline=null,distanceM=10000.0),60.0,180.0))
        assertNull(WorkoutPaceVo2Engine.qualifiedRun(r.copy(avgHr=115),60.0,180.0))
    }
}

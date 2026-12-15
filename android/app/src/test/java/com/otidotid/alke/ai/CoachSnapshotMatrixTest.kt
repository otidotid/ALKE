package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.WorkoutRow
import java.time.ZonedDateTime
class CoachSnapshotMatrixTest {
    @Test fun deltaIncludesHistoricalCorrectionAndDeletion() {
        val old = mapOf("2026-01-01" to "old","2026-02-01" to "removed","2026-03-01" to "same")
        val new = mapOf("2026-01-01" to "new","2026-03-01" to "same","2026-04-01" to "added")
        val d = CoachSnapshotMatrix.diff(old,new)
        assertEquals(listOf("2026-04-01","2026-01-01"),d.updated)
        assertEquals(listOf("2026-02-01"),d.deleted)
        assertTrue(CoachSnapshotMatrix.diff(new,new).updated.isEmpty())
    }
    @Test fun snapshotPreservesUnknownDistanceAndDetectsUnroundedCorrection() {
        val now = ZonedDateTime.parse("2026-12-15T16:00:00+07:00")
        val t = now.minusHours(2).toEpochSecond()
        val daily = DailyMetric(deviceId="test",day="2026-12-15",avgHrv=51.01)
        val run = WorkoutRow(deviceId="test",startTs=t,endTs=t+3600,sport="Running",source="test",durationS=3600.0)
        val a = CoachSnapshotMatrix.make("scope",now,listOf(daily),listOf(run))
        val b = CoachSnapshotMatrix.make("scope",now,listOf(daily.copy(avgHrv=51.02)),listOf(run))
        assertNotEquals(a.days["2026-12-15"]?.hash,b.days["2026-12-15"]?.hash)
        assertTrue(a.overview.contains("km ?"))
        assertTrue(a.overview.contains("Running"))
        assertTrue(a.history.contains("2026-12"))
    }
}

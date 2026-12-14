package com.otidotid.alke.ingest

import com.otidotid.alke.analytics.WearAwareStepsSelection.Reading
import com.otidotid.alke.helio.HelioLab
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class HealthConnectStepsExportTest {
    private val zone = ZoneId.of("Asia/Jakarta")
    private val now = Instant.parse("2026-12-14T12:00:00Z")
    private val wearable = setOf("my-whoop",HelioLab.ID)
    private val computed = wearable.map { "$it-alke" }.toSet()

    private fun record(reading: Reading, day: String = "2026-12-14", time: Instant = now) =
        HealthConnectWriter.buildStepsRecord(day,reading,wearable,computed,time,zone)

    @Test fun localReadingsAreNotAddedTogether() {
        val r = record(Reading(4321,"WHOOP + Helio (est.)",true,wearVerified=true))!!
        assertEquals(4321L,r.count)
        assertEquals("alke-steps-2026-12-14",r.metadata.clientRecordId)
        assertEquals(Instant.parse("2026-12-13T17:00:00Z"),r.startTime)
        assertEquals(now,r.endTime)
    }

    @Test fun importsAndUnknownSourcesAreNeverEchoed() {
        for (source in listOf("health-connect","apple-health","activity-file","unknown")) {
            assertNull(record(Reading(4321,source,false)))
        }
    }

    @Test fun sourceRotationUpdatesOneDailyRecord() {
        val first = record(Reading(123,"my-whoop",false))!!
        val second = record(Reading(456,"Helio · partial",false,partial=true),time=now.plusSeconds(60))!!
        assertEquals(first.metadata.clientRecordId,second.metadata.clientRecordId)
        assertTrue(second.metadata.clientRecordVersion > first.metadata.clientRecordVersion)
        assertEquals(456L,second.count)
    }

    @Test fun localEstimateUsesExistingCount() {
        assertEquals(987L,record(Reading(987,"my-whoop-alke",true))!!.count)
        assertEquals(654L,record(Reading(654,"On-device · legacy estimate",true))!!.count)
    }

    @Test fun skipsInvalidAndFutureDaysAndZeroCounts() {
        assertNull(record(Reading(0,"my-whoop",false)))
        assertNull(record(Reading(-10,"my-whoop",false)))
        assertNull(record(Reading(1_000_001,"my-whoop",false)))
        assertNull(record(Reading(12,"my-whoop",false),"2026-12-15"))
        assertNull(record(Reading(12,"my-whoop",false),"bad-date"))
    }

    @Test fun historicalDayEndsAtLocalMidnight() {
        val r = record(Reading(200,"my-whoop",false),"2026-12-13")!!
        assertEquals(Instant.parse("2026-12-13T17:00:00Z"),r.endTime)
    }
}

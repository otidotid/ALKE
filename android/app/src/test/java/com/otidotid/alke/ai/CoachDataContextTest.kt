package com.otidotid.alke.ai

import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CoachDataContextTest {
    private val zone=ZoneId.of("Asia/Jakarta")
    private val now=ZonedDateTime.of(2026,12,7,21,37,0,0,zone)
    @Test fun englishEveningRangeUsesDeviceDateAndMeridiem() {
        val w=CoachDataContext.window("Can you see my HR around 7pm - 8pm?",now)
        assertTrue(w.explicit)
        assertEquals(LocalDate.of(2026,12,7),w.day)
        assertEquals(now.withHour(19).withMinute(0).toEpochSecond(),w.from)
        assertEquals(3600L,w.until-w.from)
        assertEquals(60L,CoachDataContext.bucketSeconds(w.until-w.from))
    }
    @Test fun yesterdayIndonesianAndExplicitDate() {
        val w=CoachDataContext.window("HR kemarin jam 19:00 sampai 20:00",now)
        assertEquals(now.minusDays(1).withHour(19).withMinute(0).toEpochSecond(),w.from)
        assertEquals(3600L,w.until-w.from)
        assertEquals(LocalDate.of(2026,12,3),CoachDataContext.window("HR 2026-12-03",now).day)
    }
    @Test fun recapStopsAtCurrentLocalTimeAndFutureIsNotEmptySensorEvidence() {
        val w=CoachDataContext.window("recap today",now)
        assertFalse(w.explicit)
        assertEquals(now.toEpochSecond(),w.until)
        assertEquals(now.toLocalDate().atStartOfDay(zone).toEpochSecond(),w.from)
        assertEquals(3600L,CoachDataContext.bucketSeconds(w.until-w.from))
        assertNotNull(CoachDataContext.window("HR at 11pm",now).issue)
        assertNotNull(CoachDataContext.window("HR 2026-12-08",now).issue)
    }
    @Test fun indonesianEveningAndFollowupStayInCorrectWindow() {
        val w=CoachDataContext.window("HR jam 7-8 malam",now)
        assertEquals(now.withHour(19).withMinute(0).toEpochSecond(),w.from)
        val follow=CoachDataContext.queryForRetrieval("what about stress?", "HR around 7pm - 8pm",now)
        assertEquals(w.from,CoachDataContext.window(follow,now).from)
        assertNotNull(CoachDataContext.window("HR between 7-8",now).issue)
        assertFalse(CoachDataContext.window("zone 2-3",now).explicit)
    }
    @Test fun midnightCrossingAndBoundedMultiDay() {
        val w=CoachDataContext.window("HR yesterday 11pm - 1am",now)
        assertEquals(7200L,w.until-w.from)
        assertEquals(7,CoachDataContext.window("review last 7 days",now).days)
    }
}

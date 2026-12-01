package com.otidotid.alke.ui

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainSessionHistoryPolicyTest {
    private val day = LocalDate.of(2026, 12, 1)
    private val zone = ZoneId.of("Asia/Jakarta")

    @Test fun todayAndDayFourteenAreVisibleButOlderAndFutureAreNot() {
        fun ts(offset: Long) = day.plusDays(offset).atStartOfDay(zone).toEpochSecond()
        assertTrue(isTrainSessionVisible(ts(0), day, zone))
        assertTrue(isTrainSessionVisible(ts(-14), day, zone))
        assertFalse(isTrainSessionVisible(ts(-15), day, zone))
        assertFalse(isTrainSessionVisible(ts(-21), day, zone))
        assertFalse(isTrainSessionVisible(ts(-22), day, zone))
        assertFalse(isTrainSessionVisible(ts(1), day, zone))
    }

    @Test fun boundaryUsesLocalMidnightAndRollsWithCalendarDay() {
        val boundary = day.minusDays(14).atStartOfDay(zone).toEpochSecond()
        assertFalse(isTrainSessionVisible(boundary - 1, day, zone))
        assertTrue(isTrainSessionVisible(boundary, day, zone))
        assertFalse(isTrainSessionVisible(boundary, day.plusDays(1), zone))
    }
}

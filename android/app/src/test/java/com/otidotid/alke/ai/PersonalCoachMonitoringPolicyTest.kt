package com.otidotid.alke.ai

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PersonalCoachMonitoringPolicyTest {
    private val today = LocalDate.of(2026, 12, 15)
    @Test fun reservesOnlyOncePerDayAndDoesNotRepeatAfterClockRollback() {
        assertTrue(PersonalCoachMonitoringPolicy.due(today, null))
        assertTrue(PersonalCoachMonitoringPolicy.due(today, "2026-12-14"))
        assertFalse(PersonalCoachMonitoringPolicy.due(today, "2026-12-15"))
        assertFalse(PersonalCoachMonitoringPolicy.due(today, "2026-12-16"))
    }
    @Test fun weeklyReviewAfterSevenCalendarDays() {
        assertTrue(PersonalCoachMonitoringPolicy.weeklyDue(today, null))
        assertFalse(PersonalCoachMonitoringPolicy.weeklyDue(today, "2026-12-09"))
        assertTrue(PersonalCoachMonitoringPolicy.weeklyDue(today, "2026-12-08"))
    }
}

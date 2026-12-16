package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime
class CoachActionEngineTest {
    @Test fun routesExplicitCommands() {
        assertEquals(CoachActionEngine.Intent.Food,CoachActionEngine.route("masukin ke alke utk log calories","Tadi makan 500 gram roti"))
        assertEquals(CoachActionEngine.Intent.ResolveCondition,CoachActionEngine.route("Saya sudah sembuh"))
        assertEquals(CoachActionEngine.Intent.Chat,CoachActionEngine.route("Kalau saya sudah sembuh bagaimana?"))
        assertTrue(CoachActionEngine.route("Remind saya lari jam 12 siang") is CoachActionEngine.Intent.Reminder)
    }
    @Test fun foodTimeAndMove() {
        val now=ZonedDateTime.parse("2026-12-16T10:00:00+07:00")
        assertEquals(now.withHour(7).withMinute(30).toEpochSecond(),CoachFoodTime.resolve("makan jam 07:30",now))
        assertNull(CoachFoodTime.resolve("makan jam 12 siang",now))
        assertNull(CoachFoodTime.resolve("makan jam 7",now))
        val action=TrainingReminderCommand.parse("ubah reminder lari ke jam 12 siang",now)
        assertTrue(action is TrainingReminderCommand.Action.Reschedule)
        assertEquals(720,(action as TrainingReminderCommand.Action.Reschedule).replacement.minute)
    }
}

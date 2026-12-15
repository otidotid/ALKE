package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime
class TrainingReminderCommandTest {
    @Test fun dailyAndCancellation() {
        assertEquals(TrainingReminderCommand.Action.Daily(240), TrainingReminderCommand.parse("Bisa ga remind training block saya jam 4 pagi ya"))
        assertEquals(TrainingReminderCommand.Action.Daily(1050), TrainingReminderCommand.parse("Remind training block setiap hari jam 17:30"))
        assertEquals(TrainingReminderCommand.Action.Stop, TrainingReminderCommand.parse("Stop reminder training block"))
        assertNull(TrainingReminderCommand.parse("Read my training block"))
        assertEquals(TrainingReminderCommand.Action.NeedTime, TrainingReminderCommand.parse("Remind training block jam 4"))
    }
    @Test fun nextLocalDay() {
        val now = ZonedDateTime.parse("2026-12-15T17:00:00+07:00")
        assertEquals("2026-12-16T04:00+07:00", TrainingBlockReminder.next(now,240).toString())
    }
}

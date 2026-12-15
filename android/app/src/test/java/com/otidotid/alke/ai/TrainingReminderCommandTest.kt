package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime
import java.time.LocalDate
class TrainingReminderCommandTest {
    private val now=ZonedDateTime.parse("2026-12-15T09:00:00+07:00")
    private fun parse(s:String)=TrainingReminderCommand.parse(s,now)
    @Test fun generalOnceAndRecurring() {
        val run=parse("Remind saya lari jam 12 siang nanti ya") as TrainingReminderCommand.Action.Create
        assertEquals("lari",run.title)
        assertEquals(720,run.minute)
        assertEquals(LocalDate.parse("2026-12-15"),run.date)
        assertEquals(0,run.repeatDay)
        val daily=parse("Remind training block setiap hari jam 4 pagi") as TrainingReminderCommand.Action.Create
        assertEquals(240,daily.minute); assertEquals(8,daily.repeatDay)
        val tomorrow=parse("Ingatkan saya minum air besok jam 17:30") as TrainingReminderCommand.Action.Create
        assertEquals("minum air",tomorrow.title)
        assertEquals(LocalDate.parse("2026-12-16"),tomorrow.date)
        val weekly=parse("Remind saya yoga setiap Senin jam 06:00") as TrainingReminderCommand.Action.Create
        assertEquals(1,weekly.repeatDay)
        val relative=parse("Remind saya stretching 30 menit lagi") as TrainingReminderCommand.Action.Create
        assertEquals(30L,relative.relativeMinutes)
    }
    @Test fun clarifyAndCancel() {
        assertEquals(TrainingReminderCommand.Action.Stop("lari"),parse("Stop reminder lari"))
        assertEquals(TrainingReminderCommand.Action.Stop(null),parse("Hapus reminder semua"))
        assertEquals(TrainingReminderCommand.Action.ListAll,parse("List reminder"))
        assertNull(parse("Read my training block"))
        assertTrue(parse("Remind saya lari jam 4") is TrainingReminderCommand.Action.NeedTime)
        assertTrue(parse("Remind saya lari hari ini jam 06:00") is TrainingReminderCommand.Action.NeedTime)
        assertNull(parse("Contoh remind saya lari jam 12 siang"))
    }
    @Test fun nextLocalDay() {
        val evening=ZonedDateTime.parse("2026-12-15T17:00:00+07:00")
        assertEquals("2026-12-16T04:00+07:00",TrainingBlockReminder.next(evening,240).toString())
    }
}

package com.otidotid.alke.notif

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import com.otidotid.alke.widget.WidgetNavigation

class SmartReminderPolicyTest {
    @Test fun fixedScheduleAndLateWakeWindow() {
        assertEquals(listOf(420, 540, 780, 900, 960, 1200), SmartReminderPolicy.slots.map { it.minute })
        assertTrue(SmartReminderPolicy.due(LocalTime.of(6, 59)).isEmpty())
        assertEquals(SmartReminderPolicy.Kind.HYDRATION, SmartReminderPolicy.due(LocalTime.of(7, 20)).single().kind)
        assertTrue(SmartReminderPolicy.due(LocalTime.of(8, 0)).isEmpty())
        assertEquals(SmartReminderPolicy.Kind.FOOD, SmartReminderPolicy.due(LocalTime.of(16, 10)).single().kind)
    }
    @Test fun suppressionUsesExistingDataAndInterval() {
        assertTrue(SmartReminderPolicy.hydrationLogged(250.0, null))
        assertFalse(SmartReminderPolicy.hydrationLogged(250.0, 250.0))
        assertTrue(SmartReminderPolicy.hydrationLogged(500.0, 250.0))
        assertFalse(SmartReminderPolicy.foodLogged(listOf(89L, 201L), 90L, 200L))
        assertTrue(SmartReminderPolicy.foodLogged(listOf(90L), 90L, 200L))
    }
    @Test fun snoozeCannotCrossDayOrNextSlot() {
        val day = LocalDate.of(2026, 12, 1)
        val slot = SmartReminderPolicy.slots.first { it.minute == 780 }
        assertTrue(SmartReminderPolicy.snoozeValid(slot, day, day, LocalTime.of(13, 30)))
        assertFalse(SmartReminderPolicy.snoozeValid(slot, day, day, LocalTime.of(15, 0)))
        assertFalse(SmartReminderPolicy.snoozeValid(slot, day, day.plusDays(1), LocalTime.of(13, 30)))
    }
    @Test fun entryRoutesAreAllowlisted() {
        assertEquals("hydration", WidgetNavigation.routeForAction(WidgetNavigation.ACTION_HYDRATION))
        assertEquals(WidgetNavigation.ROUTE_FOOD_LOG, WidgetNavigation.routeForAction(WidgetNavigation.ACTION_FOOD))
        assertEquals(WidgetNavigation.ROUTE_JOURNAL_LOG, WidgetNavigation.routeForAction(WidgetNavigation.ACTION_JOURNAL))
        assertNull(WidgetNavigation.routeForAction("arbitrary"))
    }
}

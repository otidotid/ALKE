package com.otidotid.alke.notif

import java.time.LocalDate
import java.time.LocalTime

internal object SmartReminderPolicy {
    enum class Kind { HYDRATION, FOOD, JOURNAL }
    data class Slot(val kind: Kind, val minute: Int, val previousMinute: Int)
    val slots = listOf(
        Slot(Kind.HYDRATION, 7 * 60, 0),
        Slot(Kind.FOOD, 9 * 60, 0),
        Slot(Kind.HYDRATION, 13 * 60, 7 * 60),
        Slot(Kind.HYDRATION, 15 * 60, 13 * 60),
        Slot(Kind.FOOD, 16 * 60, 9 * 60),
        Slot(Kind.JOURNAL, 20 * 60, 0),
    )
    const val WINDOW_MINUTES = 60
    fun due(time: LocalTime): List<Slot> {
        val minute = time.hour * 60 + time.minute
        return slots.filter { minute >= it.minute && minute < it.minute + WINDOW_MINUTES }
    }
    fun key(day: LocalDate, slot: Slot) = "$day:${slot.kind.name}:${slot.minute}"
    fun hydrationLogged(total: Double, previousTotal: Double?): Boolean =
        total.isFinite() && total > (previousTotal ?: 0.0)
    fun foodLogged(consumedTimes: List<Long>, from: Long, now: Long): Boolean =
        consumedTimes.any { it >= from && it <= now }
    fun snoozeValid(slot: Slot, scheduledDay: LocalDate, day: LocalDate, time: LocalTime): Boolean {
        val minute = time.hour * 60 + time.minute
        val next = slots.firstOrNull { it.kind == slot.kind && it.minute > slot.minute }?.minute ?: 24 * 60
        return scheduledDay == day && minute >= slot.minute && minute < minOf(next, slot.minute + 120)
    }
}

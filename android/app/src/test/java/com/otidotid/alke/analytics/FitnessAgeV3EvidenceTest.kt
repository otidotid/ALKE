package com.otidotid.alke.analytics

import com.otidotid.alke.data.WorkoutRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV3EvidenceTest {
    private val start = LocalDate.parse("2026-11-28")
    private val end = start.plusDays(6)
    private val zone = ZoneId.of("Asia/Jakarta")

    @Test fun highVolumeAthleteDoesNotNeedMoreVolumeForScore() {
        val rows = (0L..5L).flatMap { offset ->
            val ts = start.plusDays(offset).atStartOfDay(zone).toEpochSecond()
            listOf(WorkoutRow("a", ts + 21600, ts + 28800, "Running", "health-connect"),
                WorkoutRow("a", ts + 57600, ts + 61200, "Strength", "health-connect"))
        }
        val duplicate = rows.map { it.copy(deviceId = "b") }
        val dose = FitnessAgeV3Evidence.dose(rows + duplicate, start, end, zone)
        assertEquals(720.0, dose.runningMinutesPerWeek!!, 0.001)
        assertEquals(360.0, dose.strengthMinutesPerWeek!!, 0.001)
        assertTrue(dose.prioritizeRecovery)
    }

    @Test fun genericOrMissingWorkoutIsNotInactivityOrVerifiedStrength() {
        val ts = start.atStartOfDay(zone).toEpochSecond()
        val row = WorkoutRow("a", ts + 3600, ts + 7200, "Workout", "manual")
        val d = FitnessAgeV3Evidence.dose(listOf(row), start, end, zone)
        assertNull(d.strengthMinutesPerWeek)
        assertNull(d.aerobicMinutesPerWeek)
        assertFalse(d.prioritizeRecovery)
    }

    @Test fun strongCardioEstimateIsReportedAtReferenceBoundaryNotExtrapolated() {
        val younger = FitnessAgeV3Evidence.cardioReference(52.5, "male")!!
        val middle = FitnessAgeV3Evidence.cardioReference(37.28, "male")!!
        assertTrue(younger.atReferenceBoundary)
        assertEquals(24.5, younger.ageMidpoint, 0.001)
        assertEquals(40.0, middle.ageMidpoint, 0.001)
        assertFalse(middle.atReferenceBoundary)
        assertNull(FitnessAgeV3Evidence.cardioReference(Double.NaN, "male"))
    }
}

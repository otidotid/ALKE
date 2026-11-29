package com.otidotid.alke.analytics

import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.data.SleepSession
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV2EvidenceTest {
    private val m = FitnessAgeV2Evidence
    private val day = LocalDate.parse("2026-11-28")
    @Test fun missingDaysNotZeroAndFutureExcluded() {
        val d = m.daily(listOf(
            DailyMetric("a", day.toString(), restingHr = 48, steps = 9000),
            DailyMetric("a", day.minusDays(1).toString(), totalSleepMin = 480.0),
            DailyMetric("a", day.plusDays(1).toString(), steps = 1),
            DailyMetric("a", day.minusDays(90).toString(), steps = 1)
        ), day)
        assertEquals(2, d.observedDays)
        assertEquals(1, d.stepDays)
        assertEquals(9000.0, d.meanSteps!!, 0.001)
        assertEquals(8.0, d.meanSleepHours!!, 0.001)
        assertEquals(48.0, d.medianRhr!!, 0.001)
        assertNull(m.daily(emptyList(), day).meanSteps)
    }
    @Test fun overlapNotDoubleCounted() {
        val b = FitnessAgeV2Evidence.Span(100, 200)
        val a = WorkoutRow("a", 90, 160, "Strength", "manual")
        val duplicate = WorkoutRow("b", 120, 210, "Strength training", "health-connect")
        assertEquals(100L, m.strengthSeconds(listOf(a, duplicate), b)!!)
        assertNull(m.strengthSeconds(listOf(a.copy(sport = "Running")), b))
    }
    @Test fun measuredHrDoesNotFillGapsOrCountOverlaps() {
        val b = FitnessAgeV2Evidence.Span(100, 200)
        val workout = WorkoutRow("a", 100, 200, "Running", "manual")
        val rows = listOf(HrSample("a", 100, 120), HrSample("a", 104, 170),
            HrSample("a", 108, 170), HrSample("a", 190, 170))
        val result = m.hrExposure(rows, listOf(workout, workout.copy(deviceId = "b")), b, 60.0, 200.0)!!
        assertEquals(8L, result.observedSeconds)
        assertEquals(4L, result.lowToModerateSeconds)
        assertEquals(4L, result.vigorousSeconds)
        assertNull(m.hrExposure(emptyList(), listOf(workout), b, 60.0, 200.0))
    }
    @Test fun clockMidnightWrapDoesNotMakeRegularSleepIrregular() {
        val zone = ZoneId.of("UTC")
        val starts = (0L..2L).map { offset ->
            day.minusDays(offset).atStartOfDay(zone).toEpochSecond() + if (offset == 1L) 60 else -60
        }
        val nights = starts.map { SleepSession("a", it, it + 8 * 3600) }
        val result = m.timing(nights, day, zone)!!
        assertTrue(result.onsetConcentration > 0.99)
        assertTrue(result.wakeConcentration > 0.99)
    }
    @Test fun bodyCompositionDoesNotConfuseFatWithLeanMass() {
        val c = m.composition(80.0, 175.0, 15.0)!!
        assertEquals(68.0, c.leanKg, 0.001)
        assertEquals(12.0, c.fatKg, 0.001)
        assertNull(m.composition(80.0, 175.0, Double.NaN))
    }

    @Test fun strengthFrequencyIsNotInflatedByDuplicateSessions() {
        val zone = ZoneId.of("UTC")
        val first = FitnessAgeV2Research.window(day).from
        val workouts = (0L..25L).map { i ->
            val ts = first.plusDays(i * 3).atStartOfDay(zone).toEpochSecond() + 3600
            WorkoutRow("a", ts, ts + 1800, "Strength", "manual")
        }
        val duplicates = workouts.map { it.copy(deviceId = "b") }
        assertEquals(26, m.strengthDays(workouts + duplicates, day, zone))
        assertEquals(true, m.strengthGuidelineEvidence(workouts + duplicates, day, zone))
        assertNull(m.strengthGuidelineEvidence(workouts.take(25), day, zone))
        assertNull(m.strengthGuidelineEvidence(emptyList(), day, zone))
        val future = workouts.first().copy(startTs = m.bounds(day, zone).end,
            endTs = m.bounds(day, zone).end + 1800)
        assertEquals(26, m.strengthDays(workouts + future, day, zone))
    }
    @Test fun guidelineIntensitySeparatesLightModerateAndVigorous() {
        val b = FitnessAgeV2Evidence.Span(100, 120)
        val workout = WorkoutRow("a", 100, 120, "Running", "manual")
        val rows = listOf(HrSample("a", 100, 99), HrSample("a", 104, 100),
            HrSample("a", 108, 119), HrSample("a", 112, 120),
            HrSample("a", 116, 140))
        val result = m.hrExposure(rows, listOf(workout, workout.copy(deviceId = "b")),
            b, 60.0, 160.0)!!
        assertEquals(16L, result.observedSeconds)
        assertEquals(8L, result.moderateGuidelineSeconds)
        assertEquals(4L, result.vigorousGuidelineSeconds)
        assertNull(m.aerobicGuidelineEvidence(result))
    }

    @Test fun aerobicEvidenceRequiresPositiveNinetyDayLowerBound() {
        val target = (150L * 60 * 90 + 6) / 7
        fun exposure(moderate: Long, vigorous: Long) =
            FitnessAgeV2Evidence.ZoneExposure(moderate + vigorous, 0, 0, moderate, vigorous)
        assertEquals(true, m.aerobicGuidelineEvidence(exposure(target, 0)))
        assertNull(m.aerobicGuidelineEvidence(exposure(target - 1, 0)))
        assertEquals(true, m.aerobicGuidelineEvidence(exposure(0, (target + 1) / 2)))
        assertEquals(true, m.aerobicGuidelineEvidence(exposure(target - 200, 100)))
        assertNull(m.aerobicGuidelineEvidence(null))
        assertNull(m.aerobicGuidelineEvidence(exposure(0, 0)))
        assertNull(m.aerobicGuidelineEvidence(
            FitnessAgeV2Evidence.ZoneExposure(100, 0, 0, 100, 100)))
    }
}

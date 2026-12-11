package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import org.junit.Assert.*
import org.junit.Test

class WearableScoringInputTest {
    @Test fun priorDayHrCannotOwnAnotherDeviceNight() {
        assertEquals("secondary", WearableScoringInput.chooseNightOwner("primary", "secondary", true, 0, 3))
        assertEquals("secondary", WearableScoringInput.chooseNightOwner("primary", "secondary", true, 1, 3))
        assertEquals("primary", WearableScoringInput.chooseNightOwner("primary", "secondary", true, 3, 3))
        assertEquals("primary", WearableScoringInput.chooseNightOwner("primary", "secondary", false, 0, 3))
        assertEquals("primary", WearableScoringInput.chooseNightOwner("primary", "secondary", true, 0, 1))
    }
    @Test fun alternatingWearablesFillUncoveredMinutesWithoutOverlap() {
        val primary = listOf(HrSample("a", 60L, 60), HrSample("a", 62L, 61), HrSample("a", 180L, 80))
        val secondary = listOf(HrSample("b", 61L, 65), HrSample("b", 120L, 70), HrSample("b", 121L, 72), HrSample("b", 181L, 79), HrSample("b", 240L, 75))
        assertEquals(listOf(60L, 62L, 120L, 121L, 180L, 240L),
            WearableScoringInput.mergeHr(listOf(primary, secondary)).map { it.ts })
        assertEquals(primary, WearableScoringInput.mergeHr(listOf(primary)))
        assertEquals(secondary, WearableScoringInput.mergeHr(listOf(emptyList(), secondary)))
    }
}

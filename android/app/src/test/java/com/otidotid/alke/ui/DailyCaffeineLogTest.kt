package com.otidotid.alke.ui

import org.junit.Assert.*
import org.junit.Test

class DailyCaffeineLogTest {
    @Test fun dailyVolumeRequiresTimeExceptExplicitZero() {
        assertTrue(validDailyCaffeineLog("2026-12-02", 300, 870))
        assertTrue(validDailyCaffeineLog("2026-12-02", 0, null))
        assertFalse(validDailyCaffeineLog("2026-12-02", 300, null))
        assertFalse(validDailyCaffeineLog("2026-12-02", 0, 870))
        assertFalse(validDailyCaffeineLog("2026-12-02", -1, 870))
        assertFalse(validDailyCaffeineLog("2026-12-02", 200, 1440))
        assertFalse(validDailyCaffeineLog("not-a-date", 200, 0))
        assertEquals("14:30", dailyCaffeineClock(870))
    }
}

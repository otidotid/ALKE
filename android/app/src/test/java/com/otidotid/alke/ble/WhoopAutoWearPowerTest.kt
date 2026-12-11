package com.otidotid.alke.ble

import org.junit.Assert.*
import org.junit.Test

class WhoopAutoWearPowerTest {
    @Test fun liveEventsOnly() {
        assertEquals(false, WhoopAutoWearPower.liveWearEvent("WRIST_OFF(10)", false))
        assertEquals(true, WhoopAutoWearPower.liveWearEvent("WRIST_ON(9)", false))
        assertNull(WhoopAutoWearPower.liveWearEvent("WRIST_OFF(10)", true))
        assertNull(WhoopAutoWearPower.liveWearEvent("WRIST_ON(9)", true))
        assertNull(WhoopAutoWearPower.liveWearEvent("BATTERY_LEVEL", false))
    }
    @Test fun removalRequiresConnectedBondedAndConfirmedState() {
        assertTrue(WhoopAutoWearPower.canSave(true, true, true))
        assertFalse(WhoopAutoWearPower.canSave(false, true, true))
        assertFalse(WhoopAutoWearPower.canSave(true, false, true))
        assertFalse(WhoopAutoWearPower.canSave(true, true, false))
    }
    @Test fun savingIsReversibleAndPreservesManualPreference() {
        assertTrue(WhoopAutoWearPower.hourlyRefresh(false, true))
        assertFalse(WhoopAutoWearPower.hourlyRefresh(false, false))
        assertTrue(WhoopAutoWearPower.hourlyRefresh(true, false))
        assertFalse(WhoopAutoWearPower.backgroundCapture(true, true))
        assertTrue(WhoopAutoWearPower.backgroundCapture(true, false))
        assertFalse(WhoopAutoWearPower.backgroundCapture(false, false))
    }
    @Test fun disconnectedStateDoesNotCarryAutoSaving() {
        val live = LiveState(connected = true, bonded = true, autoWearPowerSaving = true)
        assertFalse(WhoopBleClient.disconnectedLiveState(live).autoWearPowerSaving)
        assertFalse(WhoopBleClient.releasedLiveState(live).autoWearPowerSaving)
    }
}

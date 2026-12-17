package com.otidotid.alke.helio

import com.otidotid.alke.ble.LiveState
import com.otidotid.alke.helio.StrapHaptics.Target
import org.junit.Assert.*
import org.junit.Test
import org.openstrap.protocol.services.MotorVibrate

class StrapHapticsTest {
    private val now = 60000L
    private val whoop = LiveState(connected = true, bonded = true, worn = true,
        heartRate = 70, heartRateAtElapsedMs = now)
    private val helio = whoop.copy(bonded = false)
    private val absent = LiveState()
    private fun choose(w: LiveState, h: LiveState, ready: Boolean = true, training: Boolean = false) =
        StrapHaptics.select(w, h, ready, training, now)

    @Test fun oneWorn() {
        assertEquals(Target.HELIO, choose(absent, helio))
        assertEquals(Target.WHOOP, choose(whoop, absent))
        assertEquals(Target.HELIO, choose(whoop.copy(worn = false), helio))
        assertEquals(Target.WHOOP, choose(whoop, helio.copy(worn = false), training = true))
    }
    @Test fun bothWorn() {
        assertEquals(Target.WHOOP, choose(whoop, helio))
        assertEquals(Target.HELIO, choose(whoop, helio, training = true))
        assertEquals(Target.WHOOP, choose(whoop, helio, ready = false, training = true))
    }
    @Test fun neverInferWearFromConnection() {
        assertNull(choose(absent, absent))
        assertNull(choose(whoop.copy(heartRate = null), helio.copy(heartRateAtElapsedMs = now - 15001)))
        assertNull(choose(whoop.copy(bonded = false), helio, ready = false))
        assertNull(choose(whoop.copy(autoWearPowerSaving = true), helio.copy(connected = false)))
        assertEquals(Target.HELIO, choose(whoop.copy(heartRateAtElapsedMs = now - 16000), helio))
    }
    @Test fun boundedTestPlayback() {
        assertTrue(StrapHaptics.pattern(0).isEmpty())
        assertEquals(listOf(160, 100, 160, 100), StrapHaptics.pattern(2))
        assertEquals(10, StrapHaptics.pattern(Int.MAX_VALUE).size)
        val packet = MotorVibrate.play(StrapHaptics.pattern(2))
        assertEquals(1, packet[3].toInt())
        assertEquals(2, packet[4].toInt())
    }
}

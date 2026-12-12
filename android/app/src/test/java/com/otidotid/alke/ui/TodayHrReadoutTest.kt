package com.otidotid.alke.ui

import com.otidotid.alke.ble.LiveState
import org.junit.Assert.*
import org.junit.Test

class TodayHrReadoutTest {
    private val whoop = LiveState(connected = true, heartRate = 65)
    private val helio = LiveState(connected = true, heartRate = 81, streamingLiveHR = true)
    @Test fun whoopRemovedAt1830UsesHelioEvenWhileWhoopConnected() {
        assertEquals(81, TodayHrReadout.liveBpm(whoop, helio, primaryOffWrist = true))
        assertEquals(81, TodayHrReadout.liveBpm(whoop.copy(heartRate = null), helio))
        assertEquals(81, TodayHrReadout.liveBpm(whoop.copy(connected = false), helio))
        assertEquals(65, TodayHrReadout.liveBpm(whoop, helio))
    }
    @Test fun invalidAndOfflineReadingsDoNotBecomeLive() {
        assertNull(TodayHrReadout.liveBpm(whoop.copy(heartRate = 255), helio.copy(connected = false)))
        assertNull(TodayHrReadout.liveBpm(whoop, null, primaryOffWrist = true))
        assertEquals(65, TodayHrReadout.liveBpm(whoop, null))
    }
}

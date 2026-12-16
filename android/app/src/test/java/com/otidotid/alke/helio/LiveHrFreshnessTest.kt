package com.otidotid.alke.helio
import com.otidotid.alke.ble.LiveState
import org.junit.Test
import org.junit.Assert.*
class LiveHrFreshnessTest {
    @Test fun staleFallsBackAndFutureRejected() {
        val w=LiveState(connected=true,heartRate=60,heartRateAtElapsedMs=1000)
        val h=LiveState(connected=true,heartRate=80,heartRateAtElapsedMs=20000)
        assertEquals(HelioWearablePolicy.Provider.HELIO,HelioWearablePolicy.selectHr(w,h,false,21000)?.provider)
        assertNull(HelioWearablePolicy.selectHr(w,h,false,40000))
        assertNull(HelioWearablePolicy.freshBpm(h,10000))
        assertNull(HelioWearablePolicy.freshBpm(h.copy(worn=false),21000))
    }
}

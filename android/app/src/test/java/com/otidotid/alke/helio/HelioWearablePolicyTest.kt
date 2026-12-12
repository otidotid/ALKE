package com.otidotid.alke.helio

import com.otidotid.alke.ble.LiveState
import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.WhoopRepository
import org.junit.Assert.*
import org.junit.Test

class HelioWearablePolicyTest {
    private val whoop = LiveState(connected=true, heartRate=72)
    private val helio = LiveState(connected=true, heartRate=88, streamingLiveHR=true)
    @Test fun primaryDependsOnWorkoutAndFallbackRequiresConnectedValidHR() {
        val p = HelioWearablePolicy
        assertEquals(p.selectHr(whoop,helio,false), HelioWearablePolicy.SelectedHr(HelioWearablePolicy.Provider.WHOOP,72))
        assertEquals(p.selectHr(whoop,helio,true), HelioWearablePolicy.SelectedHr(HelioWearablePolicy.Provider.HELIO,88))
        assertEquals(HelioWearablePolicy.Provider.HELIO,p.selectHr(whoop.copy(connected=false),helio,false)?.provider)
        assertEquals(HelioWearablePolicy.Provider.WHOOP,p.selectHr(whoop,helio.copy(connected=false),true)?.provider)
        assertNull(p.selectHr(whoop.copy(connected=false),helio.copy(heartRate=255),false))
        assertNull(p.selectHr(LiveState(),LiveState(),true))
    }
    @Test fun dailyFallbackNeverAddsStepsOrMixesStageGroups() {
        val day = "2026-12-10"
        val a = DailyMetric("my-whoop",day,steps=5000,totalSleepMin=420.0,deepMin=70.0,avgHrv=42.0)
        val b = DailyMetric(HelioLab.ID,day,steps=5200,totalSleepMin=440.0,remMin=100.0,avgHrv=45.0,spo2Pct=97.0)
        val selected = WhoopRepository.coalesceDay(a,b)
        assertEquals(5000,selected.steps)
        assertEquals(420.0,selected.totalSleepMin!!,0.001)
        assertNull(selected.remMin)
        assertEquals(42.0,selected.avgHrv!!,0.001)
        assertEquals(97.0,selected.spo2Pct!!,0.001)
        assertEquals(listOf("my-whoop",HelioLab.ID),
            HelioWearablePolicy.dailyReadOrder(listOf(HelioLab.ID,"my-whoop"),HelioLab.ID))
    }
    @Test fun helioFirstStepsNeverAddsOverlappingTotals() {
        assertEquals(5200, HelioWearablePolicy.selectSteps(5200, 6000))
        assertEquals(0, HelioWearablePolicy.selectSteps(0, 6000))
        assertEquals(6000, HelioWearablePolicy.selectSteps(null, 6000))
        assertEquals(6000, HelioWearablePolicy.selectSteps(-1, 6000))
        assertNull(HelioWearablePolicy.selectSteps(null, null))
    }
    @Test fun connectedOffBodyDeviceCannotOverrideWornOrUnknownValidHr() {
        val p = HelioWearablePolicy
        val t = LiveState(connected=true, heartRate=91, wearDetected=true)
        val h = helio.copy(wearDetected=false)
        assertEquals(HelioWearablePolicy.Provider.TREX, p.selectHr(whoop,h,t,true)?.provider)
        assertEquals(HelioWearablePolicy.Provider.WHOOP, p.selectHr(whoop,h,t,false)?.provider)
        assertEquals(HelioWearablePolicy.Provider.TREX, p.selectHr(whoop.copy(wearDetected=false),h,t,false)?.provider)
        assertNull(p.selectHr(whoop.copy(wearDetected=false),h,t.copy(wearDetected=false),true))
        // Missing wear evidence is not proof of removal.
        assertEquals(HelioWearablePolicy.Provider.HELIO, p.selectHr(LiveState(),helio,LiveState(),false)?.provider)
    }
    @Test fun allSevenWearableCombinationsHaveExactlyOneHrProvider() {
        val p = HelioWearablePolicy
        val trex = LiveState(connected=true, heartRate=99, streamingLiveHR=true)
        val states = listOf(whoop, helio, trex)
        val providers = listOf(p.selectHr(whoop, LiveState(), false)!!.provider,
            HelioWearablePolicy.Provider.HELIO, HelioWearablePolicy.Provider.TREX)
        for (mask in 0..7) {
            val present = states.mapIndexed { index, state -> if (mask and (1 shl index) != 0) state else LiveState() }
            for (workout in listOf(false,true)) {
                val order = if (workout) listOf(1,2,0) else listOf(0,1,2)
                val expected = order.firstOrNull { mask and (1 shl it) != 0 }?.let { providers[it] }
                assertEquals(expected, p.selectHr(present[0],present[1],present[2],workout)?.provider)
            }
        }
        assertEquals(1234, p.selectSteps(1234,2345,3456))
        assertEquals(0,p.selectSteps(0,2345,3456))
        assertEquals(2345,p.selectSteps(null,2345,3456))
        assertEquals(98.0,p.selectSpo2(98.0,97.0,96.0)!!,0.001)
        assertEquals(97.0,p.selectSpo2(255.0,97.0,96.0)!!,0.001)
        assertEquals(96.0,p.selectSpo2(null,null,96.0)!!,0.001)
        val t = com.otidotid.alke.trex.TrexLab.ID
        assertEquals(listOf("my-whoop",HelioLab.ID,t),p.dailyReadOrder(listOf(t,"my-whoop",HelioLab.ID),setOf(t,HelioLab.ID)))
    }
    @Test fun spo2IsCalibratedPercentOnly() {
        assertEquals(97.0,HelioWearablePolicy.validSpo2(97.0)!!,0.001)
        assertNull(HelioWearablePolicy.validSpo2(0.97))
        assertNull(HelioWearablePolicy.validSpo2(1024.0))
        assertNull(HelioWearablePolicy.validSpo2(Double.NaN))
    }
}

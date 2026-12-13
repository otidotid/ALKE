package com.otidotid.alke.helio

import com.otidotid.alke.analytics.DaytimeStress
import com.otidotid.alke.data.HrSample
import org.junit.Assert.*
import org.junit.Test

class HelioVendorInputsTest {
    @Test fun nativeWalkingRequiresMeasuredContinuousMinutesAndPositiveSteps() {
        val records=listOf(HelioVendorInputs.Minute(120,1,30),HelioVendorInputs.Minute(180,1,35),
            HelioVendorInputs.Minute(240,1,0),HelioVendorInputs.Minute(300,1,20),
            HelioVendorInputs.Minute(420,1,30),HelioVendorInputs.Minute(480,2,35))
        assertEquals(listOf(HelioVendorInputs.Span(120,240)),HelioVendorInputs.walkingSpans(records,2))
        assertEquals(listOf(120L,180L,300L,420L,480L),HelioVendorInputs.ambulatory(records))
        assertTrue(HelioVendorInputs.walkingEvents(records,2).single().id.startsWith(HelioVendorInputs.ORIGIN_PREFIX))
    }

    @Test fun missingVendorMinutesCannotMaskAnEntireHour() {
        val start=8*3600L
        val hr=(start until start+3600L step 5L).map { HrSample(deviceId="helio-test",ts=it,bpm=90) }
        val sparse=DaytimeStress.analyze(hr,emptyList(),vendorAmbulatoryMinutes=listOf(start,start+60))
        assertEquals(0,sparse.activityMaskedHours)
        val dense=DaytimeStress.analyze(hr,emptyList(),vendorAmbulatoryMinutes=(0 until 18).map { start+it*60L })
        assertEquals(1,dense.activityMaskedHours)
    }
}

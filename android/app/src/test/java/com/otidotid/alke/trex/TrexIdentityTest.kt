package com.otidotid.alke.trex

import com.otidotid.alke.helio.HelioWearablePolicy
import org.junit.Assert.*
import org.junit.Test

class TrexIdentityTest {
    @Test fun onlyOfficialTrexVariantsAccepted() {
        for (id in listOf(10879232, 10879233, 10879235)) assertTrue(TrexIdentity.acceptsSource(id))
        assertFalse(TrexIdentity.acceptsSource(10879234))
        assertFalse(TrexIdentity.acceptsSource(0))
        assertTrue(TrexIdentity.acceptsName("Amazfit T-Rex Ultra 2"))
        assertTrue(TrexIdentity.acceptsName("T-Rex Ultra 2"))
        assertFalse(TrexIdentity.acceptsName("Amazfit T-Rex Ultra"))
        assertFalse(TrexIdentity.acceptsName("Amazfit Helio Strap"))
    }
    @Test fun spo2PrefersTrexThenHelioThenWhoop() {
        val p = HelioWearablePolicy
        assertEquals(97.0,p.selectSpo2(97.0,96.0,95.0)!!,0.0)
        assertEquals(96.0,p.selectSpo2(0.0,96.0,95.0)!!,0.0)
        assertEquals(95.0,p.selectSpo2(null,null,95.0)!!,0.0)
        assertNull(p.selectSpo2(null,Double.NaN,1024.0))
    }
}

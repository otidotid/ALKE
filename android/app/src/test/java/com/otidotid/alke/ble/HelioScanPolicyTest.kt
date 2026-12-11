package com.otidotid.alke.ble
import org.junit.Assert.*
import org.junit.Test
class HelioScanPolicyTest {
    private val hr = "0000180d-0000-1000-8000-00805f9b34fb"
    @Test fun namedStrap() {
        assertTrue(HelioScanPolicy.isCandidate("Amazfit Helio Strap", emptyList()))
        assertTrue(HelioScanPolicy.isCandidate("Amazfit Helio Strap-AB12", emptyList()))
        assertFalse(HelioScanPolicy.isCandidate("Amazfit Helio Ring", listOf(hr)))
        assertFalse(HelioScanPolicy.isCandidate("Amazfit Balance", listOf(hr)))
    }
    @Test fun anonymousCandidateAndWhoopExclusion() {
        assertTrue(HelioScanPolicy.isCandidate("", listOf(hr)))
        assertFalse(HelioScanPolicy.isCandidate("WHOOP 4.0", listOf(hr)))
        assertFalse(HelioScanPolicy.isCandidate("", listOf(hr,"61080001-8d6d-82b8-614a-1c8cb0f8dcc6")))
        assertFalse(HelioScanPolicy.isCandidate("", emptyList()))
    }
}

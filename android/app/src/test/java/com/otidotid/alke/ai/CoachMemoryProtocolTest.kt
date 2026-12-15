package com.otidotid.alke.ai

import org.junit.Assert.*
import org.junit.Test

class CoachMemoryProtocolTest {
    @Test fun acceptsOnlyVerbatimLatestUserEvidenceAndHidesProtocol() {
        val q = "Recovery runs are running, not walking. I prefer Sunday long runs."
        val parsed = CoachMemoryProtocol.parse("Plan updated.\n<ALKE_MEMORY_V1>\nrecovery_run|Recovery runs are running, not walking.\nlong_run|I prefer Sunday long runs.\nrunning_volume|100 km per week\ninvalid|I prefer Sunday long runs.", q)
        assertEquals("Plan updated.", parsed.answer)
        assertEquals(2, parsed.updates.size)
        assertEquals("Recovery runs are running, not walking.", parsed.updates["recovery_run"])
    }
    @Test fun correctionReplacesPreviousPreferenceButConditionIsSeparate() {
        val merged = CoachMemoryProtocol.merge(mapOf("long_run" to "Sunday"), mapOf("long_run" to "Saturday", "condition" to "I have a fever"))
        assertEquals(mapOf("long_run" to "Saturday"), merged)
    }
    @Test fun plainReplyWithoutMarkerRemainsUnchanged() {
        assertEquals(CoachMemoryProtocol.Parsed("Rest today.", emptyMap()), CoachMemoryProtocol.parse("Rest today.", "I feel sick."))
    }
    @Test fun rejectsFabricatedConditionAndUnsupportedKeys() {
        val parsed = CoachMemoryProtocol.parse("Check symptoms.\n<ALKE_MEMORY_V1>\ncondition|I have a fever\npassword|I feel tired", "I feel tired")
        assertTrue(parsed.updates.isEmpty())
    }
}

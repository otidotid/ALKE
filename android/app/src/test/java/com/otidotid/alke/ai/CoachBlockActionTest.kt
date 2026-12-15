package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
class CoachBlockActionTest {
    @Test fun onlyExplicitCommands() {
        for (s in listOf("Save ke training block", "Tolong simpan ini ke training block ALKE", "Oke, update training block saya")) assertTrue(s,CoachBlockAction.requested(s))
        for (s in listOf("Apa training block saya?", "Jangan save ke training block", "Bisa save ke training block?", "Kalau saya save ke training block", "review training block", "Save ke training block kalau bisa")) assertFalse(s,CoachBlockAction.requested(s))
    }
    @Test fun rejectsUnstructuredAndEmptyActions() {
        assertNull(CoachBlockAction.parse("Saved!"))
        assertNull(CoachBlockAction.parse("<ALKE_TRAINING_BLOCK></ALKE_TRAINING_BLOCK>"))
        assertNull(CoachBlockAction.parse("ALKE_NO_BLOCK"))
        val block = "Base block: 4 weeks; easy aerobic training and mobility."
        assertEquals(block,CoachBlockAction.parse("<ALKE_TRAINING_BLOCK>"+block+"</ALKE_TRAINING_BLOCK>"))
    }
}

package com.otidotid.alke.analytics

import java.time.LocalDate
import kotlin.math.ln
import org.junit.Assert.*
import org.junit.Test

class FitnessAgeV2ResearchTest {
    @Test fun calendarWindowIncludesAnchorAndExcludesFuture() {
        val anchor = LocalDate.parse("2026-11-28")
        val w = FitnessAgeV2Research.window(anchor)
        assertEquals(anchor.minusDays(179), w.from)
        assertTrue(w.contains(anchor))
        assertFalse(w.contains(anchor.plusDays(1)))
        assertFalse(w.contains(anchor.minusDays(180)))
        assertEquals(2, FitnessAgeV2Research.observedDays(
            listOf(w.from, anchor, anchor, anchor.plusDays(1)), anchor))
    }

    @Test fun betterCardioFitnessLowersConditionalAgeContrast() {
        val model = FitnessAgeV2Research
        val neutral = model.cardioLogHazard(40.0, 40.0)!!
        val higher = model.cardioLogHazard(43.5, 40.0)!!
        val lower = model.cardioLogHazard(36.5, 40.0)!!
        assertEquals(0.0, neutral, 1e-9)
        assertEquals(ln(0.89), higher, 1e-9)
        assertTrue(lower > neutral)
        assertTrue(model.ageDelta(higher, 0.1)!! < 0.0)
    }

    @Test fun missingOrInvalidEvidenceNeverBecomesAnAgePenalty() {
        val model = FitnessAgeV2Research
        assertNull(model.cardioLogHazard(null, 40.0))
        assertNull(model.cardioLogHazard(40.0, null))
        assertNull(model.cardioLogHazard(Double.NaN, 40.0))
        assertNull(model.cardioLogHazard(40.0, 0.0))
        assertNull(model.ageDelta(null, 0.1))
        assertNull(model.ageDelta(0.2, 0.0))
    }
}

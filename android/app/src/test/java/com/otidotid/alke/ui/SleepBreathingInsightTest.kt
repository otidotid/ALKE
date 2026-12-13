package com.otidotid.alke.ui

import com.otidotid.alke.analytics.SleepHypopneaRiskEngine
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SleepBreathingInsightTest {
    private val low = SleepHypopneaRiskEngine.Assessment(
        SleepHypopneaRiskEngine.Risk.LOW, cvhrPatternsPerHour = 1.0, validMinutes = 360,
        usedRr = true, source = "Wearable"
    )

    @Test fun oneProxyCannotBecomeTwoIndependentRisks() {
        assertEquals("Not assessed", SleepBreathingInsight.hypopneaLabel())
        assertEquals("LOW", SleepBreathingInsight.apneaLabel(low))
        assertEquals("—", SleepBreathingInsight.apneaLabel(
            SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE)))
    }

    @Test fun sampledEvidenceRejectsMissingAndInvalidValues() {
        val result = SleepBreathingSignalEvidence.summarize(listOf(96.0, 98.0, 99.0, 0.0, 101.0, Double.NaN), 80.0..100.0)
        assertEquals(3, result.count)
        assertEquals(96.0, result.minimum!!, 0.001)
        assertEquals(98.0, result.median!!, 0.001)
        assertEquals(99.0, result.maximum!!, 0.001)
        assertEquals(0, SleepBreathingSignalEvidence.summarize(emptyList(), 80.0..100.0).count)
    }

    @Test fun selectedNightHistoryDoesNotCountMissingOrFutureNightsAsLow() {
        val day = LocalDate.of(2026, 12, 13)
        val missing = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE)
        val context = SleepBreathingInsight.evidence(day, low, listOf(
            day to low, day.minusDays(1) to missing, day.minusDays(8) to low,
            day.plusDays(1) to low, day.minusDays(14) to low
        ))
        assertTrue(context.contains("7-day cached screening history: observed nights=1"))
        assertTrue(context.contains("14-day cached screening history: observed nights=2"))
        assertTrue(context.contains("NOT AHI"))
        assertTrue(context.contains("Hypopnea-specific category: not distinguishable"))
    }
}

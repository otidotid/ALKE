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

    @Test fun normalizedEvidenceIsWhitelistedAndDoesNotInventSleepSubtype() {
        val answer = SleepBreathingInsight.parseSections(
            "EVIDENCE: LOW_DISTURBANCE\nHYPOPNEA: Oxygen observations are descriptive.\nAPNEA: Few cyclic pulse disturbances.")
        assertEquals(SleepBreathingInsight.NormalizedEvidence.LOW_DISTURBANCE, answer?.normalized)
        assertEquals("Normal", SleepBreathingInsight.displayStatus(low, 12L*3600L, answer?.normalized))
        assertEquals("-", SleepBreathingInsight.displayStatus(low, 12L*3600L+60L, answer?.normalized))
        assertNull(SleepBreathingInsight.parseSections(
            "EVIDENCE: APNEA\nHYPOPNEA: Text one.\nAPNEA: Text two."))
        val elevated = low.copy(risk=SleepHypopneaRiskEngine.Risk.MEDIUM)
        assertEquals("Sleep Apnea", SleepBreathingInsight.displayStatus(elevated, 6L*3600L,
            SleepBreathingInsight.NormalizedEvidence.COMBINED_DISTURBANCE))
        assertEquals("Sleep Apnea", SleepBreathingInsight.displayStatus(elevated, 6L*3600L, null))
        assertEquals("Sleep Apnea", SleepBreathingInsight.displayStatus(elevated, 6L*3600L,
            SleepBreathingInsight.NormalizedEvidence.INSUFFICIENT))
        assertEquals("-", SleepBreathingInsight.displayStatus(elevated, 12L*3600L+60L))
        assertEquals("Sleep Apnea", SleepBreathingInsight.displayStatus(
            elevated.copy(risk=SleepHypopneaRiskEngine.Risk.HIGH), 6L*3600L))

    }

    @Test fun independentInterpretationsMustNotContainConsultationAdvice() {
        val text = "HYPOPNEA: No distinct airflow evidence.\nAPNEA: Few cyclic pulse disturbances."
        val parsed = SleepBreathingInsight.parseSections(text)
        assertNotNull(parsed)
        assertEquals("No distinct airflow evidence.", parsed!!.hypopnea)
        assertEquals("Few cyclic pulse disturbances.", parsed.apnea)
        assertNull(SleepBreathingInsight.parseSections("One combined summary."))
        assertNull(SleepBreathingInsight.parseSections("HYPOPNEA: Same.\nAPNEA: Same."))
        assertNull(SleepBreathingInsight.parseSections(text + " Consult a doctor."))
    }

    @Test fun unifiedScreeningDoesNotClaimNormalApneaOrHypopnea() {
        assertEquals("LOW SIGNAL", SleepBreathingInsight.abnormalitySignal(low).label)
        assertEquals("ELEVATED SIGNAL", SleepBreathingInsight.abnormalitySignal(
            SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.MEDIUM)).label)
        assertEquals("HIGH SIGNAL", SleepBreathingInsight.abnormalitySignal(
            SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.HIGH)).label)
        assertEquals("—", SleepBreathingInsight.abnormalitySignal(
            SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE)).label)
        assertEquals("—", SleepBreathingInsight.abnormalitySignal(
            SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.WAITING)).label)
    }

    @Test fun unknownEventTypeIsNotMissingSignalOrLowScreeningBurden() {
        assertEquals("Normal", SleepBreathingInsight.displayStatus(low, 12L * 3600L))
        assertEquals("-", SleepBreathingInsight.displayStatus(low, 12L * 3600L + 60L))
        assertEquals("-", SleepBreathingInsight.displayStatus(low))
        assertFalse(SleepBreathingInsight.typeUnresolved(low))
        val elevated = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.MEDIUM)
        val high = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.HIGH)
        val missing = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE)
        val waiting = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.WAITING)
        assertEquals("-", SleepBreathingInsight.displayStatus(elevated))
        assertEquals("-", SleepBreathingInsight.displayStatus(high))
        assertTrue(SleepBreathingInsight.typeUnresolved(elevated))
        assertTrue(SleepBreathingInsight.typeUnresolved(high))
        assertEquals("-", SleepBreathingInsight.displayStatus(missing))
        assertEquals("-", SleepBreathingInsight.displayStatus(waiting))
        assertFalse(SleepBreathingInsight.typeUnresolved(missing))
        assertFalse(SleepBreathingInsight.typeUnresolved(waiting))
    }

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

    @Test fun actualRecordedSleepHistoryIsIndependentOfScreeningCache() {
        val day = LocalDate.of(2026, 12, 13)
        val nights = (0L..13L).map { offset ->
            val date = day.minusDays(offset)
            SleepBreathingHistory.Night(date,
                com.otidotid.alke.data.DailyMetric(deviceId = "test", day = date.toString(),
                    totalSleepMin = 420.0, respRateBpm = 14.0, spo2Pct = 97.0),
                420L, if (offset == 0L) low else null)
        }
        val text = SleepBreathingHistory.describe(day, nights)
        assertTrue(text.contains("7-day recorded sleep history: sleep evidence nights=7; CVHR assessed nights=1"))
        assertTrue(text.contains("14-day recorded sleep history: sleep evidence nights=14; CVHR assessed nights=1"))
        assertTrue(text.contains("2026-11-30:"))
        assertTrue(text.contains("mean sleep respiratory rate=14.0"))
        assertTrue(text.contains("CVHR screening=not assessed"))
    }

    @Test fun selectedNightHistoryDoesNotCountMissingOrFutureNightsAsLow() {
        val day = LocalDate.of(2026, 12, 13)
        val missing = SleepHypopneaRiskEngine.Assessment(SleepHypopneaRiskEngine.Risk.UNAVAILABLE)
        val context = SleepBreathingInsight.evidence(day, low, listOf(
            day to low, day.minusDays(1) to missing, day.minusDays(8) to low,
            day.plusDays(1) to low, day.minusDays(14) to low
        ))
        assertTrue(context.contains("7-day screening history: observed nights=1"))
        assertTrue(context.contains("14-day screening history: observed nights=2"))
        assertTrue(context.contains("NOT AHI"))
        assertTrue(context.contains("Hypopnea-specific category: not distinguishable"))
    }
}

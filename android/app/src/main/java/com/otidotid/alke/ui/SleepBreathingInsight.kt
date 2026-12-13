package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.analytics.SleepHypopneaRiskEngine
import com.otidotid.alke.ai.AiKeyStore
import com.otidotid.alke.ai.CloudCoachClient
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.ZoneId

/** CVHR is a combined breathing-disturbance screening proxy, not an event classifier. */
internal object SleepBreathingInsight {
    fun hypopneaLabel(): String = "Not assessed"
    fun apneaLabel(a: SleepHypopneaRiskEngine.Assessment): String =
        if (a.isReady) a.risk.name else "—"

    // CVHR is not a validated three-class apnea/hypopnea/normal classifier.
    // Report what is actually measured; never turn a low proxy into a diagnosis of normal sleep.
    internal enum class AbnormalitySignal(val label: String) {
        LOW_SIGNAL("LOW SIGNAL"),
        ELEVATED_SIGNAL("ELEVATED SIGNAL"),
        HIGH_SIGNAL("HIGH SIGNAL"),
        UNAVAILABLE("—"),
    }

    internal fun abnormalitySignal(a: SleepHypopneaRiskEngine.Assessment): AbnormalitySignal =
        when (a.risk) {
            SleepHypopneaRiskEngine.Risk.LOW -> AbnormalitySignal.LOW_SIGNAL
            SleepHypopneaRiskEngine.Risk.MEDIUM -> AbnormalitySignal.ELEVATED_SIGNAL
            SleepHypopneaRiskEngine.Risk.HIGH -> AbnormalitySignal.HIGH_SIGNAL
            else -> AbnormalitySignal.UNAVAILABLE
        }

    /** Display separates screening burden from ability to classify the event type.
     * A low CVHR signal is a valid observation, not a confirmed normal diagnosis.
     * Elevated/high CVHR cannot identify apnea versus hypopnea.
     * Missing or insufficient screening evidence is not a classification failure. */
    internal fun coverage(a: SleepHypopneaRiskEngine.Assessment, durationSeconds: Long?): Double =
        if (durationSeconds != null && durationSeconds > 0)
            (a.validMinutes * 60.0 / durationSeconds).coerceIn(0.0,1.0) else 0.0

    // Sleep Apnea denotes the general sleep-apnea screening indication, including
    // possible hypopneas. It does not claim a complete cessation of airflow.
    // AI can normalize the evidence but cannot contradict the measured CVHR result.
    internal fun displayStatus(a: SleepHypopneaRiskEngine.Assessment, durationSeconds: Long? = null,
                               normalized: NormalizedEvidence? = null): String {
        if (coverage(a,durationSeconds) < 0.50 || !a.isReady) return "-"
        val measured = if (a.risk == SleepHypopneaRiskEngine.Risk.LOW)
            NormalizedEvidence.LOW_DISTURBANCE else NormalizedEvidence.COMBINED_DISTURBANCE
        val accepted = normalized?.takeIf { it == measured } ?: measured
        return when (accepted) {
            NormalizedEvidence.LOW_DISTURBANCE -> "Normal"
            NormalizedEvidence.COMBINED_DISTURBANCE -> "Sleep Apnea"
            NormalizedEvidence.INSUFFICIENT -> "-"
        }
    }

    internal fun typeUnresolved(a: SleepHypopneaRiskEngine.Assessment): Boolean =
        a.risk == SleepHypopneaRiskEngine.Risk.MEDIUM ||
            a.risk == SleepHypopneaRiskEngine.Risk.HIGH

    // AI normalizes observed evidence; ALKE owns the final display mapping.
    // The current CVHR inputs cannot establish partial vs complete airflow loss.
    enum class NormalizedEvidence { LOW_DISTURBANCE, COMBINED_DISTURBANCE, INSUFFICIENT }
    data class Sections(val hypopnea: String, val apnea: String, val normalized: NormalizedEvidence? = null)

    // A single isolated request supplies two clearly separated explanations, never two invented scores.
    internal fun parseSections(raw: String): Sections? {
        val cleaned = raw.replace("**", "").trim()
        val normalizedLine = cleaned.lineSequence().firstOrNull()?.trim().orEmpty()
        val hasNormalized = normalizedLine.startsWith("EVIDENCE:", ignoreCase = true)
        val normalized = if (hasNormalized) {
            val token = normalizedLine.substringAfter(':').trim().uppercase(java.util.Locale.ROOT)
            NormalizedEvidence.values().firstOrNull { it.name == token } ?: return null
        } else null
        val text = if (hasNormalized) cleaned.substringAfter('\n', "").trim() else cleaned
        val match = Regex("""(?is)^HYPOPNEA:\s*(.+?)\s*\n\s*APNEA:\s*(.+)$""").matchEntire(text)
            ?: return null
        val hypopnea = AlkeSynthesisAi.clean(match.groupValues[1]).trim()
        val apnea = AlkeSynthesisAi.clean(match.groupValues[2]).trim()
        if (hypopnea.isBlank() || apnea.isBlank() || hypopnea.equals(apnea, ignoreCase = true) ||
            hypopnea.length > 900 || apnea.length > 900) return null
        // Clinical guidance is a fixed separate footer, not part of either AI interpretation.
        val guidance = Regex("""(?i)\b(consult|doctor|clinician|healthcare professional|medical advice|seek medical)\b""")
        if (guidance.containsMatchIn(hypopnea) || guidance.containsMatchIn(apnea)) return null
        return Sections(hypopnea, apnea, normalized)
    }

    fun allowed(context: Context): Boolean =
        AiKeyStore.readConsent(context) && AlkePrefs.coachEnabled(context) && AlkePrefs.coachSignals(context)

    internal fun evidence(day: LocalDate, a: SleepHypopneaRiskEngine.Assessment,
                          history: List<Pair<LocalDate, SleepHypopneaRiskEngine.Assessment>>, durationSeconds: Long? = null): String {
        fun summary(rows: List<Pair<LocalDate, SleepHypopneaRiskEngine.Assessment>>): String {
            val valid = rows.distinctBy { it.first }.filter { it.second.isReady }
            return "observed nights=${valid.size}; " +
                SleepHypopneaRiskEngine.Risk.values().filter { it in listOf(
                    SleepHypopneaRiskEngine.Risk.LOW, SleepHypopneaRiskEngine.Risk.MEDIUM,
                    SleepHypopneaRiskEngine.Risk.HIGH) }.joinToString(", ") { risk ->
                    "${risk.name}=${valid.count { it.second.risk == risk }}"
                }
        }
        val bounded = history.filter { !it.first.isAfter(day) && !it.first.isBefore(day.minusDays(13)) }
        return listOf(
            "Selected local wake date: $day",
            "Sleep Abnormalities card (exploratory combined CVHR signal): ${abnormalitySignal(a).label}",
            "Displayed status: ${displayStatus(a,durationSeconds)}. Assessed sleep coverage: ${coverage(a,durationSeconds)*100.0}%; minimum 50% (user-selected coverage policy, not a diagnostic threshold). Normal is an exploratory low combined disturbance result, not proof of normal breathing. A dash means insufficient usable sleep evidence. Sleep Apnea is the umbrella screening indication for combined breathing disturbances (including possible hypopneas), not a diagnosis or a claim of complete airflow loss. Do not infer apnea versus hypopnea from CVHR alone.",
            "Hypopnea-specific category: not distinguishable; airflow and clinical event labels unavailable.",
            "CVHR patterns per observed hour: ${a.cvhrPatternsPerHour?.takeIf { it.isFinite() } ?: "unavailable"}; NOT AHI.",
            "Observed pulse minutes: ${a.validMinutes}; partial contiguous-segment screening: ${a.partialCoverage} (only observed sections, not the entire night); source: ${a.source ?: "unknown"}; actual R-R used: ${a.usedRr}.",
            "Supporting recorded oxygen samples: ${a.spo2Samples}; breathing-rate samples: ${a.respiratorySamples}. Counts only, no values or waveform. Zero means no supporting observations, not zero events.",
            "7-day screening history: " + summary(bounded.filter { !it.first.isBefore(day.minusDays(6)) }),
            "14-day screening history: " + summary(bounded),
            "Missing nights are not normal nights. Categories are unvalidated wearable proxies, not clinical apnea or hypopnea diagnoses."
        ).joinToString("\n")
    }

    suspend fun explain(context: Context, wakeTs: Long, a: SleepHypopneaRiskEngine.Assessment, signalEvidence: String = "", recordedHistory: List<SleepBreathingHistory.Night> = emptyList(), durationSeconds: Long? = null): Sections? {
        if (!allowed(context) || wakeTs <= 0L) return null
        val day = java.time.Instant.ofEpochSecond(wakeTs).atZone(ZoneId.systemDefault()).toLocalDate()
        val history = recordedHistory.mapNotNull { row -> row.screening?.let { row.day to it } }
        val data = evidence(day, a, history, durationSeconds) + "\n" + SleepBreathingHistory.describe(day, recordedHistory) +
            "\nAdditional source-specific observations:\n" + signalEvidence
        val cloud = CloudCoachClient()
        if (!cloud.configured || !allowed(context)) return null
        return try {
            val result = cloud.ask(
                context = context, conversationId = null,
                question = "Normalize the supplied measured evidence first. Return exactly three lines: EVIDENCE: LOW_DISTURBANCE, COMBINED_DISTURBANCE or INSUFFICIENT (choose exactly one token); HYPOPNEA: concise interpretation of actual oxygen/respiratory observations; APNEA: concise interpretation of actual combined CVHR and history. LOW_DISTURBANCE requires a ready low combined result with at least 50% assessed sleep coverage. COMBINED_DISTURBANCE requires a ready elevated/high combined result with at least 50% coverage. Otherwise INSUFFICIENT. ALKE displays Sleep Apnea for a supported combined disturbance indication, including possible hypopneas, and Normal for a supported low result. Explain that the wearable estimate may be based on limited HR, RR, oxygen or respiratory evidence and cannot distinguish complete from partial airflow loss. If signals are missing, name them; do not assume the device was removed. Do not infer complete or partial airflow reductions from HR, oxygen summaries or CVHR. ALKE alone maps this evidence to its fixed output; do not generate a new category, diagnosis, AHI, probability or invented data. Explain the observed result and relevant history naturally, noting uncertainty and no data gaps as normal. Do not suggest treatment. Keep each paragraph under 90 words.",
                recentMessages = emptyList(), healthContext = data,
                systemPrompt = "ALKE Sleep Breathing Insight. Normalize and explain only this module's measured evidence. ALKE owns the final screening label. Never change measurements or scores. CVHR is an exploratory combined disturbance proxy. Distinguish unavailable data from low risk. No other health context or conversation memory.",
                isolatedContext = true, personalDataConsent = true,
            ).answer
            if (allowed(context)) parseSections(result) else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

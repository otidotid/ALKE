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

    internal fun displayStatus(a: SleepHypopneaRiskEngine.Assessment, durationSeconds: Long? = null): String =
        if (coverage(a,durationSeconds) >= 0.50 && a.isReady && a.risk == SleepHypopneaRiskEngine.Risk.LOW) "Normal" else "-"
    // A combined elevated CVHR signal cannot identify apnea versus hypopnea.
    // Report its actual result in detail rather than assigning an invented subtype.

    internal fun typeUnresolved(a: SleepHypopneaRiskEngine.Assessment): Boolean =
        a.risk == SleepHypopneaRiskEngine.Risk.MEDIUM ||
            a.risk == SleepHypopneaRiskEngine.Risk.HIGH

    data class Sections(val hypopnea: String, val apnea: String)

    // A single isolated request supplies two clearly separated explanations, never two invented scores.
    internal fun parseSections(raw: String): Sections? {
        val text = raw.replace("**", "").trim()
        val match = Regex("""(?is)^HYPOPNEA:\s*(.+?)\s*\n\s*APNEA:\s*(.+)$""").matchEntire(text)
            ?: return null
        val hypopnea = AlkeSynthesisAi.clean(match.groupValues[1]).trim()
        val apnea = AlkeSynthesisAi.clean(match.groupValues[2]).trim()
        if (hypopnea.isBlank() || apnea.isBlank() || hypopnea.equals(apnea, ignoreCase = true) ||
            hypopnea.length > 900 || apnea.length > 900) return null
        // Clinical guidance is a fixed separate footer, not part of either AI interpretation.
        val guidance = Regex("""(?i)\b(consult|doctor|clinician|healthcare professional|medical advice|seek medical)\b""")
        if (guidance.containsMatchIn(hypopnea) || guidance.containsMatchIn(apnea)) return null
        return Sections(hypopnea, apnea)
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
            "Displayed status: ${displayStatus(a,durationSeconds)}. Assessed sleep coverage: ${coverage(a,durationSeconds)*100.0}%; minimum 50% (user-selected coverage policy, not a diagnostic threshold). Normal is an exploratory low combined disturbance result, not proof of normal breathing. A dash means insufficient evidence to assign the requested category; recorded data and elevated combined disturbance may still exist. Do not infer apnea versus hypopnea from CVHR alone.",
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
                question = "Write exactly two plain-text paragraphs with the required prefixes HYPOPNEA: and APNEA: on separate lines, 1 to 2 concise sentences each. HYPOPNEA: interpret the recorded oxygen and respiratory observations in the selected sleep and dated 7/14-day history, explicitly explain that these signals cannot determine a hypopnea-specific category or identify partial airflow reductions. APNEA: interpret the supplied CVHR screening and its actual assessed-night history as a combined breathing-disturbance proxy, not proof of apnea events. The UI provides a separate fixed limitation and doctor-consultation footer; do not include generic disclaimers, consultation advice, or next steps in either paragraph. Do not imply a low result excludes apnea. Distinguish sleep-history coverage from screening coverage; missing values are unknown. If screening is insufficient, use actual per-source usable beat/pulse coverage and wear support to identify why; do not claim the user lacks all sleep data. Do not present these engineering eligibility percentages as probabilities of disease. Lead with the actual combined disturbance result and its meaning, then mention limitations briefly. Explain the actual coverage and the user-selected 50% minimum. If coverage is adequate but a dash remains, explain that available signals cannot distinguish apnea from hypopnea; never claim no data or invent an event type. Explain relevant changes compared with personal history only if supported. No fabricated categories, event counts, AHI, diagnosis, sensor lecture, headings other than the two prefixes, or medical recommendations. Keep each paragraph under 90 words.",
                recentMessages = emptyList(), healthContext = data,
                systemPrompt = "ALKE Sleep Breathing Insight. Explain only this module's explicit evidence. Never set or change scores. CVHR is an exploratory combined disturbance proxy. Distinguish unavailable data from low risk. No other health context or conversation memory.",
                isolatedContext = true, personalDataConsent = true,
            ).answer
            if (allowed(context)) parseSections(result) else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

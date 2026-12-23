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

    // AI interpretation is not constrained by the 50% completeness threshold.
    // No available ALKE input validates an apnea-versus-hypopnea subtype.
    internal fun aiCategory(a: SleepHypopneaRiskEngine.Assessment, recorded: Boolean,
                            normalized: NormalizedEvidence?): String {
        if (!recorded) return "No Data"
        return when (normalized) {
            NormalizedEvidence.LOW_DISTURBANCE -> if (a.risk == SleepHypopneaRiskEngine.Risk.LOW && !a.vendorBreathingSupport) "Low Disturbance Signal" else "Not Assessed"
            NormalizedEvidence.COMBINED_DISTURBANCE -> if (a.risk == SleepHypopneaRiskEngine.Risk.MEDIUM || a.risk == SleepHypopneaRiskEngine.Risk.HIGH || a.vendorBreathingSupport) "Sleep Apnea Risk" else "Not Assessed"
            else -> "Not Assessed"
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
                          durationSeconds: Long? = null): String {
        return listOf(
            "Selected local wake date: $day",
            "Sleep Abnormalities card (exploratory combined CVHR signal): ${abnormalitySignal(a).label}",
            "Displayed status: ${displayStatus(a,durationSeconds)}. Assessed sleep coverage: ${coverage(a,durationSeconds)*100.0}%; 50% is an assessment-completeness threshold only, not a diagnostic threshold; partial observations may inform a limited interpretation. Normal is an exploratory low combined disturbance result, not proof of normal breathing. A dash means insufficient usable sleep evidence. Sleep Apnea is the umbrella screening indication for combined breathing disturbances (including possible hypopneas), not a diagnosis or a claim of complete airflow loss. Do not infer apnea versus hypopnea from CVHR alone.",
            "Hypopnea-specific category: not distinguishable; airflow and clinical event labels unavailable.",
            "CVHR patterns per observed hour: ${a.cvhrPatternsPerHour?.takeIf { it.isFinite() } ?: "unavailable"}; NOT AHI.",
            "Observed pulse minutes: ${a.validMinutes}; partial contiguous-segment screening: ${a.partialCoverage} (only observed sections, not the entire night); source: ${a.source ?: "unknown"}; actual R-R used: ${a.usedRr}.",
            "Supporting recorded oxygen samples: ${a.spo2Samples}; breathing-rate samples: ${a.respiratorySamples}. Counts only, no values or waveform. Zero means no supporting observations, not zero events.",
            "Helio recorded desaturation clusters: ${a.vendorDesaturationRecords ?: "unavailable"}; clusters per selected session hour: ${a.vendorRecordsPerSessionHour ?: "unavailable"}; additional positive screening support=${a.vendorBreathingSupport}. These are deduplicated vendor observations within confirmed wear, not validated ODI, AHI, or hypopnea counts. Firmware units and completeness are unverified; absence is not evidence of normal breathing. A positive flag may elevate a low combined screening result, never classify the subtype.",
            "Only the selected completed sleep session is supplied; do not compare earlier nights. Categories are unvalidated wearable proxies, not clinical apnea or hypopnea diagnoses."
        ).joinToString("\n")
    }

    suspend fun explain(context: Context, wakeTs: Long, a: SleepHypopneaRiskEngine.Assessment, signalEvidence: String = "", durationSeconds: Long? = null): Sections? {
        if (!allowed(context) || wakeTs <= 0L) return null
        val day = java.time.Instant.ofEpochSecond(wakeTs).atZone(ZoneId.systemDefault()).toLocalDate()
        val data = evidence(day, a, durationSeconds) +
            "\nAdditional source-specific observations:\n" + signalEvidence
        val cloud = CloudCoachClient()
        if (!cloud.configured || !allowed(context)) return null
        val module=com.otidotid.alke.ai.AutomaticAiBudget.Module.BREATHING
        val key=com.otidotid.alke.ai.AutomaticAiBudget.fingerprint("v732|"+data)
        com.otidotid.alke.ai.AutomaticAiBudget.cached(context,module,key)?.let { parseSections(it)?.let { parsed -> return parsed } }
        if (com.otidotid.alke.ai.AutomaticAiBudget.remaining(context,module) > 0) return null
        return try {
            val result = cloud.ask(
                context = context, conversationId = null,
                question = "Decide the final exploratory breathing screening interpretation from the supplied actual observations, even with less than 50% coverage. Return exactly three lines: EVIDENCE: LOW_DISTURBANCE, COMBINED_DISTURBANCE or INSUFFICIENT (one token); HYPOPNEA: concise interpretation; APNEA: concise interpretation. LOW_DISTURBANCE describes observed low CVHR disturbance without conflicting positive support. COMBINED_DISTURBANCE describes measured elevated/high combined CVHR or supported vendor disturbance evidence. INSUFFICIENT if recorded data cannot discriminate. You may estimate qualitative observed tendencies with partial data and explain what extra evidence would improve the result, but cannot impute missing events, forecast apnea/hypopnea occurrence, or claim unobserved time was normal. No reliable distinction of partial versus complete airflow loss from these sensors. Do not assign a hypopnea subtype, count, AHI, ODI, disease probability or diagnosis. Explain actual oxygen, breathing and pulse observations, separating measurement from inference. Zero recorded samples is not zero events. Do not assume the device was removed. Keep each explanation under 90 words. No treatment advice.",
                recentMessages = emptyList(), healthContext = data,
                systemPrompt = "ALKE Sleep Breathing Insight. Select and explain the final exploratory screening interpretation using only this module's measured evidence. The app validates measured support and displays completeness separately. Never change measurements or scores. CVHR is an exploratory combined disturbance proxy. Distinguish unavailable data from low risk. No other health context or conversation memory.",
                isolatedContext = true, personalDataConsent = true,
                beforeDispatch = { allowed(context) && com.otidotid.alke.ai.AutomaticAiBudget.reserve(context,module) },
            ).answer
            if (allowed(context)) parseSections(result)?.also { com.otidotid.alke.ai.AutomaticAiBudget.save(context,module,key,result) } else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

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

    fun allowed(context: Context): Boolean =
        AiKeyStore.readConsent(context) && AlkePrefs.coachEnabled(context) && AlkePrefs.coachSignals(context)

    internal fun evidence(day: LocalDate, a: SleepHypopneaRiskEngine.Assessment,
                          history: List<Pair<LocalDate, SleepHypopneaRiskEngine.Assessment>>): String {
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
            "Exploratory CVHR breathing-disturbance screening category: ${apneaLabel(a)}",
            "Hypopnea-specific category: not distinguishable; airflow and clinical event labels unavailable.",
            "CVHR patterns per observed hour: ${a.cvhrPatternsPerHour?.takeIf { it.isFinite() } ?: "unavailable"}; NOT AHI.",
            "Observed pulse minutes: ${a.validMinutes}; source: ${a.source ?: "unknown"}; actual R-R used: ${a.usedRr}.",
            "Supporting recorded oxygen samples: ${a.spo2Samples}; breathing-rate samples: ${a.respiratorySamples}. Counts only, no values or waveform. Zero means no supporting observations, not zero events.",
            "7-day screening history: " + summary(bounded.filter { !it.first.isBefore(day.minusDays(6)) }),
            "14-day screening history: " + summary(bounded),
            "Missing nights are not normal nights. Categories are unvalidated wearable proxies, not clinical apnea or hypopnea diagnoses."
        ).joinToString("\n")
    }

    suspend fun explain(context: Context, wakeTs: Long, a: SleepHypopneaRiskEngine.Assessment, signalEvidence: String = "", recordedHistory: List<SleepBreathingHistory.Night> = emptyList()): String? {
        if (!allowed(context) || wakeTs <= 0L) return null
        val day = java.time.Instant.ofEpochSecond(wakeTs).atZone(ZoneId.systemDefault()).toLocalDate()
        val history = recordedHistory.mapNotNull { row -> row.screening?.let { row.day to it } }
        val data = evidence(day, a, history) + "\n" + SleepBreathingHistory.describe(day, recordedHistory) +
            "\nAdditional source-specific observations:\n" + signalEvidence
        val cloud = CloudCoachClient()
        if (!cloud.configured || !allowed(context)) return null
        return try {
            val result = cloud.ask(
                context = context, conversationId = null,
                question = "Explain the selected completed sleep breathing screening in 3 to 5 concise, plain-language sentences. Start with what this night's result means for the user, then compare the actual dated 7/14-day sleep history and assessed-night history separately if evidence supports it; never say only one day of sleep data exists merely because only one night has a CVHR assessment, then give a practical next step if warranted. Prioritize personal interpretation over sensor descriptions; do not recite the method or list sensors. Mention the limitation briefly. Interpret only supplied evidence. Do not diagnose, classify individual apnea or hypopnea, estimate AHI, or invent oxygen values. Interpret sampled oxygen and breathing-rate summaries only as observations, not continuous coverage or respiratory events. If data are inadequate, say so; a low signal cannot exclude sleep apnea.",
                recentMessages = emptyList(), healthContext = data,
                systemPrompt = "ALKE Sleep Breathing Insight. Explain only this module's explicit evidence. Never set or change scores. CVHR is an exploratory combined disturbance proxy. Distinguish unavailable data from low risk. No other health context or conversation memory.",
                isolatedContext = true, personalDataConsent = true,
            ).answer
            if (allowed(context)) AlkeSynthesisAi.clean(result).takeIf { it.isNotBlank() } else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

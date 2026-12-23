package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.analytics.HeartRhythmEngine
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.protocol.StandardHrContact
import com.otidotid.alke.ai.AiKeyStore
import com.otidotid.alke.ai.CloudCoachClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.ZoneId

/** Single-source pulse screening. No synthetic intervals from HR/HRV summaries. */
internal object HeartRhythmData {
    private const val CHUNK = 14400L
    internal fun validSleepWindow(start: Long, end: Long): Boolean =
        start > 0 && end - start in 3L*3600L..16L*3600L

    suspend fun read(repo: WhoopRepository, activeId: String, start: Long, end: Long): HeartRhythmEngine.Summary =
        withContext(Dispatchers.IO) {
            if (!validSleepWindow(start,end)) return@withContext HeartRhythmEngine.Summary(start,end,emptyList())
            val all = mutableListOf<HeartRhythmEngine.Window>()
            val reports = mutableListOf<String>()
            val pulseObservations = mutableListOf<HeartRhythmEngine.PulseObservation>()
            var measuredIntervals = 0
            var helioRecordedInput = false
            val pulseMinutes = mutableListOf<HeartRhythmEngine.PulseMinute>()
            for (id in repo.recordedPulseSourceIds(start,end)) {
                // Descriptive pulse observations remain useful when an ordered beat screen
                // cannot run. Never convert HR averages to synthetic intervals.
                val isHelio = id == com.otidotid.alke.helio.HelioLab.ID
                val sourceLabel = if (isHelio) "Helio" else "Wearable source ${id.hashCode().toUInt().toString(16)}"
                val hr = repo.hrBucketsForDevice(id,start,end-1,60L)
                    .filter { it.avgBpm in 30.0..220.0 && it.minBpm in 30.0..220.0 && it.maxBpm in 30.0..220.0 }
                pulseMinutes += hr.map { HeartRhythmEngine.PulseMinute(it.bucket / 60L, it.avgBpm, it.minBpm, it.maxBpm) }
                if (hr.isNotEmpty()) {
                    if (isHelio) helioRecordedInput = true
                    pulseObservations += HeartRhythmEngine.PulseObservation(sourceLabel,
                        hr.distinctBy { it.bucket }.size, hr.minOf { it.minBpm }, hr.maxOf { it.maxBpm })
                }
                val source = sourceLabel
                val events = repo.stepWearEvents(id,start,end-1,65000)
                    .map { event -> HeartRhythmEngine.WearEvidence(event.ts, when {
                        event.kind.startsWith("WRIST_ON(") -> true
                        event.kind.startsWith("WRIST_OFF(") -> false
                        else -> null
                    }) }.toMutableList()
                // Standard BLE sensor-contact evidence is another measured wear source.
                // Unsupported contact does not imply off-body. Reset and contradictory
                // evidence invalidate the window, and no Bluetooth link is treated as wear.
                val contacts = try { repo.standardHrContacts(id,start,end-1,65000) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { emptyList() }
                for (contact in contacts) {
                    val worn = when (contact.contact) {
                        StandardHrContact.SUPPORTED_DETECTED -> true
                        StandardHrContact.SUPPORTED_NOT_DETECTED -> false
                        else -> continue
                    }
                    events += HeartRhythmEngine.WearEvidence(contact.ts,worn)
                }
                var beatCount = 0
                var motionCount = 0
                var eligibleCount = 0
                var unknownContactEligible = 0
                val rejected = linkedMapOf<String,Int>()
                var from = start
                while (from < end) {
                    currentCoroutineContext().ensureActive()
                    val to = minOf(from+CHUNK,end)
                    val rr = repo.hypopneaRrForSource(activeId,id,from,to-1)
                    beatCount += rr.size
                    measuredIntervals += rr.size
                    if (isHelio && rr.isNotEmpty()) helioRecordedInput = true
                    if (rr.isNotEmpty()) {
                        val gravity = repo.gravitySamplesForDevice(id,from,to-1,65000)
                        motionCount += gravity.size
                        val rrGroups = rr.groupBy { (it.ts / HeartRhythmEngine.WINDOW)*HeartRhythmEngine.WINDOW }
                        val motionGroups = gravity.groupBy { (it.ts / HeartRhythmEngine.WINDOW)*HeartRhythmEngine.WINDOW }
                        for ((ts,beats) in rrGroups) {
                            // Evaluate every source by actual signal quality; explicit off-body vetoes.
                            if (ts < from || ts+HeartRhythmEngine.WINDOW > to) continue
                            val worn = HeartRhythmEngine.wearState(ts,ts+HeartRhythmEngine.WINDOW,events)
                            HeartRhythmEngine.evaluate(ts,source,beats,motionGroups[ts].orEmpty(),worn) { reason ->
                                rejected[reason] = (rejected[reason] ?: 0) + 1
                            }?.let { all += it; eligibleCount++; if (worn == null) unknownContactEligible++ }
                        }
                    }
                    from = to
                }
                reports += "$source: $beatCount recorded intervals; $motionCount motion records alongside interval chunks; $eligibleCount eligible windows ($unknownContactEligible with unknown contact, not inferred off-body); " +
                    if (beatCount == 0) "no measured intervals returned by scoring reader" else rejected.entries.sortedByDescending { it.value }.joinToString { "${it.key}: ${it.value} windows" }.ifBlank { "no rejected candidate windows" }
            }
            HeartRhythmEngine.Summary(start,end,HeartRhythmEngine.resolve(all),reports,pulseObservations,measuredIntervals,HeartRhythmEngine.pulseTrend(pulseMinutes),helioRecordedInput)
        }

    fun allowed(context: Context) = AiKeyStore.readConsent(context) &&
        AlkePrefs.coachEnabled(context) && AlkePrefs.coachSignals(context)

    fun evidence(summary: HeartRhythmEngine.Summary): String {
        val zone = ZoneId.systemDefault()
        val label = Instant.ofEpochSecond(summary.to).atZone(zone).toLocalDateTime().toString()
        val times = summary.windows.filter { it.pattern != HeartRhythmEngine.Pattern.LOW }
            .takeLast(12).joinToString(", ") {
                "${Instant.ofEpochSecond(it.start).atZone(zone).toLocalDateTime()}: ${it.pattern.name} (${it.source})"
            }
        return "Completed main sleep session from ${Instant.ofEpochSecond(summary.from).atZone(zone).toLocalDateTime()} through $label; status=${summary.status.label}; " +
            "Local screening candidate=${summary.displayStatus}; detail=${summary.displayDetail}; measured eligible rhythm coverage=${summary.rhythmCoverage * 100.0}%; 50% is an assessment-completeness threshold only; partial measured windows may inform a limited screening interpretation, not a probability or accuracy. " +
            "Helio recorded input=${summary.helioRecordedInput}; Helio rhythm assessment limited=${summary.helioLimitedRhythm}. " +
            "measured pulse trend=${summary.pulseTrend?.description(((summary.to-summary.from)/60L).toInt()) ?: "no valid HR minute bins"}; " +
            "usable stationary signal minutes=${summary.analyzedMinutes}/${(summary.to-summary.from)/60L}; " +
            "high irregularity windows=${summary.irregularCount}; ambiguous windows=${summary.ambiguousCount}; " +
            "Original Rhythm descriptive corroboration (same accepted beat windows, not independent evidence or a condition label): ${summary.windows.mapNotNull { it.legacyRegularity }.groupingBy { it.name }.eachCount()}; do not use this to upgrade the local candidate. " +
            "longest consecutive high irregularity minutes on same source=${summary.longestIrregularMinutes}; " +
            "AF-like matching windows=${summary.afLikeCount}; longest adjacent AF-like windows on one source=${summary.longestAfLikeMinutes} minutes; " +
            "experimental Dash RR pattern: eligible windows=${summary.dashEligibleWindows}, eligible observed minutes=${summary.dashEligibleMinutes}, " +
            "matching windows=${summary.dashMatchingWindows}, matching observed minutes=${summary.dashMatchingMinutes}, " +
            "longest adjacent same-source matching minutes=${summary.longestDashMatchingMinutes}; " +
            "criterion: 128 measured intervals, normalized RMSSD >0.10, turning-point ratio >0.54 and <0.77, normalized entropy >0.70; " +
            "at least half of raw AND locally filtered blocks match; five-minute buckets with at least four measured minutes, no explicit off-body evidence, measured stationary motion and interval integrity checks; contact may be unknown. " +
            "This is an experimental pattern, not a diagnosis, AF burden, probability or validated subtype. Zero matches with zero eligible windows means NOT ASSESSED. " +
            "recent flagged windows: ${times.ifBlank { "none observed" }}. Unobserved time is unknown. Source input audit: ${summary.inputReport.joinToString(" | ")}. Descriptive pulse observations, not confirmed wear or rhythm classifications, per source (may overlap, never sum): ${summary.pulseObservations.joinToString { "${it.source}: ${it.observedMinutes} recorded minute bins, measured HR range ${it.minBpm}-${it.maxBpm} bpm" }}."
    }

    enum class NormalizedEvidence { REGULAR, IRREGULAR, AF_LIKE, INSUFFICIENT }
    data class Explanation(val normalized: NormalizedEvidence, val text: String)

    internal fun parseExplanation(raw: String): Explanation? {
        val cleaned = raw.replace("**", "").trim()
        val line = cleaned.lineSequence().firstOrNull()?.trim().orEmpty()
        if (!line.startsWith("EVIDENCE:", ignoreCase = true)) return null
        val token = line.substringAfter(':').trim().uppercase(java.util.Locale.ROOT)
        val normalized = NormalizedEvidence.values().firstOrNull { it.name == token } ?: return null
        val body = AlkeSynthesisAi.clean(cleaned.substringAfter('\n', "").trim())
        if (body.isBlank() || body.length > 1200) return null
        return Explanation(normalized, body)
    }

    // Never accept an AI-upgraded rhythm label unsupported by measured beats.
    internal fun finalCategory(summary: HeartRhythmEngine.Summary, normalized: NormalizedEvidence?): String {
        val local = summary.displayStatus
        if (normalized == null || local == "-" || local == "Limited Assessment") return local
        val expected = when (local) {
            "Normal" -> NormalizedEvidence.REGULAR
            "Arrhythmia" -> NormalizedEvidence.IRREGULAR
            "AFib" -> NormalizedEvidence.AF_LIKE
            else -> NormalizedEvidence.INSUFFICIENT
        }
        return if (normalized == expected) local else "Limited Assessment"
    }

    // AI selects the interpretation of available measured windows, even below
    // 50% coverage. Completeness is independent and cannot be upgraded by AI.
    // Mean HR/HRV alone cannot establish an arrhythmia or its absence.
    internal fun aiCategory(summary: HeartRhythmEngine.Summary, normalized: NormalizedEvidence?): String {
        if (!summary.hasRecordedInput) return "No Data"
        if (normalized == null) return "Not Assessed"
        val high = summary.windows.any { it.pattern == HeartRhythmEngine.Pattern.HIGH ||
            it.pattern == HeartRhythmEngine.Pattern.AF_LIKE || it.afEvidence?.matches == true }
        val low = summary.windows.isNotEmpty() && summary.windows.all { it.pattern == HeartRhythmEngine.Pattern.LOW && it.afEvidence?.matches != true }
        return when (normalized) {
            NormalizedEvidence.REGULAR -> if (low) "No Arrhythmia Detected" else "Not Assessed"
            NormalizedEvidence.IRREGULAR, NormalizedEvidence.AF_LIKE -> if (high) "Arrhythmia Risk" else "Not Assessed"
            NormalizedEvidence.INSUFFICIENT -> "Not Assessed"
        }
    }

    suspend fun explain(context: Context, current: HeartRhythmEngine.Summary): Explanation? {
        if (!allowed(context)) return null
        val client = CloudCoachClient()
        if (!client.configured) return null
        val text = evidence(current)
        val module=com.otidotid.alke.ai.AutomaticAiBudget.Module.RHYTHM
        val key=com.otidotid.alke.ai.AutomaticAiBudget.fingerprint("v732|"+text)
        com.otidotid.alke.ai.AutomaticAiBudget.cached(context,module,key)?.let { parseExplanation(it)?.let { parsed -> return parsed } }
        if (com.otidotid.alke.ai.AutomaticAiBudget.remaining(context,module) > 0) return null
        return try {
            val response = client.ask(context=context,conversationId=null,recentMessages=emptyList(),
                healthContext=text,
                question="You decide the final exploratory interpretation of the available evidence, even below 50% coverage. Return first line EVIDENCE: REGULAR, IRREGULAR, AF_LIKE or INSUFFICIENT, then 2 to 4 concise sentences. REGULAR describes only measured eligible low-pattern beat windows without conflicting findings; it cannot exclude arrhythmia. IRREGULAR describes measured high irregularity patterns; AF_LIKE describes measured matching experimental patterns, not diagnosed AFib. INSUFFICIENT if the observations cannot discriminate rhythm, including HR-only recordings. Do not require 50% coverage to describe a measured pattern. Estimate qualitative tendencies from actual partial observations, distinguish observed from inferred, and never extrapolate missing beats, event counts, disease risk or a forecast of arrhythmia. A limited assessment must not be stated as a complete night result. For Helio with insufficient rhythm evidence, summarize the available pulse data and explain that WHOOP with sufficient genuine RR and motion can provide more informative screening. Never assume device removal, invent measurements or make a validated accuracy comparison. Use only this completed sleep session. No diagnosis or treatment advice.",
                beforeDispatch = { allowed(context) && com.otidotid.alke.ai.AutomaticAiBudget.reserve(context,module) },
                systemPrompt="ALKE Heart Rhythm exploratory PPG-derived pulse screening. Interpret only supplied evidence. The user approved Dash for exploratory pattern display using a revised 60% retrospective specificity acceptance floor for five-minute windows and the MITDB ectopy challenge only. This is a product research acceptance decision, not a clinical threshold, independent validation, or a change to the detection algorithm. The selected Dash adaptation failed the original internal 95% specificity gate; sensitivity, coverage, abstentions and paired results must not be assumed to pass. AFIB_SCREEN_VALIDATED remains false. The evidence comes from retrospective ECG reference datasets, not the user's ALKE backup. Retrospective ECG benchmark run 49087433852: eligible five-minute specificity AFDB 1398/1530 (91.4%), MITDB 168/222 (75.7%), LTAFDB 8674/9563 (90.7%); with annotated ectopy MITDB 104/158 (65.8%). These are dataset-level metrics, not this user's risk, predictive value, wearable accuracy or a personalized probability. The ECG benchmark does not validate wearable PPG. Use experimental evidence only as a description of interval patterns. Do not change generic status, assert AFib, infer burden, or say AF is excluded. Explain limitations naturally and briefly; do not recite benchmark numbers unless requested. Return the allowed evidence token as your final exploratory interpretation plus explanation; the app validates that the interpretation has corresponding measured evidence and displays completeness independently. No other health context. No medical diagnosis.",
                isolatedContext=true,personalDataConsent=true).answer
            if (allowed(context)) parseExplanation(response)?.also { com.otidotid.alke.ai.AutomaticAiBudget.save(context,module,key,response) } else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

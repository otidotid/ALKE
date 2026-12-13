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
    private const val DAY = 86400L
    private const val CHUNK = 14400L
    fun anchor(now: Long = System.currentTimeMillis()/1000L): Long =
        (now / HeartRhythmEngine.WINDOW) * HeartRhythmEngine.WINDOW

    suspend fun read(repo: WhoopRepository, activeId: String, end: Long): HeartRhythmEngine.Summary =
        withContext(Dispatchers.IO) {
            val start = end - DAY
            val all = mutableListOf<HeartRhythmEngine.Window>()
            val reports = mutableListOf<String>()
            val pulseObservations = mutableListOf<HeartRhythmEngine.PulseObservation>()
            var measuredIntervals = 0
            val pulseMinutes = mutableListOf<HeartRhythmEngine.PulseMinute>()
            for (id in repo.recordedPulseSourceIds(start,end)) {
                // Descriptive pulse observations remain useful when an ordered beat screen
                // cannot run. Never convert HR averages to synthetic intervals.
                val sourceLabel = "Wearable source ${id.hashCode().toUInt().toString(16)}"
                val hr = repo.hrBucketsForDevice(id,start,end-1,60L)
                    .filter { it.avgBpm in 30.0..220.0 && it.minBpm in 30.0..220.0 && it.maxBpm in 30.0..220.0 }
                pulseMinutes += hr.map { HeartRhythmEngine.PulseMinute(it.bucket / 60L, it.avgBpm, it.minBpm, it.maxBpm) }
                if (hr.isNotEmpty()) {
                    pulseObservations += HeartRhythmEngine.PulseObservation(sourceLabel,
                        hr.distinctBy { it.bucket }.size, hr.minOf { it.minBpm }, hr.maxOf { it.maxBpm })
                }
                val source = sourceLabel
                val events = repo.stepWearEvents(id,start-14*DAY,end-1,65000)
                    .map { event -> HeartRhythmEngine.WearEvidence(event.ts, when {
                        event.kind.startsWith("WRIST_ON(") -> true
                        event.kind.startsWith("WRIST_OFF(") -> false
                        else -> null
                    }) }.toMutableList()
                // Standard BLE sensor-contact evidence is another measured wear source.
                // Unsupported contact does not imply off-body. Reset and contradictory
                // evidence invalidate the window, and no Bluetooth link is treated as wear.
                val contacts = try { repo.standardHrContacts(id,start-14*DAY,end-1,65000) }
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
            HeartRhythmEngine.Summary(start,end,HeartRhythmEngine.resolve(all),reports,pulseObservations,measuredIntervals,HeartRhythmEngine.pulseTrend(pulseMinutes))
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
        return "24h window ending $label; status=${summary.status.label}; " +
            "Displayed result=${summary.displayStatus}; detail=${summary.displayDetail}; measured eligible rhythm coverage=${summary.rhythmCoverage * 100.0}%; user-selected minimum coverage=50% of the 24h window; not a probability or accuracy. " +
            "measured pulse trend=${summary.pulseTrend?.description() ?: "no valid HR minute bins"}; " +
            "usable stationary signal minutes=${summary.analyzedMinutes}/1440; " +
            "high irregularity windows=${summary.irregularCount}; ambiguous windows=${summary.ambiguousCount}; " +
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

    suspend fun explain(context: Context, current: HeartRhythmEngine.Summary,
                        history: List<HeartRhythmEngine.Summary>): String? {
        if (!allowed(context)) return null
        val client = CloudCoachClient()
        if (!client.configured) return null
        val text = evidence(current) + "\nPrevious nonoverlapping 24h windows (up to 14 days total):\n" +
            history.joinToString("\n") { evidence(it) }
        return try {
            val response = client.ask(context=context,conversationId=null,recentMessages=emptyList(),
                healthContext=text,
                question="Explain the displayed measured result in 2 to 4 short sentences. Lead with what was observed and what it means, then briefly explain uncertainty. Headline AFib means recurrent exploratory AF-like pulse pattern; Arrhythmia means recurring nonspecific irregularity; Normal means no qualifying abnormal pattern in assessed segments only; dash means under 50% usable rhythm coverage or no supported categorical result; not necessarily absent HR. Explain actual coverage and any observed abnormal pattern even when the headline is a dash. Do not claim the device was removed. These are screening estimates, never diagnoses. If an AF-like match exists, call it an exploratory pattern only, not confirmed AFib. If only HR is available, interpret the measured rate range and mean as descriptive information, not a rhythm classification. When measured pulse trend is available but beat screening is insufficient, lead with the actual observed HR coverage, range and mean; explain rhythm type was not assessed. Never call HR averages regular or irregular rhythm, and never infer AFib from HR summaries. Use the merged pulse trend for overall coverage, not the sum of per-source minutes. REGULAR SIGNAL: no high or ambiguous patterns in eligible segments only; never infer the whole day is normal. IRREGULAR: describe observed recurrence and duration; many causes including ectopic beats and artifact are possible; never assign AFib. Use the same measured-signal criteria regardless of device brand. Unknown wear metadata is not evidence of device removal or confirmed wear. Explain the experimental Dash pattern separately from the generic rhythm status when actual eligible windows exist. A match describes irregular interval variability only; premature beats and sensor artifacts can produce false positives. If matching eligible windows recur, describe the actual observed duration and longest adjacent same-source run, not a diagnosis. If none match but eligible windows exist, say no matching pattern was observed in the assessed intervals only. If eligibility is absent despite recorded HR, explain that pulse data exist but beat-level evidence is insufficient; do not imply the device was removed. Never treat the 60% acceptance floor or benchmark specificity as personal risk or confidence. A nonmatch does not rule out AF. If zero eligible windows, say the experimental pattern was not assessed rather than no AF was found. State actual recurrence and coverage without extrapolating to the full day. Do not label any match as AFib or assign a probability. CANNOT DETERMINE: explain isolated or ambiguous patterns, disagreement, insufficient persistence or recorded HR/beat inputs that did not pass rhythm screening. Use the actual pulse observations as descriptive context, not evidence of a rhythm type. Do not say all data are missing. INSUFFICIENT SIGNAL: explain restricted usable coverage, not absence of irregularity. Compare actual 7/14-day observed windows when supported, explicitly noting missing coverage and source changes. No diagnosis, probability of AF, treatment or consultation advice; UI has separate footer. Do not invent data.",
                systemPrompt="ALKE Heart Rhythm exploratory PPG-derived pulse screening. Interpret only supplied evidence. The user approved Dash for exploratory pattern display using a revised 60% retrospective specificity acceptance floor for five-minute windows and the MITDB ectopy challenge only. This is a product research acceptance decision, not a clinical threshold, independent validation, or a change to the detection algorithm. The selected Dash adaptation failed the original internal 95% specificity gate; sensitivity, coverage, abstentions and paired results must not be assumed to pass. AFIB_SCREEN_VALIDATED remains false. The evidence comes from retrospective ECG reference datasets, not the user's ALKE backup. Retrospective ECG benchmark run 49087433852: eligible five-minute specificity AFDB 1398/1530 (91.4%), MITDB 168/222 (75.7%), LTAFDB 8674/9563 (90.7%); with annotated ectopy MITDB 104/158 (65.8%). These are dataset-level metrics, not this user's risk, predictive value, wearable accuracy or a personalized probability. The ECG benchmark does not validate wearable PPG. Use experimental evidence only as a description of interval patterns. Do not change generic status, assert AFib, infer burden, or say AF is excluded. Explain limitations naturally and briefly; do not recite benchmark numbers unless requested. Never set or change the status. No other health context. No medical diagnosis.",
                isolatedContext=true,personalDataConsent=true).answer
            if (allowed(context)) AlkeSynthesisAi.clean(response).takeIf { it.isNotBlank() } else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

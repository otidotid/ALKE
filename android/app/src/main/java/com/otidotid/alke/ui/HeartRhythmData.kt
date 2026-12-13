package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.analytics.HeartRhythmEngine
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.helio.HelioLab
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
            for (id in repo.hypopneaSourceIds(activeId).distinct()) {
                // Helio's historical driver currently has no verified beat sequence and
                // corresponding motion timeline. HR or HRV alone is not a substitute.
                if (id == HelioLab.ID) continue
                val family = if (id.startsWith("whoop", ignoreCase = true) || id.startsWith("my-whoop")) "WHOOP" else "Wearable"
                val source = "$family beat source ${id.hashCode().toUInt().toString(16)}"
                val events = repo.stepWearEvents(id,start-14*DAY,end-1,65000).sortedBy { it.ts }
                var from = start
                while (from < end) {
                    currentCoroutineContext().ensureActive()
                    val to = minOf(from+CHUNK,end)
                    val rr = repo.hypopneaRrForSource(activeId,id,from,to-1)
                    if (rr.isNotEmpty()) {
                        val gravity = repo.gravitySamplesForDevice(id,from,to-1,65000)
                        val rrGroups = rr.groupBy { (it.ts / HeartRhythmEngine.WINDOW)*HeartRhythmEngine.WINDOW }
                        val motionGroups = gravity.groupBy { (it.ts / HeartRhythmEngine.WINDOW)*HeartRhythmEngine.WINDOW }
                        for ((ts,beats) in rrGroups) {
                            // Confirm recorded on-wrist; clock reset or unknown is not a positive contact.
                            if (ts < from || ts+HeartRhythmEngine.WINDOW > to) continue
                            val last = events.lastOrNull { it.ts <= ts }
                            val worn = last?.kind?.startsWith("WRIST_ON(") == true &&
                                events.none { it.ts > ts && it.ts < ts+HeartRhythmEngine.WINDOW &&
                                    !it.kind.startsWith("WRIST_ON(") }
                            HeartRhythmEngine.evaluate(ts,source,beats,motionGroups[ts].orEmpty(),worn)
                                ?.let { all += it }
                        }
                    }
                    from = to
                }
            }
            HeartRhythmEngine.Summary(start,end,HeartRhythmEngine.resolve(all))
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
            "usable stationary worn minutes=${summary.analyzedMinutes}/1440; " +
            "high irregularity windows=${summary.irregularCount}; ambiguous windows=${summary.ambiguousCount}; " +
            "longest consecutive high irregularity minutes on same source=${summary.longestIrregularMinutes}; " +
            "AF-like matching windows=${summary.afLikeCount}; longest adjacent AF-like windows on one source=${summary.longestAfLikeMinutes} minutes; " +
            "recent flagged windows: ${times.ifBlank { "none observed" }}. Unobserved time is unknown."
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
                question="Explain this exact Heart Rhythm status in 2 to 4 short sentences. REGULAR SIGNAL: no high or ambiguous patterns in eligible segments only; never infer the whole day is normal. IRREGULAR: describe observed recurrence and duration; many causes including ectopic beats and artifact are possible; never assign AFib. POSSIBLE AFIB: explain that consecutive eligible windows matched the experimental 128-beat variability, turning-point and entropy criteria before and after local ectopy filtering. State observed recurrence and coverage, not a diagnosis or probability. Ectopy and artifacts may still mimic AF. CANNOT DETERMINE: explain isolated or ambiguous patterns, disagreement or insufficient persistence; do not say all data are missing. INSUFFICIENT SIGNAL: explain restricted usable coverage, not absence of irregularity. Compare actual 7/14-day observed windows when supported, explicitly noting missing coverage and source changes. No diagnosis, probability of AF, treatment or consultation advice; UI has separate footer. Do not invent data.",
                systemPrompt="ALKE Heart Rhythm exploratory PPG-derived pulse screening. Interpret only supplied evidence. The experimental AF-like rule uses published ECG-derived criteria adapted for PPG; it is not device-validated and cannot establish or exclude AF. Never set or change the status. No other health context. No medical diagnosis.",
                isolatedContext=true,personalDataConsent=true).answer
            if (allowed(context)) AlkeSynthesisAi.clean(response).takeIf { it.isNotBlank() } else null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

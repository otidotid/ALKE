package com.otidotid.alke.analytics

import com.otidotid.alke.data.RrInterval
import com.otidotid.alke.data.GravitySample
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.ln

/**
 * Exploratory resting pulse irregularity screen, NOT an ECG AF classifier.
 * Dash et al. (2009), PMID 19533358: interval variability, turning points, entropy.
 * Fitbit Heart Study (2022), PMID 36148649: stationary 5-minute tachograms.
 * The ALKE feature definitions, gates and operating cutoffs below are engineering
 * heuristics, not a reproduction of either validated algorithm.
 */
internal object HeartRhythmEngine {
    const val WINDOW = 300L
    // Reference benchmark 49082056722 failed specificity. Candidate stays inactive
    // in user-facing classification until independent validation and review.
    private const val AFIB_SCREEN_VALIDATED = false
    enum class Status(val label: String) {
        REGULAR("REGULAR SIGNAL"), IRREGULAR("IRREGULAR"), POSSIBLE_AFIB("POSSIBLE AFIB"),
        CANNOT_DETERMINE("CANNOT DETERMINE"), INSUFFICIENT("INSUFFICIENT SIGNAL")
    }
    enum class Pattern { LOW, HIGH, AF_LIKE, AMBIGUOUS }
    data class Features(val nrmssd: Double, val turningRatio: Double, val entropy: Double)
    data class Window(val start: Long, val source: String, val pattern: Pattern, val features: Features, val afEvidence: AfibScreen.Evidence? = null)
    /** Descriptive measured HR is NOT a rhythm classifier. Keep observed pulse coverage
     * separate from eligible ordered-beat coverage, including for Helio. */
    data class PulseObservation(val source: String, val observedMinutes: Int, val minBpm: Double, val maxBpm: Double)
    data class Summary(val from: Long, val to: Long, val windows: List<Window>, val inputReport: List<String> = emptyList(),
                       val pulseObservations: List<PulseObservation> = emptyList(), val measuredIntervals: Int = 0) {
        val hasRecordedInput get() = measuredIntervals > 0 || pulseObservations.any { it.observedMinutes > 0 }
        val analyzedMinutes get() = windows.size * 5
        val irregularCount get() = windows.count { it.pattern == Pattern.HIGH || it.pattern == Pattern.AF_LIKE }
        val ambiguousCount get() = windows.count { it.pattern == Pattern.AMBIGUOUS }
        val afLikeCount get() = windows.count { it.pattern == Pattern.AF_LIKE }
        val longestIrregularMinutes get() = longest { it == Pattern.HIGH || it == Pattern.AF_LIKE }
        val longestAfLikeMinutes get() = longest { it == Pattern.AF_LIKE }
        private fun longest(qualifies: (Pattern) -> Boolean): Int {
            var run = 0
            var best = 0
            var previous: Window? = null
            for (w in windows.sortedBy { it.start }) {
                run = if (!qualifies(w.pattern)) 0
                else if (previous != null && qualifies(previous.pattern) && previous.source == w.source &&
                    w.start - previous.start == WINDOW) run + 1 else 1
                best = maxOf(best, run)
                previous = w
            }
            return best * 5
        }
        val status get() = when {
            longestAfLikeMinutes >= 10 && AFIB_SCREEN_VALIDATED -> Status.POSSIBLE_AFIB
            longestIrregularMinutes >= 10 -> Status.IRREGULAR
            irregularCount > 0 || ambiguousCount > 0 -> Status.CANNOT_DETERMINE
            analyzedMinutes >= 30 -> Status.REGULAR
            else -> Status.INSUFFICIENT
        }
    }

    fun features(intervals: List<Int>): Features? {
        if (intervals.size < 100 || intervals.any { it !in 250..2200 }) return null
        val mean = intervals.average()
        val diffs = intervals.zipWithNext { a,b -> (b-a).toDouble() }
        val rmssd = sqrt(diffs.map { it*it }.average()) / mean
        val turns = diffs.zipWithNext().count { (a,b) -> a*b < 0.0 }.toDouble() / (diffs.size-1)
        // Fixed relative-width bins of normalized successive intervals; descriptive entropy.
        val counts = IntArray(16)
        intervals.forEach { v ->
            val bin = (((v / mean - 0.6) / 0.05).toInt()).coerceIn(0,15)
            counts[bin]++
        }
        val entropy = -counts.filter { it > 0 }.sumOf { n ->
            val p = n.toDouble()/intervals.size
            p*ln(p)
        } / ln(16.0)
        return Features(rmssd, turns, entropy)
    }

    /** Require chronological genuine intervals, time-span consistency, and no flagged beats.
     * Never remove individual anomalous beats then join their neighbours. */
    fun evaluate(start: Long, source: String, beats: List<RrInterval>,
                 motion: List<GravitySample>, worn: Boolean, rejected: (String) -> Unit = {}): Window? {
        fun reject(reason: String): Window? { rejected(reason); return null }
        if (!worn) return reject("wear unconfirmed or off-body")
        val end = start + WINDOW
        val rows = beats.filter { it.ts in start until end }
        if (rows.size < 100) return reject("too few measured intervals")
        if (rows.any { it.tsSuspect == 1 || it.rrMs !in 250..2200 }) return reject("flagged or implausible interval")
        // Repository already selects one transport. Reject ambiguous mixed channels and order.
        if (rows.map { it.srcChannel }.distinct().size > 1) return reject("mixed interval transport")
        if (rows.zipWithNext().any { (a,b) -> b.ts < a.ts || b.ts-a.ts > 3 }) return reject("interval timestamp gap or disorder")
        if (rows.groupBy { it.ts }.values.any { group ->
                group.size > 1 && group.map { it.ord ?: it.seq }.distinct().size != group.size
            }) return reject("ambiguous within-second beat order")
        val ordered = rows.sortedWith(compareBy<RrInterval> { it.ts }.thenBy { it.ord ?: it.seq })
        if (ordered.first().ts > start+5 || ordered.last().ts < end-6) return reject("incomplete five-minute recording")
        val elapsed = (ordered.last().ts-ordered.first().ts).toDouble()
        val intervalSec = ordered.drop(1).sumOf { it.rrMs.toLong() } / 1000.0
        if (abs(intervalSec-elapsed) > 0.10*elapsed) return reject("beat-time inconsistent with elapsed time")
        val m = motion.filter { it.ts in start until end && it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
            .distinctBy { it.ts }.sortedBy { it.ts }
        if (m.size < 240) return reject("insufficient motion coverage")
        val changes = m.zipWithNext().filter { (a,b) -> b.ts-a.ts == 1L }
            .map { (a,b) -> sqrt((b.x-a.x)*(b.x-a.x)+(b.y-a.y)*(b.y-a.y)+(b.z-a.z)*(b.z-a.z)) }
        if (changes.size < 220) return reject("motion timestamp gaps")
        if (changes.count { it > 0.05 }.toDouble()/changes.size > 0.05 ||
            m.count { (it.dynAccel ?: 0.0) > 0.10 }.toDouble()/m.size > 0.05) return reject("movement exceeds stillness gate")
        val f = features(ordered.map { it.rrMs }) ?: return reject("interval features unavailable")
        val afEvidence = AfibScreen.evaluate(ordered.map { it.rrMs })
        // Experimental AF-like evidence is stronger than generic variability. It is not a diagnosis.
        val pattern = when {
            afEvidence?.matches == true -> Pattern.AF_LIKE
            f.nrmssd >= 0.12 && f.entropy >= 0.55 && f.turningRatio in 0.45..0.85 -> Pattern.HIGH
            f.nrmssd < 0.08 && f.entropy < 0.45 -> Pattern.LOW
            else -> Pattern.AMBIGUOUS
        }
        return Window(start, source, pattern, f, afEvidence)
    }

    /** One time window, one physical source. Prefer conservative uncertainty when sources disagree. */
    fun resolve(candidates: List<Window>): List<Window> =
        candidates.groupBy { it.start }.toSortedMap().values.map { group ->
            val first = group.first()
            if (group.any { it.pattern != first.pattern }) first.copy(pattern = Pattern.AMBIGUOUS, afEvidence = null)
            else first
        }
}

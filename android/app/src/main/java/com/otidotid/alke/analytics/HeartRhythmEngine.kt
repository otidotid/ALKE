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
    // Both candidates failed specificity. Dash selected for exploratory evidence only.
    // Candidate stays inactive
    // in user-facing classification until independent validation and review.
    internal const val AFIB_SCREEN_VALIDATED = false
    // Review-only engineering tolerance: accept >=4 measured minutes of a five-minute
    // bucket. Keep actual duration, interval checks and proportional motion coverage.
    private const val MIN_OBSERVED_SECONDS = 240L
    enum class Status(val label: String) {
        REGULAR("REGULAR SIGNAL"), IRREGULAR("IRREGULAR"), POSSIBLE_AFIB("POSSIBLE AFIB"),
        CANNOT_DETERMINE("CANNOT DETERMINE"), INSUFFICIENT("INSUFFICIENT SIGNAL")
    }
    enum class Pattern { LOW, HIGH, AF_LIKE, AMBIGUOUS }
    data class Features(val nrmssd: Double, val turningRatio: Double, val entropy: Double)
    data class Window(val start: Long, val source: String, val pattern: Pattern, val features: Features, val afEvidence: AfibScreen.Evidence? = null,
                      val observedStart: Long = start, val observedEnd: Long = start + WINDOW,
                      val legacyRegularity: RhythmRegularity? = null) {
        val observedSeconds get() = (observedEnd - observedStart).coerceIn(0L, WINDOW)
    }
    data class WearEvidence(val ts: Long, val worn: Boolean?)
    fun confirmedWear(start: Long, end: Long, events: List<WearEvidence>): Boolean {
        val latest = events.filter { it.ts <= start }.maxOfOrNull { it.ts } ?: return false
        if (events.filter { it.ts == latest }.any { it.worn != true }) return false
        return events.none { it.ts > start && it.ts < end && it.worn != true }
    }
    /** Unknown contact is not off-body. Strong measured beat and motion evidence
     * can support exploratory screening without a vendor wear event. Explicit
     * off-body or conflicting contact blocks the affected window. */
    fun wearState(start: Long, end: Long, events: List<WearEvidence>): Boolean? {
        val explicit = events.filter { it.ts <= start && it.worn != null }
        val latest = explicit.maxOfOrNull { it.ts }
        if (latest != null && explicit.any { it.ts == latest && it.worn == false }) return false
        if (events.any { it.ts > start && it.ts < end && it.worn == false }) return false
        return if (confirmedWear(start,end,events)) true else null
    }
    /** Descriptive measured HR is NOT a rhythm classifier. Keep observed pulse coverage
     * separate from eligible ordered-beat coverage, including for Helio. */
    data class PulseObservation(val source: String, val observedMinutes: Int, val minBpm: Double, val maxBpm: Double)
    /** Minute-level measured HR is descriptive, not beat-to-beat rhythm evidence.
     * Resolve overlaps deterministically by median of the available per-source averages;
     * only the observed minute is counted, not the number of reporting devices. */
    data class PulseMinute(val minute: Long, val average: Double, val minimum: Double, val maximum: Double)
    data class PulseTrend(val minutes: Int, val average: Double, val minimum: Double, val maximum: Double) {
        fun description(expectedMinutes: Int = 1440): String =
            "Pulse recorded in $minutes of $expectedMinutes minute bins. Observed HR range ${minimum.toInt()}–${maximum.toInt()} bpm; mean minute HR ${kotlin.math.round(average).toInt()} bpm. This describes heart rate, not rhythm type."
    }
    fun pulseTrend(samples: List<PulseMinute>): PulseTrend? {
        val valid = samples.filter { it.average in 30.0..220.0 && it.minimum in 30.0..220.0 &&
            it.maximum in 30.0..220.0 && it.minimum <= it.average && it.average <= it.maximum }
        if (valid.isEmpty()) return null
        val groups = valid.groupBy { it.minute }.values
        val mean = groups.map { group ->
            val values = group.map { it.average }.sorted()
            (values[(values.size-1)/2]+values[values.size/2])/2.0
        }.average()
        return PulseTrend(groups.size,mean,valid.minOf { it.minimum },valid.maxOf { it.maximum })
    }
    data class Summary(val from: Long, val to: Long, val windows: List<Window>, val inputReport: List<String> = emptyList(),
                       val pulseObservations: List<PulseObservation> = emptyList(), val measuredIntervals: Int = 0, val pulseTrend: PulseTrend? = null,
                       val helioRecordedInput: Boolean = false) {
        val helioLimitedRhythm get() = helioRecordedInput && displayStatus == "Limited Assessment"
        val hasRecordedInput get() = helioRecordedInput || windows.isNotEmpty() || pulseTrend != null || measuredIntervals > 0 || pulseObservations.any { it.observedMinutes > 0 }
        val analyzedMinutes get() = (windows.sumOf { it.observedSeconds } / 60L).toInt()
        val irregularCount get() = windows.count { it.pattern == Pattern.HIGH || (AFIB_SCREEN_VALIDATED && it.pattern == Pattern.AF_LIKE) }
        val ambiguousCount get() = windows.count { it.pattern == Pattern.AMBIGUOUS }
        val afLikeCount get() = windows.count { it.pattern == Pattern.AF_LIKE }
        // Exploratory evidence is separate from the validated-status gate.
        // Missing or conflicting candidate evidence is not a negative result.
        val dashEligibleWindows get() = windows.count { it.afEvidence?.assessable == true }
        val dashEligibleMinutes get() = (windows.filter { it.afEvidence?.assessable == true }
            .sumOf { it.observedSeconds } / 60L).toInt()
        val dashMatchingWindows get() = windows.count { it.afEvidence?.matches == true }
        val dashMatchingMinutes get() = (windows.filter { it.afEvidence?.matches == true }
            .sumOf { it.observedSeconds } / 60L).toInt()
        val longestDashMatchingMinutes get() = longestWindow { it.afEvidence?.matches == true }
        val longestIrregularMinutes get() = longest { it == Pattern.HIGH || (AFIB_SCREEN_VALIDATED && it == Pattern.AF_LIKE) }
        val longestAfLikeMinutes get() = longest { it == Pattern.AF_LIKE }
        private fun longest(qualifies: (Pattern) -> Boolean): Int = longestWindow { qualifies(it.pattern) }
        private fun longestWindow(qualifies: (Window) -> Boolean): Int {
            var run = 0L
            var best = 0L
            var previous: Window? = null
            for (w in windows.sortedBy { it.start }) {
                run = if (!qualifies(w)) 0L
                else if (previous != null && qualifies(previous) && previous.source == w.source &&
                    w.start - previous.start == WINDOW && w.observedStart - previous.observedEnd in 0L..3L)
                    run + w.observedSeconds else w.observedSeconds
                best = maxOf(best, run)
                previous = w
            }
            return (best / 60L).toInt()
        }
        /** Display the observed outcome, not a data availability message.
         * HR-only is explicitly not a rhythm or AF classification. */
        /** User-facing categories describe exploratory indications, never diagnoses.
         * Require recurrence for a positive indication. A dash means insufficient
         * discriminating evidence, not necessarily absent HR or an unworn device. */
        // Coverage is actual assessed beat time, not recorded mean HR minutes.
        // The 50% floor is a user-selected data rule, not diagnostic accuracy.
        val rhythmCoverage: Double get() = if (to > from)
            (windows.sumOf { it.observedSeconds }.toDouble() / (to-from)).coerceIn(0.0,1.0) else 0.0
        val displayStatus: String get() = when {
            !hasRecordedInput -> "-"
            rhythmCoverage < 0.50 -> "Limited Assessment"
            longestDashMatchingMinutes >= 10 -> "AFib"
            status == Status.IRREGULAR -> "Arrhythmia"
            status == Status.REGULAR && dashMatchingWindows == 0 -> "Normal"
            else -> "Limited Assessment"
        }
        val displayDetail: String get() = "Screening estimate"
        val status get() = when {
            longestAfLikeMinutes >= 10 && AFIB_SCREEN_VALIDATED -> Status.POSSIBLE_AFIB
            longestIrregularMinutes >= 10 -> Status.IRREGULAR
            irregularCount > 0 || ambiguousCount > 0 || afLikeCount > 0 -> Status.CANNOT_DETERMINE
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
                 motion: List<GravitySample>, worn: Boolean?, rejected: (String) -> Unit = {}): Window? {
        fun reject(reason: String): Window? { rejected(reason); return null }
        if (worn == false) return reject("explicit off-body or conflicting contact")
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
        val observedStart = ordered.first().ts
        val observedEnd = minOf(end, ordered.last().ts + 1L)
        val observedSeconds = observedEnd - observedStart
        if (observedSeconds < MIN_OBSERVED_SECONDS) return reject("less than four measured minutes")
        val elapsed = (ordered.last().ts-ordered.first().ts).toDouble()
        val intervalSec = ordered.drop(1).sumOf { it.rrMs.toLong() } / 1000.0
        if (abs(intervalSec-elapsed) > 0.10*elapsed) return reject("beat-time inconsistent with elapsed time")
        val m = motion.filter { it.ts in observedStart until observedEnd && it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
            .distinctBy { it.ts }.sortedBy { it.ts }
        if (m.size * 300L < observedSeconds * 240L) return reject("insufficient motion coverage")
        val changes = m.zipWithNext().filter { (a,b) -> b.ts-a.ts == 1L }
            .map { (a,b) -> sqrt((b.x-a.x)*(b.x-a.x)+(b.y-a.y)*(b.y-a.y)+(b.z-a.z)*(b.z-a.z)) }
        if (changes.size * 300L < observedSeconds * 220L) return reject("motion timestamp gaps")
        if (changes.count { it > 0.05 }.toDouble()/changes.size > 0.05 ||
            m.count { (it.dynAccel ?: 0.0) > 0.10 }.toDouble()/m.size > 0.05) return reject("movement exceeds stillness gate")
        val f = features(ordered.map { it.rrMs }) ?: return reject("interval features unavailable")
        val afEvidence = AfibScreen.evaluate(ordered.map { it.rrMs })
        // Experimental AF-like evidence is stronger than generic variability. It is not a diagnosis.
        val pattern = when {
            AFIB_SCREEN_VALIDATED && afEvidence?.matches == true -> Pattern.AF_LIKE
            f.nrmssd >= 0.12 && f.entropy >= 0.55 && f.turningRatio in 0.45..0.85 -> Pattern.HIGH
            f.nrmssd < 0.08 && f.entropy < 0.45 -> Pattern.LOW
            else -> Pattern.AMBIGUOUS
        }
        // Reuse the original Rhythm engine on the same quality-approved, ordered
        // beat data. Its descriptive result is corroboration, not a disease verdict.
        val raw = ordered.map { it.rrMs.toDouble() }
        val legacy = RhythmScreener.screenWindow(RhythmScreener.WindowInput(
            rrMs = raw, ts = ordered.map { it.ts.toInt() },
            motionStill = true, meanHR = 60000.0/raw.average())).label
        return Window(start, source, pattern, f, afEvidence, observedStart, observedEnd,
            legacy.takeUnless { it == RhythmRegularity.UNREADABLE })
    }

    /** One time window, one physical source. Prefer conservative uncertainty when sources disagree. */
    fun resolve(candidates: List<Window>): List<Window> =
        candidates.groupBy { it.start }.toSortedMap().values.map { group ->
            val first = group.first().let { window ->
                if (group.any { it.legacyRegularity != window.legacyRegularity }) window.copy(legacyRegularity = null) else window
            }
            if (group.any { it.pattern != first.pattern }) first.copy(pattern = Pattern.AMBIGUOUS, afEvidence = null, legacyRegularity = null)
            else if (group.any { it.afEvidence?.takeIf { e -> e.assessable }?.matches != first.afEvidence?.takeIf { e -> e.assessable }?.matches })
                first.copy(afEvidence = null)
            else first
        }
}

package com.otidotid.alke.analytics

import com.otidotid.alke.data.GravitySample
import com.otidotid.alke.data.HrBucket
import com.otidotid.alke.data.RespSample
import com.otidotid.alke.data.RrInterval
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Exploratory screening for cyclic pulse-interval patterns during a FINISHED sleep window.
 *
 * Scientific basis: Hayano et al., Circulation: Arrhythmia and Electrophysiology (2011);
 * cyclic variation of heart rate (CVHR) / ACAT. This is a *simplified* autocorrelated
 * dip detector for wrist PPG-derived R-R or HR, not the published ECG ACAT implementation,
 * and has NOT been clinically validated for ALKE sensors. Never call this AHI/ODI,
 * a count of hypopneas, or a diagnosis.
 *
 * The strap respiration stream is an uncalibrated ADC field, NOT airflow/SpO2: its
 * availability can support provenance but its raw magnitude is never interpreted as
 * a breathing pause. Motion suppresses obvious artifacts. Missing signals stay missing.
 * No cloud, network, score mutation or database schema change.
 */
internal object SleepHypopneaRiskEngine {
    enum class Risk { WAITING, UNAVAILABLE, LOW, MEDIUM, HIGH }

    data class Assessment(
        val risk: Risk,
        val cvhrPatternsPerHour: Double? = null,
        val validMinutes: Int = 0,
        val usedRr: Boolean = false,
        val source: String? = null,
        val spo2Samples: Int = 0,
        val respiratorySamples: Int = 0,
        val partialCoverage: Boolean = false,
        val vendorDesaturationRecords: Int? = null,
        val vendorRecordsPerSessionHour: Double? = null,
        val vendorBreathingSupport: Boolean = false,
    ) {
        val isReady: Boolean get() = risk == Risk.LOW || risk == Risk.MEDIUM || risk == Risk.HIGH
    }

    private const val BIN_SECONDS = 5L
    private const val MIN_SLEEP_SECONDS = 3L * 3600L
    private const val MAX_SLEEP_SECONDS = 16L * 3600L
    private const val SETTLE_AFTER_WAKE_SECONDS = 10L * 60L
    private const val MIN_OBSERVED_SECONDS = 2L * 3600L
    private const val MIN_RR_COVERAGE = 0.60
    private const val MIN_HR_COVERAGE = 0.80
    // Engineering fallback, not a clinical threshold: analyze only continuous
    // observed runs >=10 min, totaling >=2 h, rather than reject a long night
    // solely for low whole-night coverage. Do not interpolate missing bins.
    private const val MIN_RUN_BINS = 120

    private fun continuousRuns(input: Map<Int, Double>): List<List<Int>> {
        val runs = mutableListOf<MutableList<Int>>()
        for (key in input.keys.sorted()) {
            val tail = runs.lastOrNull()
            if (tail == null || key != tail.last() + 1) runs.add(mutableListOf(key))
            else tail.add(key)
        }
        return runs.filter { it.size >= MIN_RUN_BINS }
    }

    /**
     * Exact coverage of the current exploratory detector inputs. These are engineering
     * eligibility checks, not clinically validated sensitivity or confidence probabilities.
     * Keep these diagnostics aligned with the same bin filters as assess().
     */
    data class InputCoverage(
        val durationSeconds: Long,
        val rrBinCount: Int,
        val hrBinCount: Int,
        val totalBins: Int,
        val pulseSupport: Boolean,
        val rrContinuousBins: Int = 0,
        val hrContinuousBins: Int = 0,
    ) {
        val rrFraction: Double get() = if (totalBins > 0) rrBinCount.toDouble() / totalBins else 0.0
        val hrFraction: Double get() = if (totalBins > 0) hrBinCount.toDouble() / totalBins else 0.0
        val rrEligible: Boolean get() = totalBins > 0 && ((rrFraction >= MIN_RR_COVERAGE &&
            rrBinCount * BIN_SECONDS >= MIN_OBSERVED_SECONDS) || rrContinuousBins * BIN_SECONDS >= MIN_OBSERVED_SECONDS)
        val hrEligible: Boolean get() = totalBins > 0 && pulseSupport && ((hrFraction >= MIN_HR_COVERAGE &&
            hrBinCount * BIN_SECONDS >= MIN_OBSERVED_SECONDS) || hrContinuousBins * BIN_SECONDS >= MIN_OBSERVED_SECONDS)
    }

    fun inputCoverage(
        startTs: Long, endTs: Long,
        rr: List<RrInterval>, hr: List<HrBucket>,
        pulseSupport: Boolean,
    ): InputCoverage {
        val duration = endTs - startTs
        if (duration !in MIN_SLEEP_SECONDS..MAX_SLEEP_SECONDS)
            return InputCoverage(duration, 0, 0, 0, pulseSupport)
        val total = ((duration + BIN_SECONDS - 1L) / BIN_SECONDS).toInt()
        val rb = rrIntervalsInBins(startTs, endTs, rr)
        val hb = heartRateInBins(startTs, endTs, hr)
        return InputCoverage(duration, rb.size, hb.size, total, pulseSupport,
            continuousRuns(rb).sumOf { it.size }, continuousRuns(hb).sumOf { it.size })
    }

    /** Requires final sleep bounds, adequate wearable samples and no active sleep. */
    fun assess(
        startTs: Long,
        endTs: Long,
        nowTs: Long,
        rr: List<RrInterval>,
        hr: List<HrBucket>,
        respiration: List<RespSample> = emptyList(),
        motion: List<GravitySample> = emptyList(),
        confirmedWearSupport: Boolean = false,
    ): Assessment {
        if (endTs > nowTs - SETTLE_AFTER_WAKE_SECONDS) return Assessment(Risk.WAITING)
        val duration = endTs - startTs
        if (duration !in MIN_SLEEP_SECONDS..MAX_SLEEP_SECONDS) return Assessment(Risk.UNAVAILABLE)
        val bins = ((duration + BIN_SECONDS - 1L) / BIN_SECONDS).toInt()
        val rrBins = rrIntervalsInBins(startTs, endTs, rr)
        val hrBins = heartRateInBins(startTs, endTs, hr)
        val rrFraction = rrBins.size.toDouble() / bins
        val hrFraction = hrBins.size.toDouble() / bins
        val fullRr = rrFraction >= MIN_RR_COVERAGE && rrBins.size * BIN_SECONDS >= MIN_OBSERVED_SECONDS
        val pulseSupport = respiration.any { it.ts in startTs until endTs } ||
            motion.any { it.ts in startTs until endTs } || confirmedWearSupport
        val fullHr = pulseSupport && hrFraction >= MIN_HR_COVERAGE && hrBins.size * BIN_SECONDS >= MIN_OBSERVED_SECONDS
        val rrRuns = continuousRuns(rrBins)
        val hrRuns = continuousRuns(hrBins)
        val partialRr = rrRuns.sumOf { it.size } * BIN_SECONDS >= MIN_OBSERVED_SECONDS
        val partialHr = pulseSupport && hrRuns.sumOf { it.size } * BIN_SECONDS >= MIN_OBSERVED_SECONDS
        // Prefer whole-night eligible evidence, then real contiguous sections.
        val useRr = fullRr || (!fullHr && partialRr)
        val partial = !fullRr && !fullHr
        if (!fullRr && !fullHr && !partialRr && !partialHr)
            return Assessment(Risk.UNAVAILABLE)
        val base = if (useRr) rrBins else hrBins
        val runs = if (useRr) rrRuns else hrRuns
        val selected = if (partial) runs.flatten().associateWith { base.getValue(it) } else base
        val observed = selected.size * BIN_SECONDS
        if (observed < MIN_OBSERVED_SECONDS) return Assessment(Risk.UNAVAILABLE)

        val smooth = smoothBins(bins, selected)
        val motionSecond = motion.asSequence()
            .filter { it.ts in startTs until endTs && (it.dynAccel ?: 0.0) >= 0.30 }
            .map { it.ts }
            .toHashSet()
        val candidates = dips(smooth, startTs, motionSecond)
        // In partial mode, no recurrence may bridge an unobserved gap.
        val accepted = if (partial) runs.flatMap { run ->
            autocorrelatedGroups(candidates.filter { it.bin in run.first()..run.last() })
        }.toSet() else autocorrelatedGroups(candidates)
        // CVHR events / *observed* time, not hypopnea events / sleep hour.
        val cvhrPerHour = accepted.size * 3600.0 / observed
        val risk = when {
            cvhrPerHour >= 15.0 -> Risk.HIGH
            cvhrPerHour >= 5.0 -> Risk.MEDIUM
            else -> Risk.LOW
        }
        return Assessment(risk, cvhrPerHour, (observed / 60L).toInt(), useRr, partialCoverage = partial)
    }

    /** Helio's vendor respiration/SpO2 are sparse summaries, not airflow or continuous oximetry.
     * Only dense measured HR inside confirmed worn minutes can enter the existing exploratory
     * pulse-CVHR detector. Do not synthesize R-R, interpolate missing bins, or infer a low risk
     * from normal-looking SpO2/respiratory summaries. Counts are descriptive provenance only. */
    fun assessHelio(
        startTs: Long, endTs: Long, nowTs: Long,
        hr: List<HrBucket>, wornMinutes: Set<Long>,
        spo2Samples: Int, respiratorySamples: Int,
    ): Assessment {
        val validHr = hr.filter { it.bucket / 60L in wornMinutes }
        val result = assess(startTs, endTs, nowTs, emptyList(), validHr,
            confirmedWearSupport = wornMinutes.isNotEmpty())
        return result.copy(source = "Helio · pulse HR",
            spo2Samples = spo2Samples, respiratorySamples = respiratorySamples)
    }

    /** Rotation fallback: use comparable measured HR only, with documented wear per
     * minute. Do not splice waveforms or average ordinal risk categories. Each
     * contiguous single-source section is screened independently using the existing
     * CVHR detector; then pool pattern counts and actual nonoverlapping time.
     * Section and coverage rules are ALKE engineering policy, not clinical thresholds.
     */
    data class RotationInput(
        val source: String,
        val hr: List<HrBucket>,
        val wornMinutes: Set<Long>,
        val motion: List<GravitySample> = emptyList(),
    )
    fun assessRotatedPulse(
        startTs: Long, endTs: Long, nowTs: Long, inputs: List<RotationInput>,
    ): Assessment {
        if (endTs > nowTs - SETTLE_AFTER_WAKE_SECONDS) return Assessment(Risk.WAITING)
        val duration = endTs - startTs
        if (duration !in MIN_SLEEP_SECONDS..MAX_SLEEP_SECONDS) return Assessment(Risk.UNAVAILABLE)
        val bins = (duration / BIN_SECONDS).toInt()
        val eligible = inputs.distinctBy { it.source }.map { input ->
            input to heartRateInBins(startTs, endTs, input.hr.filter {
                it.bucket / 60L in input.wornMinutes &&
                    (it.bucket + BIN_SECONDS - 1L) / 60L in input.wornMinutes
            }).filterKeys { it in 0 until bins }
        }
        val used = hashSetOf<Int>()
        val sources = linkedSetOf<String>()
        var count = 0
        // Select the longest remaining continuous section, retaining original input
        // order for ties. Never count a bin twice, even with overlapping aliases.
        while (true) {
            val best = eligible.flatMap { (input, values) ->
                continuousRuns(values.filterKeys { it !in used }).map { run ->
                    Triple(input, values, run)
                }
            }.maxByOrNull { it.third.size } ?: break
            val (input, values, run) = best
            val local = run.mapIndexed { index, bin -> index to values.getValue(bin) }.toMap()
            val runStart = startTs + run.first() * BIN_SECONDS
            val runEnd = runStart + run.size * BIN_SECONDS
            val motionSecond = input.motion.asSequence()
                .filter { it.ts in runStart until runEnd && (it.dynAccel ?: 0.0) >= 0.30 }
                .map { it.ts }.toSet()
            count += autocorrelatedGroups(dips(smoothBins(run.size, local), runStart, motionSecond)).size
            used.addAll(run)
            sources.add(input.source)
        }
        val observed = used.size * BIN_SECONDS
        // A single-source result is handled by the existing primary path.
        if (sources.size < 2 || observed < MIN_OBSERVED_SECONDS) return Assessment(Risk.UNAVAILABLE)
        val rate = count * 3600.0 / observed
        val risk = when {
            rate >= 15.0 -> Risk.HIGH
            rate >= 5.0 -> Risk.MEDIUM
            else -> Risk.LOW
        }
        return Assessment(risk, rate, (observed / 60L).toInt(), false,
            source = "Rotated devices · pulse HR", partialCoverage = true)
    }

    /**
     * Positive-only evidence from Helio's already detected desaturation records.
     * The firmware's decrease units/quality, completeness and relation to airflow
     * are not independently validated. Count unique timestamps, conservatively
     * collapse overlapping records within 30 s, and divide by the whole selected
     * session span. This is a recorded-event rate, NOT ODI, AHI, or hypopnea rate.
     * Missing/empty event streams never supply negative evidence.
     *
     * Five recorded clusters/session-hour is an explicitly exploratory engineering
     * corroboration flag, not a validated ODI cutoff. It requires a ready pulse
     * assessment with >=50% observed coverage; it cannot create coverage or a
     * subtype, or increase severity beyond MEDIUM. No addition of CVHR counts.
     */
    fun withVendorEvidence(
        assessment: Assessment, startTs: Long, endTs: Long,
        eventTimes: List<Long>, wornMinutes: Set<Long>,
    ): Assessment {
        val duration = endTs - startTs
        if (duration !in MIN_SLEEP_SECONDS..MAX_SLEEP_SECONDS) return assessment
        val eligible = eventTimes.asSequence().filter { it in startTs until endTs && it / 60L in wornMinutes }
            .distinct().sorted().toList()
        if (eligible.isEmpty()) return assessment
        var last = Long.MIN_VALUE
        var count = 0
        for (ts in eligible) {
            if (count == 0 || ts - last >= 30L) count++
            last = ts
        }
        val rate = count * 3600.0 / duration
        val sufficient = assessment.isReady && assessment.validMinutes * 60.0 / duration >= 0.50
        // Require substantial same-device confirmed wear too; a short Helio
        // segment cannot change a mostly WHOOP-derived overnight classification.
        val vendorWearSeconds = wornMinutes.sumOf { minute ->
            (minOf(endTs, minute * 60L + 60L) - maxOf(startTs, minute * 60L)).coerceAtLeast(0L)
        }
        val supports = sufficient && vendorWearSeconds >= duration * 0.50 && rate >= 5.0
        return assessment.copy(
            risk = if (supports && assessment.risk == Risk.LOW) Risk.MEDIUM else assessment.risk,
            vendorDesaturationRecords = count,
            vendorRecordsPerSessionHour = rate,
            vendorBreathingSupport = supports,
        )
    }

    /** Never average risk categories across physical sensors. Prefer adequate real beat intervals,
     * then the established candidate order; retain descriptive evidence when no result qualifies. */
    fun selectSource(candidates: List<Assessment>): Assessment =
        candidates.firstOrNull { it.isReady && !it.partialCoverage && it.usedRr }
            ?: candidates.firstOrNull { it.isReady && !it.partialCoverage }
            ?: candidates.firstOrNull { it.isReady && it.usedRr }
            ?: candidates.firstOrNull { it.isReady }
            ?: candidates.firstOrNull { it.spo2Samples > 0 || it.respiratorySamples > 0 }
            ?: candidates.firstOrNull()
            ?: Assessment(Risk.UNAVAILABLE)

    private fun rrIntervalsInBins(
        from: Long, to: Long, rr: List<RrInterval>,
    ): Map<Int, Double> {
        val values = HashMap<Int, MutableList<Int>>()
        for (beat in rr) {
            if (beat.ts !in from until to || beat.tsSuspect == 1 || beat.rrMs !in 350..1500) continue
            val key = ((beat.ts - from) / BIN_SECONDS).toInt()
            val bucket = values.getOrPut(key) { ArrayList(8) }
            if (bucket.size < 16) bucket.add(beat.rrMs)
        }
        return values.mapNotNull { (key, samples) ->
            // At least three genuine beats in five seconds. Single outliers cannot define a dip.
            if (samples.size < 3) null
            else key to samples.sorted()[samples.size / 2].toDouble()
        }.toMap()
    }

    private fun heartRateInBins(
        from: Long, to: Long, hr: List<HrBucket>,
    ): Map<Int, Double> = hr.asSequence()
        .filter { it.bucket in from until to && it.avgBpm in 40.0..140.0 &&
            it.minBpm in 35.0..150.0 && it.maxBpm in 35.0..160.0 &&
            (it.maxBpm - it.minBpm) <= 35.0 }
        // Convert bpm to beat interval in ms; no interpolation across missing buckets.
        .associate { ((it.bucket - from) / BIN_SECONDS).toInt() to (60_000.0 / it.avgBpm) }

    private fun smoothBins(total: Int, input: Map<Int, Double>): DoubleArray {
        val out = DoubleArray(total) { Double.NaN }
        // Three-bin triangular smoothing, preserving gaps instead of filling missing samples.
        for (i in 1 until total - 1) {
            val a = input[i - 1] ?: continue
            val b = input[i] ?: continue
            val c = input[i + 1] ?: continue
            out[i] = (a + 2.0 * b + c) / 4.0
        }
        return out
    }

    private data class Dip(val bin: Int, val depth: Double, val shape: DoubleArray)

    private fun dips(
        rrMs: DoubleArray,
        startTs: Long,
        motionSeconds: Set<Long>,
    ): List<Dip> {
        val found = ArrayList<Dip>()
        // A CVHR dip is a temporary *reduction* of beat interval (pulse acceleration).
        // The broad ~60s shoulders, refractory period, and adaptive envelope reject
        // ordinary beat-to-beat noise. This is not the full polynomial-fit ACAT.
        for (i in 9 until rrMs.size - 9) {
            val center = rrMs[i]
            if (!center.isFinite()) continue
            val near = (i - 2..i + 2).map { rrMs[it] }
            if (near.any { !it.isFinite() } || near.any { it < center - 1.0 }) continue
            val left = (i - 9..i - 4).map { rrMs[it] }.filter { it.isFinite() }
            val right = (i + 4..i + 9).map { rrMs[it] }.filter { it.isFinite() }
            if (left.size < 4 || right.size < 4) continue
            val shoulders = min(left.max(), right.max())
            val depth = shoulders - center
            val envelope = max(left.max(), right.max()) - min(center, min(left.min(), right.min()))
            if (depth < 55.0 || envelope <= 0 || depth / envelope <= 0.40) continue
            // The window below spans 45s from centre to shoulder and approximates
            // the published dip depth/width acceptance (0.7ms/s) conservatively.
            if (depth / 90.0 <= 0.7) continue
            val ts = startTs + i * BIN_SECONDS
            if ((-10L..10L).any { motionSeconds.contains(ts + it) }) continue
            val shape = (i - 6..i + 6).map { rrMs[it] }.toDoubleArray()
            if (shape.any { !it.isFinite() }) continue
            val dip = Dip(i, depth, shape)
            if (found.isNotEmpty() && (i - found.last().bin) * BIN_SECONDS < 25L) {
                if (depth > found.last().depth) found[found.lastIndex] = dip
            } else {
                found.add(dip)
            }
        }
        return found
    }

    /** Four-dip groups with period 25–130s, similarity and cycle equivalence. */
    private fun autocorrelatedGroups(candidates: List<Dip>): Set<Int> {
        val accepted = HashSet<Int>()
        if (candidates.size < 4) return accepted
        for (i in 0 until candidates.size - 3) {
            val group = candidates.subList(i, i + 4)
            val gaps = (0..2).map { j ->
                (group[j + 1].bin - group[j].bin) * BIN_SECONDS.toDouble()
            }
            if (gaps.any { it !in 25.0..130.0 }) continue
            val mean = gaps.average()
            val equivalence = gaps.fold(1.0) { product, gap ->
                product * (3.0 - 2.0 * gap / mean)
            }
            if (equivalence <= 0.80) continue
            val similarities = (0..2).map { j -> correlation(group[j].shape, group[j + 1].shape) }
            if (similarities.average() <= 0.40 || similarities.any { it <= 0.20 }) continue
            group.forEach { accepted.add(it.bin) }
        }
        return accepted
    }

    private fun correlation(a: DoubleArray, b: DoubleArray): Double {
        val aa = a.average()
        val bb = b.average()
        var numerator = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in a.indices) {
            val x = a[i] - aa
            val y = b[i] - bb
            numerator += x * y
            denA += x * x
            denB += y * y
        }
        return if (denA < 0.001 || denB < 0.001) 0.0
        else numerator / kotlin.math.sqrt(denA * denB)
    }
}

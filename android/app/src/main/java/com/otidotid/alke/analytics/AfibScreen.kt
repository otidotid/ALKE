package com.otidotid.alke.analytics

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Experimental AF-like pulse interval pattern. Dash et al. 2009,
 * DOI 10.1007/s10439-009-9740-z, Table 1. Not an ECG diagnosis.
 * Five-minute quality-gated wearable windows, local rather than record-wide
 * ectopy filtering, and raw/filtered agreement are ALKE adaptations.
 * Research comparator only: Lian, Wang & Muessig (2011), PMID 21420064,
 * DOI 10.1016/j.amjcard.2011.01.028. Published RdR 25-ms cells and
 * 128-point cutoff 65. Overlapping blocks and majority aggregation are ALKE
 * adaptations, not published clinical thresholds. Dash is the selected exploratory
 * method, NOT validated for diagnosis or reliable AF identification.
 * An ECG-reference benchmark is NOT device-specific PPG validation.
 */
internal object AfibScreen {
    private const val N = 128
    data class Statistics(val nrmssd: Double, val tpr: Double, val entropy: Double) {
        val matches get() = nrmssd > 0.1 && tpr > 0.54 && tpr < 0.77 && entropy > 0.7
    }
    data class Evidence(val rawBlocks: Int, val rawMatches: Int,
                        val filteredBlocks: Int, val filteredMatches: Int,
                        val excludedIntervals: Int,
                        val rdrBlocks: Int = 0, val rdrMatches: Int = 0) {
        val assessable get() = rawBlocks > 0 && filteredBlocks > 0
        // Selected experimental indication: Dash only, not a hybrid classifier.
        val matches get() = assessable &&
            rawMatches * 2 >= rawBlocks && filteredMatches * 2 >= filteredBlocks
        val legacyMatches get() = matches
        val rdrComparatorMatches get() = rdrBlocks > 0 && rdrMatches * 2 > rdrBlocks
    }

    fun statistics(rr: List<Int>): Statistics? {
        if (rr.size != N || rr.any { it !in 250..2200 }) return null
        val mean = rr.average()
        val diff = rr.zipWithNext { a,b -> (b-a).toDouble() }
        val rms = sqrt(diff.map { it*it }.average()) / mean
        val tpr = diff.zipWithNext().count { (a,b) -> a*b < 0 }.toDouble() / N
        // Dash: trim eight high and eight low values for entropy ONLY.
        val middle = rr.sorted().subList(8,N-8)
        val lo = middle.first()
        val hi = middle.last()
        val bins = IntArray(16)
        if (hi != lo) for (v in middle) {
            val bin = ((v-lo).toDouble()/(hi-lo)*16).toInt().coerceIn(0,15)
            bins[bin]++
        } else bins[0] = middle.size
        val entropy = -bins.filter { it > 0 }.sumOf {
            val p = it.toDouble()/middle.size
            p*ln(p)
        }/ln(16.0)
        return Statistics(rms,tpr,entropy)
    }

    private fun percentile(sorted: List<Double>, q: Double): Double {
        val i = q*(sorted.size-1)
        val j = i.toInt()
        return sorted[j] + (sorted[minOf(j+1,sorted.lastIndex)]-sorted[j])*(i-j)
    }

    /** Local approximation of Dash's percentile ectopy/dropout filter.
     * Preserve raw evidence and never call this PAC/PVC diagnosis.
     * Deletion is used ONLY in feature computation, not event timestamps/duration.
     */
    internal fun filter(rr: List<Int>): List<Int> {
        if (rr.size < N || rr.any { it !in 250..2200 }) return emptyList()
        val ratios = rr.zipWithNext { a,b -> b.toDouble()/a }
        val sorted = ratios.sorted()
        val lo = percentile(sorted,0.01)
        val hi = percentile(sorted,0.99)
        // Dash p.1703: Perc25 is from the same forward ratio distribution.
        val ratio25 = percentile(sorted,0.25)
        val excluded = BooleanArray(rr.size)
        for (i in 1 until rr.lastIndex) {
            val before = ratios[i-1]
            val after = ratios[i]
            if (i+2 < rr.size && before < lo && after > hi && rr[i+1].toDouble()/rr[i+2] > ratio25) {
                excluded[i] = true
                excluded[i+1] = true
            } else if (before > hi && after < lo) excluded[i] = true
        }
        return rr.filterIndexed { i,_ -> !excluded[i] }
    }

    private fun blocks(rr: List<Int>): Pair<Int,Int> {
        if (rr.size < N) return 0 to 0
        val starts = (0..rr.size-N step 64).toMutableList()
        if (starts.last() != rr.size-N) starts += rr.size-N
        return starts.size to starts.count { statistics(rr.subList(it,it+N))?.matches == true }
    }

    /** 128 genuine (RR_i, RR_i - RR_{i-1}) points require 129 ordered intervals.
     * Floor division preserves the 25-ms grid on both sides of zero.
     * No deletion or joining across an omitted beat in this candidate. */
    internal fun rdrOccupiedCells(rr: List<Int>): Int? {
        if (rr.size != N+1 || rr.any { it !in 250..2200 }) return null
        return rr.zipWithNext { previous,current ->
            Math.floorDiv(current,25) to Math.floorDiv(current-previous,25)
        }.toSet().size
    }

    private fun rdrBlocks(rr: List<Int>): Pair<Int,Int> {
        val size = N+1
        if (rr.size < size) return 0 to 0
        val starts = (0..rr.size-size step 64).toMutableList()
        if (starts.last() != rr.size-size) starts += rr.size-size
        return starts.size to starts.count {
            (rdrOccupiedCells(rr.subList(it,it+size)) ?: 0) > 65
        }
    }

    fun evaluate(rr: List<Int>, includeResearchComparator: Boolean = false): Evidence? {
        if (rr.size < N || rr.any { it !in 250..2200 }) return null
        val filtered = filter(rr)
        val raw = blocks(rr)
        val clean = blocks(filtered)
        val rdr = if (includeResearchComparator) rdrBlocks(rr) else 0 to 0
        return Evidence(raw.first,raw.second,clean.first,clean.second,rr.size-filtered.size,rdr.first,rdr.second)
    }
}

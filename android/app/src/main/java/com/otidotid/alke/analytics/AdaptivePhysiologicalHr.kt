package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Conservative exercise-HR evidence; not a measured VO2, VT1, LT1 or clinical HRmax test. */
object AdaptivePhysiologicalHr {
    const val LOOKBACK = 90L * 86400L
    const val WEEK = 7L * 86400L
    const val DAY = 86400L
    const val MAX_SESSIONS = 250
    data class DayPeak(val day: String, val bpm: Int)
    data class Calibration(val reviewedAt: Long, val maxHr: Int?, val restingHr: Int?, val confirmed: Boolean)
    data class Model(
        val maxHr: Int, val restingHr: Int?, val lower: List<Int>,
        val method: String, val maxSource: String, val restSource: String,
        val confidence: String, val reviewedAt: Long,
    ) {
        val zones: HrZoneSet get() = HrZones.zones(maxHR = maxHr.toDouble(), source = method.lowercase(),
            customLowerBounds = lower.map(Int::toDouble)).copy(source = method.lowercase())
    }

    fun sustainedPeak(samples: List<HrSample>): Int? {
        // Require three adjacent ten-second medians, each with independent observations.
        val bins = samples.asSequence().filter { it.bpm in 40..230 }.distinctBy { it.ts }
            .groupBy { it.ts / 10L }.mapNotNull { (key, rows) ->
                val times = rows.map { it.ts }
                if (rows.size < 2 || times.maxOrNull()!! - times.minOrNull()!! < 4L) null
                else key to median(rows.map { it.bpm })
            }.toMap()
        return bins.mapNotNull { (i, a) ->
            val b = bins[i + 1] ?: return@mapNotNull null
            val c = bins[i + 2] ?: return@mapNotNull null
            minOf(a,b,c)
        }.maxOrNull()
    }

    private fun median(values: List<Int>): Int {
        val s = values.sorted()
        return ((s[(s.size-1)/2] + s[s.size/2])/2.0).roundToInt()
    }

    fun calibrate(now: Long, tanaka: Int, old: Calibration?, rhrs: List<Int>, peaks: List<DayPeak>): Calibration {
        val validRest = rhrs.filter { it in 25..120 }
        val rest = if (validRest.size >= 5) median(validRest) else null
        val replicated = peaks.filter { it.bpm in 40..230 }.groupBy { it.day }.values
            .map { day -> day.maxOf { it.bpm } }.sortedDescending().getOrNull(1)
        // Exercise peaks are lower bounds. A week of easy sessions cannot prove HRmax decreased.
        val previous = old?.maxHr
        val max = listOfNotNull(previous, replicated?.takeIf { it >= tanaka }).maxOrNull()
        val confirmed = max != null && replicated != null && replicated >= max - 3
        return Calibration(now,max,rest,confirmed)
    }

    fun model(tanaka: Int, manual: Int, custom: List<Int>?, c: Calibration?, now: Long): Model {
        val max = if (manual > 0) manual else maxOf(tanaka, c?.maxHr ?: 0)
        val fresh = c != null && now >= c.reviewedAt && now - c.reviewedAt <= 21 * DAY
        val r = c?.restingHr?.takeIf { fresh && max - it >= 30 }
        val validCustom = custom?.takeIf { it.size == 5 && it.all { x -> x in 30..250 } &&
            it.zipWithNext().all { (a,b) -> a < b } }
        val method = if (validCustom != null) "CUSTOM" else if (r != null) "HRR" else "MAX_HR"
        val start = if (method == "HRR") r!! else 0
        val lower = validCustom ?: (5..9).map { ceil(start + (max-start) * (it/10.0) - 1e-9).toInt() }
        val source = if (manual > 0) "MANUAL" else if (c?.maxHr != null && c.maxHr >= tanaka) "ADAPTIVE" else "TANAKA"
        val confidence = if (fresh && (validCustom != null || source == "MANUAL" && r != null ||
            source == "ADAPTIVE" && c?.confirmed == true && r != null)) "MODERATE" else "LOW"
        return Model(max,r,lower,method,source,if (r != null) "MEDIAN_14D" else "UNAVAILABLE",confidence,c?.reviewedAt ?: 0L)
    }

    data class Span(val start: Long, val end: Long)
    fun union(spans: List<Span>): List<Span> {
        val result = mutableListOf<Span>()
        for (span in spans.filter { it.end > it.start }.sortedBy { it.start }) {
            val last = result.lastOrNull()
            if (last != null && span.start <= last.end) result[result.lastIndex] = Span(last.start,maxOf(last.end,span.end))
            else result.add(span)
        }
        return result
    }

    /** Measured elapsed seconds, no gap filling beyond 10s or extrapolated tail. Z0 is included. */
    fun measuredSeconds(samples: List<HrSample>, span: Span, model: Model): List<Long> {
        val result = LongArray(6)
        val sorted = samples.filter { it.ts >= span.start && it.ts < span.end }
            .distinctBy { it.ts }.sortedBy { it.ts }
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i+1]
            if (a.bpm !in 25..250 || b.bpm !in 25..250) continue
            val delta = b.ts - a.ts
            if (delta !in 1L..10L) continue
            val z = model.lower.count { a.bpm >= it }
            result[z] += delta
        }
        return result.toList()
    }
}

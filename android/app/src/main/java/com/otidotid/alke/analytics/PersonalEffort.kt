package com.otidotid.alke.analytics

import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.WorkoutRow
import java.time.LocalDate

/**
 * Edwards 1993 %HRmax session weights (review PMCID PMC5673663). Retain HRR outside
 * recorded exercise to avoid counting ordinary background HR as training. This hybrid,
 * the 0-100 log mapping and personal quartiles are ALKE choices, not validated cutoffs.
 * Polar Training Load Pro: https://support.polar.com/uk-en/training-load-pro
 * Seven-day EWMA using TrainingLoadEngine, not Garmin's proprietary EPOC.
 * Separate volume from Foster sRPE (PMID 11708692, resistance training PMID 15142026).
 */
internal object PersonalEffort {
    fun intervals(rows: List<WorkoutRow>, from: Long, to: Long): List<LongRange> =
        AdaptivePhysiologicalHr.union(rows.filter(TrainingEvidence::eligible).map {
            AdaptivePhysiologicalHr.Span(maxOf(from,it.startTs),minOf(to,it.endTs))
        }).map { it.start until it.end }

    fun integrate(samples: List<HrSample>, durations: List<Double>, rest: Double, max: Double,
                  spans: List<LongRange>): Double {
        var total = 0.0
        for ((i,sample) in samples.withIndex()) {
            val bpm = sample.bpm.toDouble()
            val background = StrainScorer.zoneWeight(bpm,rest,max-rest)
            val minutes = durations[i]
            val session = spans.firstOrNull { sample.ts in it }
            val observed = if (session == null || bpm !in 40.0..230.0) 0.0
                else minOf(minutes,(session.last+1-sample.ts)/60.0,0.5)
            total += background*minutes + (StrainScorer.zoneWeight(bpm,0.0,max)-background)*observed
        }
        return total
    }

    data class Context(val level: String?, val count: Int, val acute: Double?, val chronic: Double?)
    fun compare(day: LocalDate, value: Double?, history: Map<String,Double?>): Context {
        val past = (90L downTo 1L).map { ago ->
            val key = day.minusDays(ago).toString()
            TrainingLoadEngine.DailyLoad(key, history[key]?.takeIf { it in 0.0..100.0 })
        }
        val sorted = past.mapNotNull { it.load }.sorted()
        val trend = TrainingLoadEngine.evaluate(past,day.minusDays(1).toString())
        val label = when {
            value == null || sorted.size < 14 -> null
            value == 0.0 -> "No cardio load yet"
            value < StrainScorer.percentile(sorted,25.0) -> "Light so far"
            value > StrainScorer.percentile(sorted,75.0) -> "High so far"
            else -> "Typical so far"
        }
        return Context(label, sorted.size,trend.acuteLoad,trend.chronicLoad)
    }
}

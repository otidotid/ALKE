package com.otidotid.alke.analytics

import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.data.HrSample
import kotlin.math.abs
import java.time.LocalDate

/**
 * Field estimates, not a measured physiological maximum. Zavorsky 2000 PMID 10688280.
 * Age equation (Tanaka PMID 11153730) only initializes the model. Repetition, signal
 * gates and weekly step limits are conservative ALKE engineering choices, not published cutoffs.
 */
internal object TrainingEvidence {
    fun strength(sport: String) = listOf("strength","weightlift","weight training","resistance","gym","powerlift")
        .any { sport.contains(it,true) }
    fun running(sport: String) = sport.lowercase() in setOf("run","running","treadmill","treadmill run","trail running","interval running","hill repeats","running race")
    fun eligible(row: WorkoutRow): Boolean {
        if (row.endTs-row.startTs !in 120L..28800L || row.source.lowercase() in setOf("cloud-ai-alke","auto-detected")) return false
        val s = row.sport.lowercase()
        return running(s) || strength(s) || s in setOf("cycling","biking","indoor cycling","rowing","swimming",
            "hiit","elliptical","walking","hiking","interval training","circuit training","football","soccer","basketball",
            "badminton","tennis","boxing","jump rope","crossfit","stair climbing","spinning","functional training") ||
            (s=="workout" && row.source=="health-connect" && row.avgHr != null)
    }
    data class Evidence(val day: LocalDate, val peak: Int, val hard: Boolean)
    fun screen(row: WorkoutRow, day: LocalDate, streams: List<List<HrSample>>, reference: Int): Evidence? {
        if (!eligible(row) || row.sport.equals("walking", true)) return null
        val valid = streams.mapNotNull { raw ->
            val data = raw.filter { it.bpm in 40..230 }.distinctBy { it.ts }.sortedBy { it.ts }
            if (data.size < 30) return@mapNotNull null
            var covered = 0L
            for (i in 1 until data.size) covered += (data[i].ts-data[i-1].ts).coerceIn(0L,10L)
            if (covered < (row.endTs-row.startTs)*0.60) return@mapNotNull null
            val peak = AdaptivePhysiologicalHr.sustainedPeak(data) ?: return@mapNotNull null
            val avg = data.map { it.bpm }.average()
            if (data.maxOf { it.bpm }-data.minOf { it.bpm } < 5) return@mapNotNull null
            peak to avg
        }
        if (valid.isEmpty()) return null
        val (p,mean) = valid.first()
        if (valid.any { abs(it.first-p)>10 } || p !in 100..225) return null
        if (row.source=="health-connect" && (row.maxHr?.let { abs(it-p)>15 } == true ||
                    row.avgHr?.let { abs(it-mean)>15 } == true)) return null
        if (row.sport.equals("Workout",true) && mean < 0.75*p) return null
        // A long easy run, a lifting set or an isolated spike cannot justify a decrease.
        val hard = running(row.sport) && p >= reference*0.93 && mean >= reference*0.85 &&
            row.endTs-row.startTs >= 600 && (row.maxHr?.let { abs(it-p)<=5 } == true || valid.size >= 2)
        return Evidence(day,p,hard)
    }

    fun review(today: LocalDate, initial: Int, previous: Int?, evidence: List<Evidence>): Int? {
        val days = evidence.filter { !it.day.isAfter(today) && it.day.isAfter(today.minusDays(90)) }
            .groupBy { it.day }.values.map { group -> group.maxBy { it.peak } }
        val anchor = previous ?: initial
        val repeated = days.map { it.peak }.sortedDescending().getOrNull(1) ?: return previous
        if (repeated >= anchor) return repeated
        if (days.any { it.peak >= anchor }) return previous
        val hard = days.filter { it.hard && !it.day.isBefore(today.minusDays(42)) }
        if (hard.none { it.day.isAfter(today.minusDays(7)) } || hard.size < 3 || hard.maxOf { it.day.toEpochDay() }-hard.minOf { it.day.toEpochDay() } < 14 ||
            hard.maxOf { it.peak }-hard.minOf { it.peak } > 5) return previous
        val recent = days.filter { !it.day.isBefore(today.minusDays(42)) }.maxOf { it.peak }
        if (recent > anchor-3) return previous
        // Never claim an initial personal maximum above all observed peaks when learning below Tanaka.
        return if (previous == null) recent else maxOf(recent,previous-1)
    }
}

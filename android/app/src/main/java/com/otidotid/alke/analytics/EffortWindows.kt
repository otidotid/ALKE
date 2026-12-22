package com.otidotid.alke.analytics

import com.otidotid.alke.data.WorkoutRow

/** Epoch seconds, [start,end). Only saved workouts, never walking events or unaccepted suggestions. */
internal object EffortWindows {
    fun eligible(source: String) = source.equals("manual", true) ||
        source.equals("health-connect", true) || source.equals("cloud-ai-alke", true) || source.equals("auto-detected", true)

    private val passive = setOf("warm bath", "cold bath", "ice bath", "hot tub", "sauna", "steam room",
        "meditation", "breathwork", "breathing", "sleep", "nap")
    fun exercise(sport: String) = sport.trim().lowercase().replace('_',' ') !in passive

    fun recorded(sport: String, start: Long, end: Long): List<LongRange> =
        if (exercise(sport) && end > start) listOf(start until end) else emptyList()

    fun from(rows: List<WorkoutRow>): List<LongRange> {
        val out = mutableListOf<LongRange>()
        for (row in rows.filter { eligible(it.source) && exercise(it.sport) && it.startTs >= 0 && it.startTs < it.endTs }.sortedBy { it.startTs }) {
            val previous = out.lastOrNull()
            if (previous == null || previous.last + 1 < row.startTs) out.add(row.startTs until row.endTs)
            else out[out.lastIndex] = previous.first..maxOf(previous.last, row.endTs - 1)
        }
        return out
    }

    fun slice(spans: List<LongRange>, start: Long, end: Long) = spans.mapNotNull {
        if (it.last < start || it.first >= end) null else maxOf(it.first,start)..minOf(it.last,end-1)
    }
    fun key(spans: List<LongRange>) = if (spans.isEmpty()) "" else "|workouts=$spans"
}

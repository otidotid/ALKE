package com.otidotid.alke.ingest

/** A single measured source per workout; never sum phone + watch evidence of the same distance. */
internal object HealthConnectDistance {
    const val BUFFER = 300L
    data class Reading(val source: String, val start: Long, val end: Long, val meters: Double)
    private data class Total(val meters: Double, val covered: Long)
    private fun total(rows: List<Reading>, start: Long, end: Long): Total? {
        // Prefer a full-session record over overlapping fragments. Clip each interval only once,
        // including duplicates delivered by relays. No nearby zero-length or whole-day records.
        val used = mutableListOf<LongRange>()
        var meters = 0.0
        var covered = 0L
        for (r in rows.distinct().sortedWith(compareByDescending<Reading> {
            minOf(it.end,end)-maxOf(it.start,start)
        }.thenBy { it.start }.thenBy { it.end }.thenBy { it.meters })) {
            val a=maxOf(start,r.start); val b=minOf(end,r.end)
            if (a>=b) continue
            var remaining=listOf(a until b)
            for (u in used) {
                remaining=remaining.flatMap { v ->
                    if (u.last<v.first || u.first>v.last) listOf(v)
                    else listOf(v.first until minOf(u.first,v.last+1), maxOf(v.first,u.last+1)..v.last).filterNot { it.isEmpty() }
                }
                if (remaining.isEmpty()) break
            }
            val seconds=remaining.sumOf { it.last-it.first+1 }
            meters += r.meters * seconds.toDouble()/(r.end-r.start)
            covered += seconds
            used.addAll(remaining)
        }
        return Total(meters,covered).takeIf { it.meters.isFinite() && it.meters>0.0 }
    }
    fun resolve(source:String, start:Long, end:Long, readings:List<Reading>):Double? {
        if (end<=start) return null
        val grouped=readings.filter { r ->
            r.source.isNotBlank() && r.meters.isFinite() && r.meters>0.0 && r.end>r.start &&
                r.start>=start-BUFFER && r.end<=end+BUFFER && r.start<end && r.end>start
        }.groupBy { it.source }
        // The exercise writer has priority even when a second provider reports a larger value.
        total(grouped[source].orEmpty(),start,end)?.let { return it.meters }
        // A different provider is accepted only when it uniquely covers almost the whole session.
        // Incidental fragments / competing providers are ambiguous rather than zero.
        return grouped.values.mapNotNull { total(it,start,end) }
            .filter { it.covered >= (end-start)*0.90 }.singleOrNull()?.meters
    }
}

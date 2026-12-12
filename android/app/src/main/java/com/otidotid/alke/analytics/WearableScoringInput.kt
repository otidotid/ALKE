package com.otidotid.alke.analytics

import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.data.HrSample
import com.otidotid.alke.helio.HelioLab

/** Resolve nightly input from evidence in the actual completed sleep interval,
 * not yesterday's HR in the broad sleep lookback. Keep device-specific sensor
 * formats separate and preserve explicit user ownership overrides. */
internal object WearableScoringInput {
    fun chooseNightOwner(preferred: String, alternate: String, hasCompletedNight: Boolean,
                         preferredCoveredParts: Int, alternateCoveredParts: Int): String =
        if (hasCompletedNight && alternateCoveredParts >= 2 &&
            preferredCoveredParts < 2) alternate else preferred

    suspend fun nightOwner(repo: WhoopRepository, preferred: String,
                           candidates: List<Pair<String, Int>>, dayStart: Long,
                           from: Long, to: Long, locked: Boolean): String {
        if (locked || !HelioLab.enabled) return preferred
        val alternates = listOf(HelioLab.ID, com.otidotid.alke.trex.TrexLab.ID)
            .filter { id -> id != preferred && candidates.any { it.first == id && it.second < 4 } }
        for (alternate in alternates) {
            val night = repo.sleepSessionsForDevice(alternate, from, to, 128)
                .filter { it.endTs in dayStart..to && it.endTs - it.effectiveStartTs >= 5400L &&
                    it.avgHrv != null && it.restingHr != null }
                .maxByOrNull { it.endTs - it.effectiveStartTs } ?: continue
            val start = night.effectiveStartTs
            val end = night.endTs
            val third = (end - start) / 3
            suspend fun coverage(id: String): Int {
                var count = 0
                for (i in 0..2) {
                    val lo = start + i * third
                    val hi = if (i == 2) end else lo + third - 1
                    if (repo.hasHrInWindow(id, lo, hi)) count++
                }
                return count
            }
            val chosen = chooseNightOwner(preferred, alternate, true, coverage(preferred), coverage(alternate))
            if (chosen != preferred) return chosen
        }
        return preferred
    }

    /** Select a single source per minute of compatible HR data. Earlier lists
     * retain priority; later sources fill uncovered minutes. No summing or
     * interpolation; preserve every selected source's measured sample. */
    fun mergeHr(lists: List<List<HrSample>>): List<HrSample> {
        if (lists.size <= 1) return lists.firstOrNull().orEmpty()
        val claimed = HashSet<Long>()
        val result = ArrayList<HrSample>()
        for (rows in lists) {
            val ownMinutes = HashSet<Long>()
            for (row in rows) {
                val minute = Math.floorDiv(row.ts, 60L)
                if (minute !in claimed) {
                    result.add(row)
                    ownMinutes.add(minute)
                }
            }
            claimed.addAll(ownMinutes)
        }
        return result.distinctBy { it.ts }.sortedBy { it.ts }
    }
}

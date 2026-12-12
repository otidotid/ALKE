package com.otidotid.alke.analytics

import kotlin.math.roundToLong

/**
 * Source arbitration only. Inputs must already represent the SAME absolute minute,
 * with timestamped wear evidence and source-specific step increments.
 * Never split a daily aggregate by duration, or infer wear from a Bluetooth link.
 */
internal object WearAwareStepsFusion {
    enum class Wear { WORN, OFF_BODY, UNKNOWN }
    enum class Provider { HELIO, WHOOP }
    data class Sample(
        val epochMinute: Long,
        val provider: Provider,
        val wear: Wear,
        val steps: Double?,
    )
    data class Minute(
        val epochMinute: Long,
        val helioWear: Wear,
        val whoopWear: Wear,
        val selected: Provider?,
        val steps: Double?,
    )
    data class Result(val minutes: List<Minute>) {
        val coveredMinutes: Int get() = minutes.count { it.steps != null }
        val unresolvedMinutes: Int get() = minutes.size - coveredMinutes
        // Round after adding disjoint minutes, not after each estimated minute.
        val total: Long? get() = if (coveredMinutes == 0) null
            else minutes.sumOf { it.steps ?: 0.0 }.roundToLong()
    }
    private data class Evidence(val wear: Wear, val steps: Double?)

    private fun evidence(rows: List<Sample>, provider: Provider): Evidence {
        val known = rows.map { it.wear }.filter { it != Wear.UNKNOWN }.distinct()
        val wear = known.singleOrNull() ?: Wear.UNKNOWN
        // Retransmissions are not extra steps. Conflicting observations of the same
        // source/minute cannot be reconciled without a revision marker.
        val values = rows.filter { it.wear == Wear.WORN }.mapNotNull { it.steps }
            .filter { it.isFinite() && it >= 0.0 &&
                (provider != Provider.HELIO || (it <= 254.0 && it % 1.0 == 0.0)) }
            .distinct()
        return Evidence(wear, if (wear == Wear.WORN) values.singleOrNull() else null)
    }

    fun resolve(samples: List<Sample>, fromMinute: Long, endExclusiveMinute: Long): Result {
        require(endExclusiveMinute >= fromMinute)
        require(endExclusiveMinute - fromMinute <= 1440L * 32L)
        val grouped = samples.filter { it.epochMinute >= fromMinute && it.epochMinute < endExclusiveMinute }
            .groupBy { it.epochMinute }
        return Result((fromMinute until endExclusiveMinute).map { time ->
            val rows = grouped[time].orEmpty()
            val h = evidence(rows.filter { it.provider == Provider.HELIO }, Provider.HELIO)
            val w = evidence(rows.filter { it.provider == Provider.WHOOP }, Provider.WHOOP)
            // A verified worn Helio with a valid increment (including zero) wins overlap.
            // WHOOP fills only that minute when Helio cannot supply an eligible increment.
            val source = when {
                h.steps != null -> Provider.HELIO
                w.steps != null -> Provider.WHOOP
                else -> null
            }
            val steps = h.steps ?: w.steps ?: if (h.wear == Wear.OFF_BODY && w.wear == Wear.OFF_BODY) 0.0 else null
            Minute(time, h.wear, w.wear, source, steps)
        })
    }
}

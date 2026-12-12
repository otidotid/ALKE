package com.otidotid.alke.analytics

import com.otidotid.alke.data.GravitySample
import com.otidotid.alke.analytics.WearAwareStepsFusion.Provider
import com.otidotid.alke.analytics.WearAwareStepsFusion.Sample
import com.otidotid.alke.analytics.WearAwareStepsFusion.Wear

/** Converts stored timestamped evidence to source-specific minute increments.
 * Keep WHOOP's calibrated motion model; never apportion an already aggregated day.
 */
internal object WearAwareStepsInputs {
    data class WearEvent(val ts: Long, val wear: Wear)
    // Sparse WHOOP motion is normally around one record per minute.
    // A gap larger than this is missing coverage, not a movement increment.
    private const val MAX_MOTION_GAP_SECONDS = 120L

    fun whoop(
        gravity: List<GravitySample>,
        wearEvents: List<WearEvent>,
        calibration: StepsEstimateEngine.Calibration?,
    ): List<Sample> {
        val coefficient = calibration?.coefficient?.takeIf { it.isFinite() && it > 0.0 }
        val events = wearEvents.groupBy { it.ts }.map { (ts, rows) ->
            WearEvent(ts, rows.map { it.wear }.distinct().singleOrNull() ?: Wear.UNKNOWN)
        }.sortedBy { it.ts }
        val sorted = gravity.sortedBy { it.ts }.distinctBy { it.ts }
        if (events.isEmpty()) return emptyList()
        var index = 0
        var state = Wear.UNKNOWN
        var generation = 0
        var previous: GravitySample? = null
        var previousGeneration = -1
        val motion = linkedMapOf<Long, Double>()
        val minuteWear = linkedMapOf<Long, MutableSet<Wear>>()
        for (sample in sorted) {
            while (index < events.size && events[index].ts <= sample.ts) {
                val next = events[index++].wear
                if (next != state) { state = next; generation++ }
            }
            val minute = Math.floorDiv(sample.ts, 60L)
            minuteWear.getOrPut(minute) { linkedSetOf() }.add(state)
            val prev = previous
            if (state == Wear.WORN && previousGeneration == generation && prev != null &&
                sample.ts - prev.ts in 1L..MAX_MOTION_GAP_SECONDS &&
                prev.deviceId == sample.deviceId) {
                val delta = StepsEstimateEngine.dayMotionIntensity(listOf(prev, sample))
                if (delta.isFinite() && delta >= 0.0) motion[minute] = (motion[minute] ?: 0.0) + delta
            }
            previous = sample
            previousGeneration = generation
        }
        // An off-body transition inside the minute invalidates attribution for that minute.
        for (event in events) {
            minuteWear[Math.floorDiv(event.ts, 60L)]?.add(event.wear)
        }
        val raw = motion.values.sum()
        val total = if (coefficient != null && raw >= StepsEstimateEngine.MIN_MOTION_FOR_FIT)
            raw * coefficient else null
        val scale = if (total != null && total > StepsEstimateEngine.MAX_DAILY_STEPS)
            StepsEstimateEngine.MAX_DAILY_STEPS.toDouble() / total else 1.0
        return minuteWear.map { (minute, states) ->
            val wear = states.singleOrNull() ?: Wear.UNKNOWN
            val count = if (wear == Wear.WORN && total != null && coefficient != null)
                motion[minute]?.times(coefficient)?.times(scale) else null
            Sample(minute, Provider.WHOOP, wear, count)
        }
    }

    /** Legacy minute_steps were persisted only when ActivitySample.isWorn was true.
     * A newer explicit off-body record overrides that old implicit evidence.
     */
    fun helio(ts: Long, steps: Double?, observedWear: Wear?): Sample =
        Sample(Math.floorDiv(ts, 60L), Provider.HELIO,
            observedWear ?: if (steps != null) Wear.WORN else Wear.UNKNOWN, steps)
}

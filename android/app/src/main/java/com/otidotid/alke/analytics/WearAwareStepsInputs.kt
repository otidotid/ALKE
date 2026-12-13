package com.otidotid.alke.analytics

import com.otidotid.alke.data.GravitySample
import com.otidotid.alke.analytics.WearAwareStepsFusion.Provider
import com.otidotid.alke.analytics.WearAwareStepsFusion.Sample
import com.otidotid.alke.analytics.WearAwareStepsFusion.Wear

/** Timestamped wear evidence -> source-specific increments. No daily-total prorating. */
internal object WearAwareStepsInputs {
    data class WearEvent(val ts: Long, val wear: Wear)
    // WHOOP 4 motion is sparse (approximately minute granularity). Beyond two minutes
    // there is no reliable local attribution; leave the interval uncovered.
    private const val MAX_MOTION_GAP_SECONDS = 120L

    fun whoop(
        gravity: List<GravitySample>,
        wearEvents: List<WearEvent>,
        calibration: StepsEstimateEngine.Calibration?,
        fromMinute: Long,
        endExclusiveMinute: Long,
        helioSelectedMinutes: Set<Long> = emptySet(),
    ): List<Sample> {
        require(endExclusiveMinute >= fromMinute && endExclusiveMinute - fromMinute <= 1500)
        if (wearEvents.isEmpty()) return emptyList()
        val coefficient = calibration?.coefficient?.takeIf { it.isFinite() && it > 0.0 }
        val events = wearEvents.groupBy { it.ts }.map { (ts, rows) ->
            WearEvent(ts, rows.map { it.wear }.distinct().singleOrNull() ?: Wear.UNKNOWN)
        }.sortedBy { it.ts }
        var index = 0
        var state = Wear.UNKNOWN
        val minuteWear = linkedMapOf<Long, Wear>()
        for (minute in fromMinute until endExclusiveMinute) {
            val start = minute * 60L
            while (index < events.size && events[index].ts <= start) state = events[index++].wear
            var stable = state
            while (index < events.size && events[index].ts < start + 60L) {
                val next = events[index++].wear
                if (next != state) stable = Wear.UNKNOWN
                state = next
            }
            minuteWear[minute] = stable
        }
        val sorted = gravity.filter { Math.floorDiv(it.ts, 60L) in fromMinute until endExclusiveMinute }
            .sortedBy { it.ts }.distinctBy { it.ts }
        val motion = linkedMapOf<Long, Double>()
        val blocked = hashSetOf<Long>()
        for ((prev, sample) in sorted.zipWithNext()) {
            val first = Math.floorDiv(prev.ts, 60L)
            val last = Math.floorDiv(sample.ts, 60L)
            if (last in helioSelectedMinutes || minuteWear[last] != Wear.WORN) continue
            val eligible = sample.ts - prev.ts in 1L..MAX_MOTION_GAP_SECONDS &&
                prev.deviceId == sample.deviceId &&
                (first..last).all { minuteWear[it] == Wear.WORN && it !in helioSelectedMinutes }
            if (!eligible) {
                // A delta spanning a device/wear boundary cannot be attributed to WHOOP
                // without potentially recounting Helio steps. Leave it unknown.
                blocked += last
                continue
            }
            val delta = StepsEstimateEngine.dayMotionIntensity(listOf(prev, sample))
            if (delta.isFinite() && delta >= 0.0) motion[last] = (motion[last] ?: 0.0) + delta
            else blocked += last
        }
        blocked.forEach { motion.remove(it) }
        val raw = motion.values.sum()
        val total = if (coefficient != null && raw >= StepsEstimateEngine.MIN_MOTION_FOR_FIT)
            raw * coefficient else null
        val scale = if (total != null && total > StepsEstimateEngine.MAX_DAILY_STEPS)
            StepsEstimateEngine.MAX_DAILY_STEPS.toDouble() / total else 1.0
        return minuteWear.map { (minute, wear) ->
            val count = if (wear == Wear.WORN && total != null && coefficient != null)
                motion[minute]?.times(coefficient)?.times(scale) else null
            Sample(minute, Provider.WHOOP, wear, count)
        }
    }

    /** Shared compatibility reader for pre-minute_wear backups. The importer writes
     * minute_steps only under ActivitySample.isWorn, including zero steps. A present
     * explicit unknown/off/conflicting wear record overrides legacy step evidence.
     * Never expand one observed minute into neighbouring minutes. */
    fun confirmedHelioMinutes(
        explicit: List<Pair<Long, Double?>>,
        legacySteps: List<Pair<Long, Double?>>,
    ): Set<Long> {
        val byMinute = explicit.groupBy { Math.floorDiv(it.first, 60L) }
        val worn = byMinute.filterValues { records -> records.all { it.second == 1.0 } }.keys.toMutableSet()
        for ((ts, steps) in legacySteps) {
            val minute = Math.floorDiv(ts, 60L)
            if (minute !in byMinute && steps != null && steps.isFinite() &&
                steps in 0.0..254.0 && steps == kotlin.math.floor(steps)) worn.add(minute)
        }
        return worn
    }

    /** Legacy minute_steps were stored only if the actual ActivitySample.isWorn was true.
     * Explicit off-body overrides legacy implicit worn evidence at that timestamp.
     */
    fun helio(ts: Long, steps: Double?, observedWear: Wear?): Sample =
        Sample(Math.floorDiv(ts, 60L), Provider.HELIO,
            observedWear ?: if (steps != null) Wear.WORN else Wear.UNKNOWN, steps)
}

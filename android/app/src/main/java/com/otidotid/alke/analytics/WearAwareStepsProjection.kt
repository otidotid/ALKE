package com.otidotid.alke.analytics

import com.otidotid.alke.analytics.WearAwareStepsFusion.Provider
import com.otidotid.alke.analytics.WearAwareStepsFusion.Wear
import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.helio.HelioLab
import com.otidotid.alke.protocol.DeviceFamily
import java.time.Instant
import java.time.ZoneId
import org.json.JSONObject

/** Bank a separate, auditable candidate; never overwrite raw steps or the old calibrated estimate.
 * Only rebuild the existing local 14-day working set. No Bluetooth link state is consulted.
 */
internal object WearAwareStepsProjection {
    const val TOTAL = "steps_wear_fused"
    const val COVERED = "steps_wear_covered"
    const val EXPECTED = "steps_wear_expected"
    const val HELIO_MINUTES = "steps_wear_helio_minutes"
    const val WHOOP_MINUTES = "steps_wear_whoop_minutes"
    private val keys = listOf(TOTAL,COVERED,EXPECTED,HELIO_MINUTES,WHOOP_MINUTES)

    suspend fun refresh(
        repo: WhoopRepository,
        activeId: String,
        calibration: StepsEstimateEngine.Calibration?,
        nowSeconds: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        if (!HelioLab.enabled) return
        val devices = repo.pairedDevices()
        if (devices.none { it.id == HelioLab.ID }) return
        // This adapter is for the WHOOP 4 motion estimator. Do not reinterpret
        // a WHOOP 5 cumulative counter or combine multiple physical WHOOPs.
        val active = devices.firstOrNull { it.id == activeId }
        val whoop4s = devices.filter { DeviceFamily.confirmedRegistryFamily(it.model,it.brand) == DeviceFamily.WHOOP4 }
        val whoop = whoop4s.firstOrNull { it.id == activeId }
            ?: if (activeId == HelioLab.ID) whoop4s.singleOrNull() else null
        if (activeId != HelioLab.ID && (active == null || whoop == null)) return
        val today = Instant.ofEpochSecond(nowSeconds).atZone(zone).toLocalDate()
        val oldest = today.minusDays(13)
        val start = oldest.atStartOfDay(zone).toEpochSecond()
        val stop = Math.floorDiv(nowSeconds,60L)*60L
        if (stop <= start) return
        val limit = 30000 // greater than 14 days of minute records
        val steps = repo.stepEvidenceEvents(HelioLab.ID,"helio_minute_steps",start,stop-1,limit)
        val wear = repo.stepEvidenceEvents(HelioLab.ID,"helio_minute_wear",start,stop-1,limit)
        if (steps.size >= limit || wear.size >= limit) return
        fun value(json: String?): Double? = runCatching {
            JSONObject(json ?: "").getDouble("value").takeIf { it.isFinite() }
        }.getOrNull()
        val stepByTime = steps.associate { it.ts to value(it.payloadJSON) }
        val wearByTime = wear.associate { it.ts to when(value(it.payloadJSON)) {
            1.0 -> Wear.WORN
            0.0 -> Wear.OFF_BODY
            else -> Wear.UNKNOWN
        } }
        val helioByDay = (stepByTime.keys + wearByTime.keys).map { ts ->
            WearAwareStepsInputs.helio(ts,stepByTime[ts],wearByTime[ts])
        }.groupBy { Instant.ofEpochSecond(it.epochMinute*60L).atZone(zone).toLocalDate() }
        val whoopEvents = if (whoop != null)
            repo.stepWearEvents(whoop.id,start,stop-1,limit) else emptyList()
        if (whoopEvents.size >= limit) return
        val whoopWear = whoopEvents.map { row ->
            WearAwareStepsInputs.WearEvent(row.ts,when {
                row.kind.startsWith("WRIST_ON(") -> Wear.WORN
                row.kind.startsWith("WRIST_OFF(") -> Wear.OFF_BODY
                else -> Wear.UNKNOWN
            })
        }
        val target = repo.computedDeviceId(activeId)
        for (offset in 0L..13L) {
            val day = today.minusDays(offset)
            val from = day.atStartOfDay(zone).toEpochSecond()
            val to = minOf(stop,day.plusDays(1).atStartOfDay(zone).toEpochSecond())
            if (to <= from) continue
            val firstMinute = Math.floorDiv(from,60L)
            val endMinute = Math.floorDiv(to,60L)
            val helio = helioByDay[day].orEmpty()
            val helioOnly = WearAwareStepsFusion.resolve(helio,firstMinute,endMinute)
            val helioSelected = helioOnly.minutes.filter { it.selected == Provider.HELIO }
                .mapTo(hashSetOf()) { it.epochMinute }
            val gravity = if (whoop != null && whoopWear.isNotEmpty())
                repo.gravitySamplesForDevice(whoop.id,from,to-1,100000) else emptyList()
            // Missing/expired raw records cannot erase a previously persisted projection.
            if (helio.isEmpty() && gravity.isEmpty()) continue
            val whoopSamples = if (gravity.size < 100000)
                WearAwareStepsInputs.whoop(gravity,whoopWear,calibration,firstMinute,endMinute,helioSelected)
                else emptyList()
            val result = WearAwareStepsFusion.resolve(helio+whoopSamples,firstMinute,endMinute)
            val total = result.total
            val dayKey = day.toString()
            val rows = listOfNotNull(
                total?.let { MetricSeriesRow(target,dayKey,TOTAL,it.toDouble()) },
                MetricSeriesRow(target,dayKey,COVERED,result.coveredMinutes.toDouble()),
                MetricSeriesRow(target,dayKey,EXPECTED,(endMinute-firstMinute).toDouble()),
                MetricSeriesRow(target,dayKey,HELIO_MINUTES,result.minutes.count { it.selected==Provider.HELIO }.toDouble()),
                MetricSeriesRow(target,dayKey,WHOOP_MINUTES,result.minutes.count { it.selected==Provider.WHOOP }.toDouble())
            )
            repo.withStepsTransaction {
                val old = keys.associateWith { repo.metricSeries(target,it,dayKey,dayKey).firstOrNull()?.value }
                val changed = rows.filter { old[it.key] != it.value }
                if (changed.isNotEmpty()) repo.upsertMetricSeries(changed)
                if (total == null && old[TOTAL] != null) repo.deleteMetricSeriesPoint(target,dayKey,TOTAL)
            }
        }
    }
}

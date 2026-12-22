package com.otidotid.alke.analytics

// Provenance: ACSM level-running oxygen-cost equation, HR-reserve extrapolation and Nes/Uth baseline as stated below. The extrapolation, correction cap and multi-run calibration are ALKE adaptations, not a measured or independently validated VO2max.

import com.otidotid.alke.data.WorkoutRow
import kotlin.math.abs

/**
 * Conservative, on-device outdoor-running pace and submaximal VO2max estimator.
 *
 * The workout table already stores GPS distance, active duration, route and average HR.
 * No new database columns, cloud dependency or synthetic pace are needed.
 *
 * The ACSM level-running oxygen cost (3.5 + 0.2 * metres/minute) is extrapolated
 * using heart-rate reserve (HRR). This is a wellness estimate, NOT a lab VO2max.
 * A session imported from Health Connect or another provider may qualify using
 * independent distance and HR even without optional GPS route sharing.
 * A multi-run median gently calibrates the unchanged Nes/Uth baseline.
 */
object WorkoutPaceVo2Engine {
    const val LEGACY_VERSION = "vo2max-outdoor-run-pace-hrr-v1"
    const val ALGORITHM_VERSION = "vo2max-outdoor-run-pace-hrr-v2"
    const val REQUIRED_RUNS = 3
    const val LOOKBACK_DAYS = 42L
    // Swain et al. 1998 PMID 9502363: %HRR and %VO2 reserve during treadmill exercise.
    // INTERLIVE PMID 35072942: individual error remains even for exercise-based estimates.
    // All eligibility, blending and GPS thresholds below are ALKE heuristics.
    const val MAX_CORRECTION = 1.5

    data class Run(
        val startTs: Long,
        val paceSecPerKm: Double,
        val predictedVo2max: Double,
        val endTs: Long,
        val fromRoute: Boolean,
        val quality: Double,
    )

    data class Estimate(
        val value: Double,
        val baseline: Double,
        val runsUsed: Int,
        val medianPaceSecPerKm: Double,
        val medianRunVo2max: Double,
        val gpsDistances: Int,
        val weight: Double,
        val hrMax: Double,
    )

    /** Stored active duration wins over wall time (the latter includes workout pauses). */
    fun paceSecPerKm(row: WorkoutRow): Double? {
        val distance = row.distanceM?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val wallSeconds = (row.endTs - row.startTs).toDouble()
        val activeSeconds = row.durationS?.takeIf { it.isFinite() && it > 0.0 } ?: wallSeconds
        if (activeSeconds <= 0.0 || wallSeconds <= 0.0 || activeSeconds > wallSeconds + 2.0) return null
        return RouteMath.paceSecPerKm(distance, activeSeconds)
            ?.takeIf { it.isFinite() && it in 150.0..3600.0 }
    }

    // Health Connect may supply a route with no DistanceRecord. Never persist inferred distance.
    private fun routeDistance(row: WorkoutRow, derive: Boolean): Double? {
        val encoded = row.routePolyline?.takeIf { it.length in 24..100000 && it.all { ch -> ch.code in 63..126 } } ?: return null
        val route = runCatching { RouteMath.decode(encoded) }.getOrNull() ?: return null
        if (route.size < 12 || route.any { it.lat !in -90.0..90.0 || it.lon !in -180.0..180.0 }) return null
        if (derive) {
            // No point timestamps in the stored polyline. Reject sparse, clipped or discontinuous tracks.
            if (route.size >= 10000 || route.size < (row.endTs - row.startTs) / 10.0) return null
            if ((1 until route.size).any { RouteMath.haversineMeters(route[it-1], route[it]) > 100.0 }) return null
        }
        return RouteMath.totalMeters(route).takeIf { it.isFinite() && it > 0.0 }
    }

    /** Require real outdoor GPS geometry or independent imported distance and HR. */
    fun qualifiedRun(row: WorkoutRow, restingHr: Double, hrMax: Double): Run? {
        if (!row.sport.equals("Running", ignoreCase = true)) return null
        if (restingHr !in 35.0..105.0 || hrMax !in 140.0..230.0 || hrMax - restingHr < 60.0) return null
        val elapsed = row.durationS?.takeIf { it.isFinite() && it > 0 } ?: (row.endTs - row.startTs).toDouble()
        if (elapsed !in 1200.0..9000.0 || row.endTs <= row.startTs) return null
        val source = row.source.trim().lowercase()
        val trustedImport = source.isNotBlank() && source !in setOf("manual", "auto-detected", "detected", "alke") &&
            !source.endsWith("-alke") && row.deviceId.isNotBlank()
        val derive = row.distanceM == null
        if (derive && (!trustedImport || source != "health-connect")) return null
        val gps = if (!row.routePolyline.isNullOrBlank()) routeDistance(row, derive) ?: return null else null
        val distance = row.distanceM ?: gps ?: return null
        if (distance !in 2500.0..42000.0 || (gps == null && !trustedImport)) return null
        if (gps != null && abs(gps - distance) / distance > 0.20) return null
        val pace = paceSecPerKm(if (derive) row.copy(distanceM = distance) else row) ?: return null
        if (3600.0 / pace !in 7.0..18.0) return null
        val avgHr = row.avgHr?.toDouble() ?: return null
        val peakHr = row.maxHr?.toDouble()
        if (peakHr != null && (peakHr < avgHr || peakHr > hrMax + 12.0)) return null
        val reserveFraction = (avgHr - restingHr) / (hrMax - restingHr)
        if (reserveFraction !in 0.50..0.90) return null
        // Easier efforts magnify HR errors. Require a recorded track and a longer sample.
        if (reserveFraction < 0.60 && (gps == null || elapsed < 1800)) return null

        // ACSM flat-running gross VO2 estimate; extrapolate the exercise component by HRR.
        val metabolicCost = 3.5 + (0.2 * (distance / elapsed * 60.0)) / reserveFraction
        if (!metabolicCost.isFinite() || metabolicCost !in 25.0..80.0) return null
        val quality = (if (derive) 0.8 else 1.0) *
            (if (reserveFraction < 0.60) 0.6 else 1.0) *
            (if (peakHr == null || peakHr - avgHr > 30) 0.65 else 1.0) *
            (if (elapsed > 7200 || elapsed < (row.endTs - row.startTs) * 0.90) 0.7 else 1.0)
        return Run(row.startTs, pace, metabolicCost, row.endTs, derive, quality)
    }

    /** Historical snapshots never consume workouts recorded after the snapshot's end. */
    fun estimate(
        workouts: List<WorkoutRow>,
        baseline: Double,
        restingHr: Double,
        hrMax: Double,
        asOfEpochSeconds: Long,
    ): Estimate? {
        if (!baseline.isFinite() || baseline !in 15.0..85.0 || asOfEpochSeconds <= 0L) return null
        val from = asOfEpochSeconds - LOOKBACK_DAYS * 86400L
        if (!hrMax.isFinite() || !restingHr.isFinite()) return null
        // One independent vote per local training day. Rank evidence before taking the latest eight.
        val zone = java.time.ZoneId.systemDefault()
        val eligible = workouts.asSequence()
            .filter { it.startTs >= from && it.endTs <= asOfEpochSeconds && it.endTs > it.startTs }
            .mapNotNull { qualifiedRun(it, restingHr, hrMax) }
            .sortedWith(compareByDescending<Run> { it.quality }.thenByDescending { it.startTs }
                .thenByDescending { it.endTs }.thenBy { it.predictedVo2max })
            .distinctBy { java.time.Instant.ofEpochSecond(it.startTs).atZone(zone).toLocalDate() }
            .sortedByDescending { it.startTs }
            .fold(mutableListOf<Run>()) { runs, run ->
                if (runs.size < 8 && (runs.isEmpty() || run.endTs <= runs.last().startTs)) runs.add(run)
                runs
            }
        if (eligible.size < REQUIRED_RUNS) return null

        fun median(xs: List<Double>): Double {
            val sorted = xs.sorted()
            return if (sorted.size % 2 == 1) sorted[sorted.size / 2]
            else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        val roughMedian = median(eligible.map { it.predictedVo2max })
        val consistent = eligible.filter { abs(it.predictedVo2max - roughMedian) <= 7.0 }
        if (consistent.size < REQUIRED_RUNS) return null

        val runMedian = median(consistent.map { it.predictedVo2max })
        val paceMedian = median(consistent.map { it.paceSecPerKm })
        val spread = median(consistent.map { abs(it.predictedVo2max - runMedian) })
        val quality = consistent.map { it.quality }.average()
        val support = ((consistent.size - 4) / 4.0).coerceIn(0.0, 1.0)
        val freshness = (1.0 - (asOfEpochSeconds - consistent.first().endTs) / (42.0 * 86400)).coerceIn(0.0, 1.0)
        val agreement = 1.0 / (1.0 + spread * spread / 9.0)
        val gap = runMedian - baseline
        // Increase influence only for repeatable evidence. Large disagreements merit caution.
        val trust = quality * agreement * freshness
        val weight = (0.10 + 0.20 * support * ((abs(gap) - 1.0) / 3.0).coerceIn(0.0, 1.0)) * trust
        val cap = (0.50 + (MAX_CORRECTION - 0.50) * support) * trust
        val correction = (gap * weight).coerceIn(-cap, cap)
        return Estimate(
            value = (baseline + correction).coerceIn(15.0, 85.0),
            baseline = baseline,
            runsUsed = consistent.size,
            medianPaceSecPerKm = paceMedian,
            medianRunVo2max = runMedian,
            gpsDistances = consistent.count { it.fromRoute },
            weight = weight,
            hrMax = hrMax,
        )
    }
}

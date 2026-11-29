package com.otidotid.alke.analytics

import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.data.ScoreInputProvenanceRow
import java.time.LocalDate

/**
 * Read-only weekly adapter. Inputs are the existing canonical merged daily
 * rows and the existing VO2 output rows, including the current publication
 * candidate. No source engine, schema, UI, or original score is changed.
 * The caller must use the exact Saturday anchor of the production pipeline.
 */
internal object FitnessAgeV2WeeklyCandidate {
    /**
     * Read the canonical repository's existing outputs, never raw HR or snapshots.
     * Called only for an eligible Saturday; no write, no source-engine invocation.
     * The production caller must still supply validated behavioral evidence before
     * replacing a headline. This read path does not activate the candidate.
     */
    suspend fun read(
        repo: WhoopRepository,
        importedDeviceId: String,
        saturday: String,
        age: Double,
        sex: String,
        currentVo2: MetricSeriesRow?,
        freshDaily: List<DailyMetric> = emptyList(),
        aerobicGuidelineMet: Boolean? = null,
        strengthGuidelineMet: Boolean? = null,
        metabolic: FitnessAgeV2Candidate.MetabolicEvidence = FitnessAgeV2Candidate.MetabolicEvidence(),
    ): FitnessAgeV2Candidate.Result? {
        val anchor = runCatching { LocalDate.parse(saturday) }.getOrNull() ?: return null
        if (anchor.dayOfWeek != java.time.DayOfWeek.SATURDAY) return null
        val from = FitnessAgeV2Research.window(anchor).from.toString()
        val daily = (repo.daysMerged(importedDeviceId) + freshDaily)
            .filter { it.day in from..saturday }.associateBy { it.day }.values.toList()
        val historical = repo.metricSeriesComputedUnion(importedDeviceId, "vo2max_est", from, saturday)
        // The current computed point is supplied by the existing publication path.
        // Older points must have a matching estimator trace; never interpret an
        // arbitrary imported or unversioned number as measured CPET.
        val vo2 = ArrayList<MetricSeriesRow>()
        for (row in historical) {
            if (row.day == saturday || row.key != "vo2max_est" || row.day !in from..saturday) continue
            val trace = repo.scoreInputDetails(row.deviceId, row.day, row.key)
            if (hasKnownEstimator(row, trace)) vo2.add(row)
        }
        // Bounded existing workout output only. Unknown strength remains unknown;
        // even a truncated result can establish a positive lower bound.
        val zone = java.time.ZoneId.systemDefault()
        val bounds = FitnessAgeV2Evidence.bounds(anchor, zone)
        val workouts = if (strengthGuidelineMet == null)
            repo.workoutsForPaceCalibration(bounds.start, bounds.end - 1, limit = 1000)
            else emptyList()
        val strength = strengthGuidelineMet ?:
            FitnessAgeV2Evidence.strengthGuidelineEvidence(workouts, anchor, zone)
        return compare(saturday, age, sex, daily, vo2, currentVo2,
            aerobicGuidelineMet, strength, metabolic)
    }

    internal fun hasKnownEstimator(row: MetricSeriesRow, trace: ScoreInputProvenanceRow?): Boolean {
        if (trace == null || row.key != "vo2max_est" ||
            trace.deviceId != row.deviceId || trace.day != row.day || trace.key != row.key) return false
        return when (trace.sourceId) {
            "nes" -> trace.algorithmVersion == FitnessAgeEngine.ALGORITHM_VERSION
            "uth" -> trace.algorithmVersion == "vo2max-uth-hr-ratio-v1"
            "pace" -> trace.algorithmVersion == WorkoutPaceVo2Engine.ALGORITHM_VERSION
            else -> false
        }
    }

    fun compare(
        saturday: String,
        age: Double,
        sex: String,
        daily: List<DailyMetric>,
        historicalVo2: List<MetricSeriesRow>,
        currentVo2: MetricSeriesRow?,
        aerobicGuidelineMet: Boolean? = null,
        strengthGuidelineMet: Boolean? = null,
        metabolic: FitnessAgeV2Candidate.MetabolicEvidence = FitnessAgeV2Candidate.MetabolicEvidence(),
    ): FitnessAgeV2Candidate.Result? {
        val anchor = runCatching { LocalDate.parse(saturday) }.getOrNull() ?: return null
        if (anchor.dayOfWeek != java.time.DayOfWeek.SATURDAY) return null
        val history = (historicalVo2 + listOfNotNull(currentVo2))
            .filter { it.key == "vo2max_est" }
            .associateBy { it.day }.values.mapNotNull { row ->
                runCatching { LocalDate.parse(row.day) }.getOrNull()?.let {
                    FitnessAgeV2Candidate.Vo2(it, row.value)
                }
            }
        return FitnessAgeV2Candidate.calculate(age, sex, anchor, history,
            FitnessAgeV2Evidence.daily(daily, anchor),
            aerobicGuidelineMet, strengthGuidelineMet, metabolic)
    }
    /**
     * Experimental V2 publication on the development branch only. Never apply
     * a new estimate to historical backfill, other keys or incomplete evidence.
     * Method metadata identifies the provisional model and its limitations.
     */
    fun publication(
        rows: List<MetricSeriesRow>,
        provenance: List<ScoreInputProvenanceRow>,
        saturday: String,
        result: FitnessAgeV2Candidate.Result?,
    ): Pair<List<MetricSeriesRow>, List<ScoreInputProvenanceRow>> {
        val anchor = runCatching { LocalDate.parse(saturday) }.getOrNull()
        if (anchor?.dayOfWeek != java.time.DayOfWeek.SATURDAY ||
            result == null || !result.estimatedAge.isFinite()) return rows to provenance
        val headline = rows.singleOrNull { it.key == "fitness_age" && it.day == saturday }
            ?: return rows to provenance
        val trace = provenance.singleOrNull {
            it.key == headline.key && it.day == headline.day && it.deviceId == headline.deviceId
        } ?: return rows to provenance
        val window = FitnessAgeV2Research.window(anchor)
        val summary = "ALKE multifactor wellness estimate; product heuristic, not a clinically validated combined age; " +
            "90-day window=${window.from} through ${window.through}; " +
            "estimated VO2 median=${result.vo2Median}; FRIEND reference=${result.referenceVo2}; " +
            "VO2 weeks=${result.vo2Weeks}; observed daily rows=${result.observedDays}; " +
            "historical VO2 estimator provenance required; all VO2 values are estimates, not CPET; " +
            "illustrative age slope=${FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR}; " +
            "sensitivity scenarios=${result.sensitivityLow} to ${result.sensitivityHigh}; " +
            "contrasts (not additive)=" + result.contrasts.joinToString { "${it.key}=${it.years}" } +
            "; product adjustments=" + result.adjustments.joinToString { "${it.key}=${it.years}" } +
            "; bounded adjustment=${result.adjustmentTotal}; secondary coefficients are ALKE policy, not clinical calibration"
        return rows.map { if (it == headline) it.copy(value = result.estimatedAge) else it } to
            provenance.map { if (it == trace) it.copy(
                algorithmVersion = FitnessAgeV2Candidate.VERSION, observedInputs = summary,
            ) else it }
    }
}

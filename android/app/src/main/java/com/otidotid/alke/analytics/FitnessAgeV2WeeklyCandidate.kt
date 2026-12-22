package com.otidotid.alke.analytics

import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.data.ScoreInputProvenanceRow
import java.time.LocalDate
import com.otidotid.alke.ui.WorkoutEditing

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
        metabolicAiDelta: Double? = null,
        v4Profile: UserProfile? = null,
        v4Lean: FitnessAgeV4Evidence.Lean? = null,
    ): FitnessAgeV2Candidate.Result? {
        val anchor = runCatching { LocalDate.parse(saturday) }.getOrNull() ?: return null
        if (anchor.dayOfWeek != java.time.DayOfWeek.SATURDAY) return null
        val from = FitnessAgeV2Research.window(anchor).from.toString()
        val daily = repo.fitnessAgeDailyHistory(importedDeviceId, from, saturday, freshDaily)
            // Saturday's step counter is not a completed daily exposure.
            .map { if (it.day == saturday) it.copy(steps = null) else it }
        val historical = repo.metricSeriesComputedUnion(importedDeviceId, "vo2max_est", from, saturday) +
            repo.fitnessAgeLegacyIds(importedDeviceId).flatMap {
                repo.metricSeries(it, "vo2max_est", from, saturday)
            }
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
        val raw = repo.workoutsForPaceCalibration(bounds.start,
            anchor.atStartOfDay(zone).toEpochSecond() - 1, limit = 1000)
        val workouts = WorkoutEditing.dedupCrossSource(
            WorkoutEditing.filterDismissed(raw, repo.dismissedDetectedUnion(importedDeviceId)))
        val dose = if (raw.size < 1000)
            FitnessAgeV3Evidence.dose(workouts, anchor.minusDays(89), anchor.minusDays(1), zone)
            else FitnessAgeV3Evidence.Dose(null, null, null, null)
        val strength = strengthGuidelineMet ?:
            FitnessAgeV2Evidence.strengthGuidelineEvidence(workouts, anchor, zone)
        val evidence = FitnessAgeV2Evidence.daily(daily, anchor)
        // Do not replace a longitudinal headline with a cardio-only estimate.
        if (evidence.sleepDays < 28 || evidence.hrvDays < 28) return null
        val base = compare(saturday, age, sex, daily, vo2.distinctBy { it.day }, currentVo2,
            aerobicGuidelineMet, strength, metabolic) ?: return null
        val v3 = FitnessAgeV3Candidate.calculate(age, sex, base, dose, metabolicAiDelta) ?: return null
        // V4 is read-only. Existing canonical session/HR reads, with a fixed session
        // and sample budget. Do not infer missing zones from average HR or imported splits.
        val candidate = if (v4Profile != null) {
            val timing = optionalEvidence {
                FitnessAgeV4Evidence.timing(repo.allSleepSessionsUnion(importedDeviceId, days=92),anchor,zone)
            }
            val activity = v4Profile.fitnessAgeHrModel?.let { model ->
                optionalEvidence {
                    val selected = FitnessAgeV4Evidence.nonoverlapping(workouts)
                        .filter { it.startTs >= bounds.start && it.endTs <= anchor.atStartOfDay(zone).toEpochSecond() }
                        .takeLast(FitnessAgeV4Evidence.MAX_ACTIVITY_SESSIONS)
                    val sessions = ArrayList<FitnessAgeV4Evidence.Session>()
                    for (row in selected) {
                        if (row.endTs-row.startTs !in 60L..8L*3600L) continue
                        val samples = repo.hrSamplesUnion(importedDeviceId,row.startTs,row.endTs,
                            FitnessAgeV4Evidence.MAX_HR_SAMPLES)
                        FitnessAgeV4Evidence.session(row,samples,model,zone)?.let { sessions.add(it) }
                    }
                    FitnessAgeV4Evidence.activity(sessions,anchor).copy(zoneModel = "${model.method} bpm lower=${model.lower.joinToString("/")}, HRmax=${model.maxHr}, RHR=${model.restingHr}, confidence=${model.confidence}")
                }
            }
            FitnessAgeV4Candidate.calculate(age,v3,evidence,timing,v4Lean,activity)
        } else v3
        val previous = repo.latestMetricComputedUnion(importedDeviceId, "fitness_age")
        val previousTrace = previous?.let { repo.scoreInputDetails(it.deviceId, it.day, it.key) }
        return candidate.takeIf { retainsMeasuredFactors(previousTrace, it) }
    }

    private suspend fun <T> optionalEvidence(block: suspend () -> T): T? = try { block() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    /** A lost factor is unknown, not evidence of either ageing or improvement. */
    internal fun retainsMeasuredFactors(
        previous: ScoreInputProvenanceRow?, candidate: FitnessAgeV2Candidate.Result,
    ): Boolean {
        if (!FitnessAgeV3Candidate.longitudinal(previous?.algorithmVersion)) return true
        val recorded = previous?.observedInputs.orEmpty()
            .substringAfter("product adjustments=", "").substringBefore(";")
        val known = Regex("(sleep_policy|hrv_policy|steps_policy|strength_policy|metabolic_policy|lean_policy)=")
            .findAll(recorded).map { it.groupValues[1] }.toSet()
        // Revoking an AI estimate is an explicit model-input change, not missing data.
        val previousAi = previous?.algorithmVersion in setOf(FitnessAgeV3Candidate.AI_VERSION,FitnessAgeV4Candidate.AI_VERSION)
        val required = when {
            previousAi && !candidate.metabolicAi -> known - "metabolic_policy"
            candidate.metabolicAi -> known - "lean_policy"
            else -> known
        }
        if (!candidate.adjustments.map { it.key }.toSet().containsAll(required)) return false
        if (!FitnessAgeV4Candidate.isV4(previous?.algorithmVersion)) return true
        val priorV4 = previous?.observedInputs.orEmpty().substringAfter("v4 scored=", "")
            .substringBefore(";").split(",").filter { it.isNotBlank() }.toSet()
        return candidate.v4Scored.containsAll(if (candidate.metabolicAi) priorV4-"lean" else priorV4)
    }

    /** Fail closed on insufficient evidence: keep prior headline and its factors.
     *  Independent VO2 observations still publish, so cold-start can accumulate coverage.
     */
    internal fun publicationOrHold(
        rows: List<MetricSeriesRow>,
        provenance: List<ScoreInputProvenanceRow>,
        saturday: String,
        result: FitnessAgeV2Candidate.Result?,
        allowInitialLegacy: Boolean = false,
    ): Pair<List<MetricSeriesRow>, List<ScoreInputProvenanceRow>> {
        if (result == null && allowInitialLegacy) return rows to provenance
        val output = publication(rows, provenance, saturday, result)
        val publishedV2 = output.second.any {
            it.day == saturday && it.key == "fitness_age" &&
                it.algorithmVersion == result?.algorithmVersion
        }
        if (result != null && publishedV2) return output
        fun held(day: String, key: String) = day == saturday &&
            (key == "fitness_age" || key == "fitness_age_confidence" || key.startsWith("fitness_factor_"))
        return rows.filterNot { held(it.day, it.key) } to
            provenance.filterNot { held(it.day, it.key) }
    }

    internal fun hasKnownEstimator(row: MetricSeriesRow, trace: ScoreInputProvenanceRow?): Boolean {
        if (trace == null || row.key != "vo2max_est" ||
            trace.deviceId != row.deviceId || trace.day != row.day || trace.key != row.key) return false
        return when (trace.sourceId) {
            "nes" -> trace.algorithmVersion == FitnessAgeEngine.ALGORITHM_VERSION
            "uth" -> trace.algorithmVersion == "vo2max-uth-hr-ratio-v1"
            "pace" -> trace.algorithmVersion == WorkoutPaceVo2Engine.ALGORITHM_VERSION ||
                trace.algorithmVersion == WorkoutPaceVo2Engine.LEGACY_VERSION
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
        val v3 = FitnessAgeV3Candidate.isV3(result.algorithmVersion) || FitnessAgeV4Candidate.isV4(result.algorithmVersion)
        val summary = "ALKE multifactor wellness estimate; product heuristic, not a clinically validated combined age; " +
            "90-day window=${window.from} through ${window.through}; " +
            "estimated VO2 median=${result.vo2Median}; FRIEND reference=${result.referenceVo2}; " +
            "VO2 weeks=${result.vo2Weeks}; observed daily rows=${result.observedDays}; " +
            "historical VO2 estimator provenance required; all VO2 values are estimates, not CPET; " +
            (if (v3) "cardio median-equivalent midpoint=${result.cardioReferenceAge}; reference boundary=${result.cardioBoundary}; cardio weight=${AlkeWeightedFitnessAge.CORE_WEIGHT}; strength minutes/week=${result.strengthMinutes}; strength budget years=${FitnessAgeV3Candidate.STRENGTH_BUDGET_YEARS}; "
             else "illustrative age slope=${FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR}; sensitivity scenarios=${result.sensitivityLow} to ${result.sensitivityHigh}; ") +
            "contrasts (not additive)=" + result.contrasts.joinToString { "${it.key}=${it.years}" } +
            "; product adjustments=" + result.adjustments.joinToString { "${it.key}=${it.years}" } +
            "; bounded adjustment=${result.adjustmentTotal}; secondary coefficients are ALKE policy, not clinical calibration" +
            (result.v4Evidence?.let { "; " + it } ?: "") +
            (if (result.metabolicAi) "; " + trace.observedInputs.orEmpty() else "")
        return rows.map {
            if (it == headline) it.copy(value = result.estimatedAge)
            else if (v3 && it.day == saturday && it.deviceId == headline.deviceId &&
                it.key == "fitness_age_confidence") it.copy(value = 1.0)
            else it
        } to provenance.map {
            if (it == trace) it.copy(algorithmVersion = result.algorithmVersion, observedInputs = summary)
            else if (result.metabolicAi && it.day == saturday && it.deviceId == headline.deviceId &&
                it.key == "fitness_factor_metabolic_delta") it.copy(observedInputs = summary)
            else it
        }
    }
}

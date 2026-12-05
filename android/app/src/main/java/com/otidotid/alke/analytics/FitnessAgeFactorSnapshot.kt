package com.otidotid.alke.analytics

import com.otidotid.alke.data.MetricSeriesRow
import com.otidotid.alke.data.ScoreInputProvenanceRow

/** Read-only pairing: an old AI factor must not outlive the score calculation that produced it. */
internal fun currentFitnessAgeMetabolicFactor(
    scoreSource: String,
    scoreDay: String,
    scoreProvenance: ScoreInputProvenanceRow?,
    factor: MetricSeriesRow?,
    factorProvenance: ScoreInputProvenanceRow?,
): MetricSeriesRow? {
    if (factor == null || factor.deviceId != scoreSource || factor.day != scoreDay ||
        factor.key != "fitness_factor_metabolic_delta") return null
    // No legacy delta may be attributed to a V2 score until a V2 metabolic
    // component with matching score provenance has been implemented.
    if (scoreProvenance?.algorithmVersion?.startsWith("fitness-age-v2-") == true) return null
    if (scoreProvenance?.algorithmVersion in setOf(FitnessAgeV3Candidate.VERSION, FitnessAgeV4Candidate.VERSION)) {
        val offsets = scoreProvenance?.observedInputs.orEmpty().substringAfter("product adjustments=", "").substringBefore(";")
        val actual = offsets.split(",").map { it.trim() }.firstOrNull { it.startsWith("metabolic_policy=") }
            ?.substringAfter("=")?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..2.0 }
        return actual?.let { factor.copy(value=it) }
    }
    val legacyAi = MetabolicFitnessAge.ALGORITHM_VERSION
    val newAi = AlkeWeightedFitnessAge.AI_ALGORITHM_VERSION
    // Composite headlines and their metabolic factors may use different version IDs.
    val scoreAi = scoreProvenance?.algorithmVersion in setOf(legacyAi, newAi, FitnessAgeV3Candidate.AI_VERSION, FitnessAgeV4Candidate.AI_VERSION)
    val factorAi = factorProvenance?.algorithmVersion == legacyAi
    if (!scoreAi && !factorAi) return factor
    if (!scoreAi || !factorAi) return null
    fun matches(trace: ScoreInputProvenanceRow?, key: String, versions: Set<String>) = trace != null &&
        trace.deviceId == scoreSource && trace.sourceId == scoreSource && trace.day == scoreDay &&
        trace.key == key && trace.algorithmVersion in versions
    if (!matches(scoreProvenance, "fitness_age", setOf(legacyAi, newAi, FitnessAgeV3Candidate.AI_VERSION, FitnessAgeV4Candidate.AI_VERSION)) ||
        !matches(factorProvenance, factor.key, setOf(legacyAi))) return null
    // Both rows are written with the same captured weekly context, including the immutable request ID.
    val captured = scoreProvenance?.observedInputs?.takeIf { it.isNotBlank() } ?: return null
    return factor.takeIf { factorProvenance?.observedInputs == captured }
}

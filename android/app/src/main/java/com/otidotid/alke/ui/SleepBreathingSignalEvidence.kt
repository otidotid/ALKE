package com.otidotid.alke.ui

import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.helio.HelioLab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.util.Locale
import org.json.JSONObject

/** Descriptive observations, never a trained classifier or a hypopnea event count. */
internal object SleepBreathingSignalEvidence {
    data class Summary(val count: Int, val minimum: Double?, val median: Double?, val maximum: Double?) {
        fun describe(): String {
            fun fmt(v: Double?) = v?.let { String.format(Locale.US, "%.1f", it) } ?: "unavailable"
            return if (count == 0) "unavailable" else
                "$count recorded samples; observed min/median/max ${fmt(minimum)}/${fmt(median)}/${fmt(maximum)}"
        }
    }

    internal fun summarize(values: List<Double>, range: ClosedFloatingPointRange<Double>): Summary {
        val sorted = values.filter { it.isFinite() && it in range }.sorted()
        if (sorted.isEmpty()) return Summary(0, null, null, null)
        val n = sorted.size
        val median = if (n % 2 == 0) (sorted[n/2 - 1] + sorted[n/2]) / 2 else sorted[n/2]
        return Summary(n, sorted.first(), median, sorted.last())
    }

    suspend fun read(repo: WhoopRepository, activeId: String, startTs: Long?, endTs: Long?): String =
        withContext(Dispatchers.IO) {
            if (startTs == null || endTs == null || startTs <= 0L ||
                endTs - startTs !in 3L * 3600L..16L * 3600L ||
                endTs > System.currentTimeMillis()/1000L - 600L) return@withContext "Selected completed sleep window unavailable."
            val lines = mutableListOf<String>()
            for (id in repo.hypopneaSourceIds(activeId)) {
                // Match the actual detector's eligibility rules for each source. Do not combine
                // sparse samples across devices to manufacture adequate coverage.
                val rr = repo.hypopneaRrForSource(activeId, id, startTs, endTs)
                val hr = repo.hrBucketsForDevice(id, startTs, endTs, bucketSeconds = 5L)
                val isHelio = id == HelioLab.ID
                val wear = if (isHelio) com.otidotid.alke.analytics.WearAwareStepsInputs.confirmedHelioMinutes(
                    repo.stepEvidenceEvents(id, "helio_minute_wear", startTs, endTs-1L, 2000)
                        .map { it.ts to runCatching { JSONObject(it.payloadJSON).optDouble("value") }.getOrNull() },
                    repo.stepEvidenceEvents(id, "helio_minute_steps", startTs, endTs-1L, 2000)
                        .map { it.ts to runCatching { JSONObject(it.payloadJSON).optDouble("value") }.getOrNull() },
                ) else emptySet<Long>()
                val support = if (isHelio) wear.isNotEmpty() else
                    repo.respSamples(id, startTs, endTs, limit = 65000).any { it.ts in startTs until endTs } ||
                    repo.gravitySamplesForDevice(id, startTs, endTs, limit = 65000).any { it.ts in startTs until endTs }
                val effectiveHr = if (isHelio) hr.filter { it.bucket / 60L in wear } else hr
                val quality = com.otidotid.alke.analytics.SleepHypopneaRiskEngine.inputCoverage(
                    startTs, endTs, rr, effectiveHr, support)
                val rrPct = String.format(Locale.US, "%.1f", quality.rrFraction * 100.0)
                val hrPct = String.format(Locale.US, "%.1f", quality.hrFraction * 100.0)
                val source = if (isHelio) "Helio" else "Wearable source"
                lines += "$source detector coverage: usable beat-interval bins $rrPct%; usable pulse bins $hrPct%; " +
                    "beat-interval eligible=${quality.rrEligible}; pulse eligible=${quality.hrEligible}; supporting wear/motion/respiration present=$support. " +
                    "Continuous qualifying beat bins=${quality.rrContinuousBins}; continuous qualifying pulse bins=${quality.hrContinuousBins}. These are engineering eligibility checks only, not diagnostic confidence."
                if (isHelio) lines += "Helio confirmed-wear minutes: ${wear.size}; pulse eligibility uses only confirmed worn minutes."
                val seconds = repo.sleepBreathingWaveformSeconds(id, startTs, endTs)
                lines += "$source raw PPG-record seconds: $seconds out of ${endTs-startTs}. Presence alone is not waveform quality or classifier eligibility. Zero means no waveform records available, not zero breathing events."
                if (id == HelioLab.ID) {
                    fun value(payload: String) = runCatching { JSONObject(payload).optDouble("value") }
                        .getOrNull() ?: Double.NaN
                    val oxygen = repo.stepEvidenceEvents(id, "helio_sleep_spo2", startTs, endTs-1L, 65000)
                        .distinctBy { it.ts }.map { value(it.payloadJSON) }
                    val resp = repo.stepEvidenceEvents(id, "helio_resp", startTs, endTs-1L, 65000)
                        .distinctBy { it.ts }.map { value(it.payloadJSON) }
                    lines += "Helio sampled sleep oxygen (%): " + summarize(oxygen, 80.0..100.0).describe()
                    lines += "Helio sampled breathing rate (breaths/min): " + summarize(resp, 4.0..40.0).describe()
                    lines += "Sparse observations are not continuous saturation, airflow or ODI. Do not infer durations below a threshold, event counts, or separate apnea/hypopnea from these summaries."
                }
            }
            (lines.ifEmpty { listOf("No additional raw waveform or Helio summary evidence found for this window.") } +
                "No validated separate event classifier is available in this build. Hypopnea-specific risk is not assessed.").joinToString("\n")
        }
}

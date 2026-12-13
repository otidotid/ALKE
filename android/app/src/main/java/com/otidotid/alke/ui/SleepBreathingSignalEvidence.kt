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
                val seconds = repo.sleepBreathingWaveformSeconds(id, startTs, endTs)
                if (seconds > 0) lines += "A wearable source contains $seconds raw PPG-record seconds out of ${endTs-startTs} seconds. This is availability only, not quality or a valid classifier input."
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

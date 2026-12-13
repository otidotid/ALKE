package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.analytics.SleepHypopneaRiskEngine
import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.WhoopRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** Context for the opened sleep insight. Reuse the canonical sleep resolver, not the list of
 * screens previously visited. Historical re-analysis is read-only and cannot change daily scores. */
internal object SleepBreathingHistory {
    data class Night(
        val day: LocalDate,
        val daily: DailyMetric?,
        val mainSleepMinutes: Long?,
        val screening: SleepHypopneaRiskEngine.Assessment?,
    ) {
        val hasSleepEvidence: Boolean get() = mainSleepMinutes != null ||
            daily?.let { d -> (d.totalSleepMin ?: 0.0) > 0.0 || d.respRateBpm != null ||
                d.spo2Pct != null || d.sleepHrOnly == true } == true
    }

    internal fun describe(day: LocalDate, rows: List<Night>): String {
        val bounded = rows.filter { !it.day.isAfter(day) && !it.day.isBefore(day.minusDays(13)) }
            .distinctBy { it.day }.sortedBy { it.day }
        val seven = bounded.filter { !it.day.isBefore(day.minusDays(6)) }
        fun count(list: List<Night>) = "sleep evidence nights=${list.count { it.hasSleepEvidence }}; " +
            "CVHR assessed nights=${list.count { it.screening?.isReady == true }}"
        fun num(value: Double?) = value?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.1f", it) } ?: "unknown"
        return listOf(
            "7-day recorded sleep history: " + count(seven),
            "14-day recorded sleep history: " + count(bounded),
            "Dated nightly observations (daily sleep aggregates, not event counts or continuous oximetry):",
        ).plus(bounded.filter { it.hasSleepEvidence || it.screening?.isReady == true }.map { n ->
            val d = n.daily
            "${n.day}: main sleep span min=${n.mainSleepMinutes ?: "unknown"}; total sleep min=${num(d?.totalSleepMin)}; " +
                "mean sleep respiratory rate=${num(d?.respRateBpm)} breaths/min; mean sleep SpO2=${num(d?.spo2Pct)}%; " +
                "RHR=${d?.restingHr ?: "unknown"} bpm; HRV RMSSD=${num(d?.avgHrv)} ms; " +
                "CVHR screening=${n.screening?.takeIf { it.isReady }?.risk?.name ?: "not assessed"}; " +
                "CVHR patterns/observed hour=${num(n.screening?.cvhrPatternsPerHour)}; " +
                "observed pulse min=${n.screening?.validMinutes?.takeIf { it > 0 } ?: "unknown"}; " +
                "source=${n.screening?.source ?: "unknown"}; partial observed sections=${n.screening?.partialCoverage ?: "unknown"}"
        }).plus("Sleep history and CVHR screening history have different coverage. Missing metrics or absent screening must never be counted as normal. Mean nightly SpO2/respiratory rate cannot separate apnea from hypopnea.").joinToString("\n")
    }

    suspend fun read(context: Context, repo: WhoopRepository, activeId: String,
                     day: LocalDate, selected: SleepHypopneaRiskEngine.Assessment,
                     idle: () -> Boolean): List<Night> = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis() / 1000L
        val first = day.minusDays(13)
        val from = first.minusDays(1).atStartOfDay(zone).toEpochSecond()
        val until = minOf(day.plusDays(1).atStartOfDay(zone).toEpochSecond(), now)
        if (until <= from) return@withContext emptyList()
        suspend fun <T> readOr(fallback: T, block: suspend () -> T): T = try {
            block()
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { fallback }

        val daily = readOr(emptyList<DailyMetric>()) { repo.daysMerged(activeId) }
            .filter { it.day >= first.toString() && it.day <= day.toString() }
            .associateBy { it.day }
        val imported = readOr(emptyList<com.otidotid.alke.data.SleepSession>()) {
            repo.sleepSessionsUnion(activeId, from, until)
        }
        val computed = readOr(emptyList<com.otidotid.alke.data.SleepSession>()) {
            repo.computedSleepSessionsUnion(activeId, from, until)
        }
        val byDay = WhoopRepository.mergeSleepRichness(imported, computed) { localDayString(it.endTs) }
            .filter { it.endTs <= now && it.endTs > it.effectiveStartTs }
            .groupBy { localDayString(it.endTs) }
        val midsleep = readOr<Long?>(null) { repo.habitualMidsleepSec(activeId) }
        val out = ArrayList<Night>(14)
        for (offset in 0L..13L) {
            val date = day.minusDays(offset)
            val key = date.toString()
            val span = mainSleepSpan(byDay[key].orEmpty().sortedBy { it.effectiveStartTs }, midsleep)
            val validSpan = span?.takeIf { it.second <= now - 600L && it.first > 0L &&
                it.second - it.first in 3L * 3600L..16L * 3600L }
            val saved = if (offset == 0L) selected else
                SleepHypopneaData.cached(context, activeId, date.atTime(12, 0).atZone(zone).toEpochSecond())
            val assessment = if (offset != 0L && saved?.isReady != true && validSpan != null && idle()) {
                readOr(saved) {
                    SleepHypopneaData.forWindow(context, repo, activeId, validSpan.first, validSpan.second,
                        nowTs = now, syncInProgress = !idle(), canPin = idle, persistResult = false)
                }
            } else saved
            out += Night(date, daily[key], validSpan?.let { (it.second - it.first) / 60L }, assessment)
        }
        out
    }
}

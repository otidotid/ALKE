package com.otidotid.alke.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collect

/** Identity of a displayable summary. Changing metrics are refresh triggers, not UI identities. */
internal data class SummaryScope(val day: String, val strap: String, val planSharing: Boolean = false)

internal data class AiSummarySnapshot(val text: String, val generatedAt: Long?) {
    fun localTime(zone: ZoneId = ZoneId.systemDefault()): String? = generatedAt?.let {
        Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
    }

    companion object {
        const val CREATED = "summary_generated_at"
        const val OWNER = "summary_device"
        const val SHARING = "summary_plan_sharing"

        /** A display hit must never become a request-cache hit, or change the request deadline. */
        fun read(
            record: Map<String, *>, scope: SummaryScope, focus: Boolean,
            now: Long, zone: ZoneId = ZoneId.systemDefault(),
            legacyInsightKey: String? = null,
        ): AiSummarySnapshot? {
            val text = record[if (focus) "alke_last_valid" else "summary"] as? String ?: return null
            if (text.isBlank() || scope.strap.isBlank()) return null
            val signed = record[if (focus) "alke_signature" else "evidence"] as? String ?: return null
            if (focus) {
                if (!signed.startsWith("today-focus-v726|${scope.strap}|${scope.day}|")) return null
                if (!scope.planSharing && signed.substringAfterLast('|') != "0") return null
            } else if (!signed.startsWith("insight-nutrition-v680\n")) return null
            if (Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString() != scope.day) return null
            // v737 Focus includes the date and device. Old Insights lacks a device identifier.
            // Require an exact same-day evidence match for that one legacy entry.
            if (CREATED !in record && OWNER !in record) {
                if (!focus && (scope.planSharing || signed != legacyInsightKey ||
                    signed.lineSequence().drop(1).firstOrNull() != "ALKE Insights evidence for day " + scope.day)) return null
                return AiSummarySnapshot(text, null)
            }
            val created = record[CREATED] as? Long ?: return null
            if (created !in 1L..now || record[OWNER] != scope.strap) return null
            if (focus && record[SHARING] != scope.planSharing) return null
            if (!focus && record[SHARING] == true && !scope.planSharing) return null
            if (Instant.ofEpochMilli(created).atZone(zone).toLocalDate().toString() != scope.day) return null
            return AiSummarySnapshot(text, created)
        }
    }
}

/**
 * Collect sequentially so a metric update cannot cancel an in-flight response after
 * it has consumed the request slot. Conflate pending input and re-read it at dispatch.
 * This runs only while the card's screen is started, and never polls on a fixed timer.
 */
internal suspend fun <T> observeSummaryInputs(
    inputs: Flow<T>,
    latest: () -> T,
    settleMs: Long,
    remainingMs: () -> Long,
    refresh: suspend () -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
) {
    inputs.conflate().collect { trigger ->
        wait(settleMs)
        if (trigger != latest()) return@collect
        val remaining = remainingMs()
        if (remaining > 0) wait(remaining)
        if (trigger != latest()) return@collect
        try {
            refresh()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // The last successful snapshot is still the only result eligible for display.
        }
    }
}

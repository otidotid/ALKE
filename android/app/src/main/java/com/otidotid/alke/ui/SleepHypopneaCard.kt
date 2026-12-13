package com.otidotid.alke.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.otidotid.alke.R
import com.otidotid.alke.analytics.SleepHypopneaRiskEngine

@Composable
private fun riskLabel(risk: SleepHypopneaRiskEngine.Risk): String = when (risk) {
    SleepHypopneaRiskEngine.Risk.LOW -> stringResource(R.string.sleep_hypopnea_low)
    SleepHypopneaRiskEngine.Risk.MEDIUM -> stringResource(R.string.sleep_hypopnea_medium)
    SleepHypopneaRiskEngine.Risk.HIGH -> stringResource(R.string.sleep_hypopnea_high)
    SleepHypopneaRiskEngine.Risk.WAITING -> stringResource(R.string.sleep_hypopnea_waiting)
    SleepHypopneaRiskEngine.Risk.UNAVAILABLE -> stringResource(R.string.sleep_hypopnea_unavailable)
}

@Composable
private fun riskColor(risk: SleepHypopneaRiskEngine.Risk): Color = when (risk) {
    SleepHypopneaRiskEngine.Risk.LOW -> Palette.restColor
    SleepHypopneaRiskEngine.Risk.MEDIUM -> Color(0xFFE9B968)
    SleepHypopneaRiskEngine.Risk.HIGH -> Color(0xFFF08283)
    else -> Palette.textTertiary
}

/** Compact Today shortcut or fuller Sleep module card, both backed by the same assessment. */
@Composable
internal fun SleepHypopneaCard(
    assessment: SleepHypopneaRiskEngine.Assessment,
    onOpen: () -> Unit,
    compact: Boolean = false,
) {
    val risk = assessment.risk
    val accent = riskColor(risk)
    AlkeCard(modifier = Modifier.clickable(onClick = onOpen), tint = Palette.restColor) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.size(if (compact) 36.dp else 44.dp)
                    .background(Palette.restColor.copy(alpha = 0.12f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Bedtime,
                    contentDescription = null,
                    tint = Palette.restColor,
                    modifier = Modifier.size(if (compact) 20.dp else 24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (!compact) {
                    Text(
                        stringResource(R.string.sleep_hypopnea_title),
                        style = AlkeType.overline,
                        color = Palette.textSecondary,
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Hypopnea Risk", modifier = Modifier.weight(1f), style = AlkeType.subhead, color = Palette.textPrimary)
                    Text(SleepBreathingInsight.hypopneaLabel(), style = AlkeType.headline, color = Palette.textTertiary)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Sleep Apnea Risk", modifier = Modifier.weight(1f), style = AlkeType.subhead, color = Palette.textPrimary)
                    Text(SleepBreathingInsight.apneaLabel(assessment), style = AlkeType.headline, color = accent)
                }
            }
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = Palette.textTertiary,
            )
        }
    }
}

/** Expand in place: no navigation, bottom sheet or AI request before a tap. */
@Composable
internal fun SleepBreathingExpandableCard(
    assessment: SleepHypopneaRiskEngine.Assessment,
    wakeDay: String?,
    vm: AppViewModel,
    startTs: Long? = null,
    endTs: Long? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val durationSeconds = if (startTs != null && endTs != null && endTs > startTs) endTs - startTs else null
    val permitted = SleepBreathingInsight.allowed(context)
    val sync by remember(vm) { SleepHypopneaData.syncStates(vm) }
        .collectAsStateWithLifecycle(initialValue = SleepHypopneaData.currentSyncState(vm))
    val activeId = vm.activeStrapId
    var expanded by remember(activeId, wakeDay) { mutableStateOf(false) }
    var answer by remember(activeId, wakeDay, assessment, startTs, endTs, permitted) {
        mutableStateOf<SleepBreathingInsight.Sections?>(null)
    }
    var attempted by remember(activeId, wakeDay, assessment, startTs, endTs, permitted) {
        mutableStateOf(false)
    }
    // Once a completed-night result is pinned, unrelated daytime sync cannot restart its AI interpretation.
    val waitingForNight = sync.busy && !assessment.isReady
    LaunchedEffect(expanded, activeId, wakeDay, assessment, startTs, endTs, waitingForNight, permitted) {
        if ((!expanded && SleepBreathingInsight.coverage(assessment, durationSeconds) < 0.50) || !permitted || waitingForNight || attempted || wakeDay == null) return@LaunchedEffect
        val day = runCatching { java.time.LocalDate.parse(wakeDay) }.getOrNull() ?: return@LaunchedEffect
        val selectedWake = endTs ?: day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
        val observed = try {
            kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                SleepBreathingSignalEvidence.read(vm.repo, activeId, startTs, endTs)
            } ?: "Additional raw observations timed out; their values are unknown."
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { "Additional observations unavailable." }
        if (SleepBreathingInsight.allowed(context)) {
            answer = kotlinx.coroutines.withTimeoutOrNull(45_000L) {
                SleepBreathingInsight.explain(context, selectedWake, assessment, observed, durationSeconds)
            }
            attempted = true
        }
    }
    val hypopneaFallback = if (assessment.isReady) "The combined overnight signal is ${SleepBreathingInsight.abnormalitySignal(assessment).label.lowercase()}. Partial airflow reductions cannot be identified separately from these wearable observations." else "Available sleep observations cannot identify partial airflow reductions."
    val apneaFallback = if (assessment.vendorBreathingSupport) "Repeated vendor-recorded oxygen drops support an elevated combined overnight screening signal. This does not establish airflow loss or an event subtype." else when (assessment.risk) {
        SleepHypopneaRiskEngine.Risk.LOW -> "Few recurring pulse disturbances were observed in the usable overnight recording."
        SleepHypopneaRiskEngine.Risk.MEDIUM, SleepHypopneaRiskEngine.Risk.HIGH ->
            "Recurring pulse disturbances were observed during the usable overnight recording."
        else -> "Not enough usable overnight evidence for a screening estimate."
    }
    AlkePanel(Modifier.fillMaxWidth().animateContentSize(), onClick = { expanded = !expanded }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Bedtime, contentDescription = null, tint = Palette.restColor,
                modifier = Modifier.size(20.dp))
            Text("Sleep Irregularities", modifier = Modifier.weight(1f), style = AlkeType.subhead,
                color = Palette.textPrimary, softWrap = true)
            Column(horizontalAlignment = Alignment.End) {
                Text(SleepBreathingInsight.displayStatus(assessment, durationSeconds, answer?.normalized), style = AlkeType.subhead,
                    color = riskColor(assessment.risk))
                if (assessment.isReady) {
                    Text("Screening estimate", style = AlkeType.footnote,
                        color = Palette.textTertiary)
                }
            }
        }
        if (expanded) {
            androidx.compose.material3.HorizontalDivider(color = Palette.textTertiary.copy(alpha = 0.18f))
            if (SleepBreathingInsight.typeUnresolved(assessment)) {
                Text("An overnight disturbance signal was detected (${SleepBreathingInsight.abnormalitySignal(assessment).label.lowercase()}). The available evidence cannot distinguish apnea from hypopnea.",
                    style = AlkeType.footnote, color = Palette.textSecondary)
            } else if (assessment.risk == SleepHypopneaRiskEngine.Risk.UNAVAILABLE) {
                Text("The available overnight signals did not meet screening requirements.",
                    style = AlkeType.footnote, color = Palette.textSecondary)
            }
            assessment.vendorRecordsPerSessionHour?.let { rate ->
                Text("Helio oxygen-drop records: " + java.lang.String.format(java.util.Locale.US,"%.1f",rate) + " per session hour · recorded signal, not AHI or ODI",
                    style = AlkeType.footnote, color = Palette.textSecondary)
            }
            Text(if (answer != null) "HYPOPNEA ANALYSIS · AI" else "HYPOPNEA ANALYSIS",
                style = AlkeType.overline, color = Palette.restColor)
            Text(answer?.hypopnea ?: hypopneaFallback, style = AlkeType.body, color = Palette.textPrimary)
            Text(if (answer != null) "SLEEP APNEA ANALYSIS · AI" else "SLEEP APNEA ANALYSIS",
                style = AlkeType.overline, color = Palette.restColor)
            Text(answer?.apnea ?: apneaFallback, style = AlkeType.body, color = Palette.textPrimary)
            if (answer == null && permitted && wakeDay != null && !attempted) {
                Text(if (waitingForNight) "Waiting for completed sleep data…" else "Analyzing last sleep…",
                    style = AlkeType.footnote, color = Palette.textSecondary)
            } else if (answer == null && attempted) {
                Text("AI unavailable · local interpretation shown", style = AlkeType.footnote, color = Palette.textSecondary)
            }
            androidx.compose.material3.HorizontalDivider(color = Palette.textTertiary.copy(alpha = 0.18f))
            Text("All results are wearable-based screening estimates, not a medical diagnosis. Apnea and hypopnea cannot be reliably distinguished by this screening. A low signal does not rule out sleep apnea. If indications persist or symptoms occur, consult a doctor.",
                style = AlkeType.footnote, color = Palette.textTertiary)
        }
    }
}

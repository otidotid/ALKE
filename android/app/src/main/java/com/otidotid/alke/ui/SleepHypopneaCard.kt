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

@Composable
internal fun SleepHypopneaDetailContent(assessment: SleepHypopneaRiskEngine.Assessment, wakeTs: Long?, startTs: Long?, vm: AppViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val permitted = SleepBreathingInsight.allowed(context)
    val explanation by androidx.compose.runtime.key(wakeTs, startTs, assessment, permitted, vm.activeStrapId) {
        androidx.compose.runtime.produceState<String?>(null, wakeTs, assessment, permitted) {
            if (wakeTs != null && permitted) {
                val observed = try {
                    SleepBreathingSignalEvidence.read(vm.repo, vm.activeStrapId, startTs, wakeTs)
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { "Additional observations unavailable." }
                val day = java.time.Instant.ofEpochSecond(wakeTs).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                val history = if (SleepBreathingInsight.allowed(context)) try {
                    SleepBreathingHistory.read(context, vm.repo, vm.activeStrapId, day, assessment,
                        idle = { !SleepHypopneaData.currentSyncState(vm).busy })
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { emptyList() } else emptyList()
                if (SleepBreathingInsight.allowed(context)) value = SleepBreathingInsight.explain(context, wakeTs, assessment, observed, history)
            }
        }
    }
    val fallback = when (assessment.risk) {
        SleepHypopneaRiskEngine.Risk.LOW -> "Few recurring pulse disturbances were observed in the usable sleep recording. This is encouraging, but does not rule out sleep apnea. Hypopnea cannot be distinguished from apnea with these signals."
        SleepHypopneaRiskEngine.Risk.MEDIUM, SleepHypopneaRiskEngine.Risk.HIGH ->
            "Recurring pulse disturbances were observed during sleep. If this pattern persists, especially with snoring, gasping or daytime sleepiness, consider discussing a sleep evaluation with a clinician. The recording cannot identify individual breathing events."
        else -> "There is not enough completed, usable sleep evidence to assess breathing disturbances. A missing estimate does not mean low risk."
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("SLEEP BREATHING QUALITY", style = AlkeType.overline, color = Palette.restColor)
        wakeTs?.let {
            Text(java.time.Instant.ofEpochSecond(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(),
                style = AlkeType.footnote, color = Palette.textSecondary)
        }
        Row(Modifier.fillMaxWidth()) {
            Text("Hypopnea Risk", Modifier.weight(1f), style = AlkeType.subhead, color = Palette.textPrimary)
            Text(SleepBreathingInsight.hypopneaLabel(), style = AlkeType.headline, color = Palette.textTertiary)
        }
        Row(Modifier.fillMaxWidth()) {
            Text("Sleep Apnea Risk", Modifier.weight(1f), style = AlkeType.subhead, color = Palette.textPrimary)
            Text(SleepBreathingInsight.apneaLabel(assessment), style = AlkeType.headline, color = riskColor(assessment.risk))
        }
        AlkeCard(tint = Palette.restColor) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (explanation != null) "SLEEP BREATHING INSIGHT · AI" else "SLEEP BREATHING INSIGHT",
                    style = AlkeType.overline, color = Palette.restColor)
                Text(explanation ?: fallback, style = AlkeType.body, color = Palette.textPrimary)
            }
        }
        if (assessment.validMinutes > 0) {
            Text("${assessment.source ?: "Wearable"} · ${assessment.validMinutes} min observed",
                style = AlkeType.footnote, color = Palette.textTertiary)
        }
        Text("Exploratory CVHR screening, not a diagnosis or AHI. ALKE is not a medical device.",
            style = AlkeType.footnote, color = Palette.textTertiary)
    }
}

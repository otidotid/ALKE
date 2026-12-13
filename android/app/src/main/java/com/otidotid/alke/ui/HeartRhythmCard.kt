package com.otidotid.alke.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.otidotid.alke.analytics.HeartRhythmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun HeartRhythmCard(vm: AppViewModel) {
    val context = LocalContext.current
    val activeId = vm.activeStrapId
    val sync by remember(vm) { SleepHypopneaData.syncStates(vm) }
        .collectAsStateWithLifecycle(initialValue = SleepHypopneaData.currentSyncState(vm))
    val permitted = HeartRhythmData.allowed(context)
    var clock by remember { mutableStateOf(HeartRhythmData.anchor()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            clock = HeartRhythmData.anchor()
        }
    }
    var current by remember(activeId) { mutableStateOf<HeartRhythmEngine.Summary?>(null) }
    var expanded by remember(activeId) { mutableStateOf(false) }
    var answer by remember(activeId,current,permitted) { mutableStateOf<String?>(null) }
    var attempted by remember(activeId,current,permitted) { mutableStateOf(false) }
    var reading by remember(activeId) { mutableStateOf(true) }
    LaunchedEffect(activeId,clock,sync,expanded) {
        if (sync.busy || (expanded && current != null)) return@LaunchedEffect
        reading = true
        try {
            current = HeartRhythmData.read(vm.repo,activeId,clock)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { current = null }
        finally { reading = false }
    }
    LaunchedEffect(expanded,current,permitted) {
        val snapshot = current ?: return@LaunchedEffect
        if (!expanded || attempted || !permitted) return@LaunchedEffect
        try {
            val history = mutableListOf<HeartRhythmEngine.Summary>()
            kotlinx.coroutines.withTimeoutOrNull(30_000L) {
              for (offset in 1L..13L) {
                if (!HeartRhythmData.allowed(context) || SleepHypopneaData.currentSyncState(vm).busy) break
                try { history += HeartRhythmData.read(vm.repo,activeId,snapshot.to-offset*86400L) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { Unit }
              }
            }
            if (HeartRhythmData.allowed(context)) {
                answer = kotlinx.coroutines.withTimeoutOrNull(45_000L) { HeartRhythmData.explain(context,snapshot,history) }
                attempted = true
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { attempted = true }
    }
    val status = current?.status
    val pulseOnly = status == HeartRhythmEngine.Status.INSUFFICIENT && current?.pulseTrend != null
    val tint = when (status) {
        HeartRhythmEngine.Status.REGULAR -> Palette.restColor
        HeartRhythmEngine.Status.POSSIBLE_AFIB -> Color(0xFFF08283)
        HeartRhythmEngine.Status.IRREGULAR -> Color(0xFFE9B968)
        HeartRhythmEngine.Status.CANNOT_DETERMINE -> Color(0xFFE9B968)
        else -> Palette.textTertiary
    }
    val fallback = when(status) {
        HeartRhythmEngine.Status.REGULAR -> "No high or ambiguous irregularity patterns in the eligible segments."
        HeartRhythmEngine.Status.POSSIBLE_AFIB -> "Consecutive eligible pulse-interval windows matched the experimental AF-like pattern criteria. Other rhythms or sensor artifacts can resemble AFib."
        HeartRhythmEngine.Status.IRREGULAR -> "Recurring high pulse-interval variability was observed. The specific rhythm has not been identified."
        HeartRhythmEngine.Status.CANNOT_DETERMINE -> "An isolated, ambiguous or conflicting pattern was observed. Rhythm type remains unresolved."
        else -> current?.pulseTrend?.description()?.plus(" Beat-interval evidence is insufficient to assess rhythm.")
            ?: "There is insufficient eligible beat-interval evidence to assess rhythm."
    }
    AlkePanel(Modifier.fillMaxWidth().animateContentSize(), onClick = { expanded = !expanded }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Favorite, contentDescription = null, tint = Palette.restColor, modifier = Modifier.size(20.dp))
            Text("Heart Rhythm", modifier = Modifier.weight(1f), style = AlkeType.subhead, color = Palette.textPrimary)
            Column(horizontalAlignment = Alignment.End) {
                Text(if (pulseOnly) "PULSE OBSERVED" else status?.label ?: if (reading || sync.busy) "READING SIGNAL" else "UNAVAILABLE",
                    style = AlkeType.subhead, color = tint)
                current?.let { summary ->
                    val coverage = if (pulseOnly) "${summary.pulseTrend?.minutes ?: 0} min HR recorded" else "${summary.analyzedMinutes} min rhythm assessed"
                    Text(coverage, style = AlkeType.footnote, color = Palette.textTertiary)
                }
            }
        }
        if (expanded) {
            HorizontalDivider(color = Palette.textTertiary.copy(alpha = 0.18f))
            Text(if (answer != null) "HEART RHYTHM · AI" else "HEART RHYTHM ANALYSIS",
                style = AlkeType.overline, color = Palette.restColor)
            val experimental = current?.let { summary ->
                when {
                    summary.dashEligibleWindows == 0 -> "Experimental AF-like pattern: not assessed."
                    summary.dashMatchingWindows > 0 ->
                        "Experimental AF-like pattern: matched in ${summary.dashMatchingMinutes} of ${summary.dashEligibleMinutes} eligible minutes. This is interval-pattern evidence only, not AFib identification."
                    else -> "Experimental AF-like pattern: no match in ${summary.dashEligibleMinutes} eligible minutes. This does not exclude AFib."
                }
            }
            Text(answer ?: listOfNotNull(fallback, experimental).joinToString(" "),
                style = AlkeType.body, color = Palette.textPrimary)
            if (status == HeartRhythmEngine.Status.INSUFFICIENT) {
                current?.inputReport?.forEach { report -> Text(report, style = AlkeType.footnote, color = Palette.textSecondary) }
            }
            if (answer == null && permitted && !attempted) {
                Text(if (current == null) "Reading signal…" else "Analyzing rhythm history…",
                    style = AlkeType.footnote, color = Palette.textSecondary)
            } else if (answer == null && attempted) {
                Text("AI unavailable · local interpretation shown", style = AlkeType.footnote, color = Palette.textSecondary)
            }
            HorizontalDivider(color = Palette.textTertiary.copy(alpha = 0.18f))
            Text("Experimental wearable estimates only; AF-like screening is not validated for this wearable and is not a diagnosis. AFib cannot be confirmed or excluded by this screen. If irregularity recurs or symptoms occur, consult a doctor for an ECG. Seek urgent medical help for chest pain, fainting or severe breathlessness.",
                style = AlkeType.footnote, color = Palette.textTertiary)
        }
    }
}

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

@Composable
internal fun HeartRhythmCard(vm: AppViewModel, startTs: Long?, endTs: Long?, initiallyExpanded: Boolean = false) {
    val context = LocalContext.current
    val activeId = vm.activeStrapId
    val sync by remember(vm) { SleepHypopneaData.syncStates(vm) }
        .collectAsStateWithLifecycle(initialValue = SleepHypopneaData.currentSyncState(vm))
    val permitted = HeartRhythmData.allowed(context)
    var current by remember(activeId,startTs,endTs) { mutableStateOf<HeartRhythmEngine.Summary?>(null) }
    var expanded by remember(activeId,initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var answer by remember(activeId,current,permitted) { mutableStateOf<HeartRhythmData.Explanation?>(null) }
    var attempted by remember(activeId,current,permitted) { mutableStateOf(false) }
    var reading by remember(activeId,startTs,endTs) { mutableStateOf(true) }
    LaunchedEffect(activeId,startTs,endTs,sync) {
        if (startTs == null || endTs == null || !HeartRhythmData.validSleepWindow(startTs,endTs)) {
            current = null
            reading = false
            return@LaunchedEffect
        }
        if (sync.busy || endTs > System.currentTimeMillis()/1000L || (current?.rhythmCoverage ?: 0.0) >= 0.50) return@LaunchedEffect
        reading = true
        try {
            current = HeartRhythmData.read(vm.repo,activeId,startTs,endTs)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { current = null }
        finally { reading = false }
    }
    LaunchedEffect(expanded,current,permitted) {
        val snapshot = current ?: return@LaunchedEffect
        if ((!expanded && !snapshot.hasRecordedInput) || attempted || !permitted) return@LaunchedEffect
        try {
            if (HeartRhythmData.allowed(context)) {
                answer = kotlinx.coroutines.withTimeoutOrNull(45_000L) { HeartRhythmData.explain(context,snapshot) }
                attempted = true
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { attempted = true }
    }
    val status = current?.status
    val category = current?.let { HeartRhythmData.finalCategory(it, answer?.normalized) }
        ?: if (startTs != null && endTs != null && (reading || sync.busy)) "Analyzing…" else "-"
    // The result and evidence sufficiency are separate. Never label unclassified
    // pulse-only data as absence of arrhythmia.
    val resultLabel = when (category) {
        "Normal" -> "No Arrhythmia Detected"
        "Arrhythmia", "AFib" -> "Arrhythmia Risk"
        "-" -> if (startTs != null && endTs != null && current == null) "Not Assessed" else "No Data"
        "Analyzing…" -> "Not Assessed"
        else -> "Not Assessed"
    }
    val assessmentLabel = if (category in listOf("Normal", "Arrhythmia", "AFib"))
        "Complete Assessment" else "Limited Assessment"
    val tint = when {
        category == "-" || category == "Analyzing…" -> Palette.textTertiary
        category == "Limited Assessment" -> Color(0xFFE9B968)
        category == "AFib" -> Color(0xFFE9B968)
        else -> when (status) {
        HeartRhythmEngine.Status.REGULAR -> Palette.restColor
        HeartRhythmEngine.Status.POSSIBLE_AFIB -> Color(0xFFF08283)
        HeartRhythmEngine.Status.IRREGULAR -> Color(0xFFE9B968)
        HeartRhythmEngine.Status.CANNOT_DETERMINE -> Color(0xFFE9B968)
        else -> Palette.textTertiary
        }
    }
    val fallback = when(status) {
        HeartRhythmEngine.Status.REGULAR -> "No high or ambiguous irregularity patterns in the eligible segments."
        HeartRhythmEngine.Status.POSSIBLE_AFIB -> "Consecutive eligible pulse-interval windows matched the experimental AF-like pattern criteria. Other rhythms or sensor artifacts can resemble AFib."
        HeartRhythmEngine.Status.IRREGULAR -> "Recurring high pulse-interval variability was observed. The specific rhythm has not been identified."
        HeartRhythmEngine.Status.CANNOT_DETERMINE -> "An isolated, ambiguous or conflicting pattern was observed. Rhythm type remains unresolved."
        else -> current?.let { summary -> if (summary.pulseTrend != null) "Overnight pulse data was recorded, but the available beat-interval and motion evidence cannot establish a rhythm assessment." else null }
            ?: "There is insufficient eligible beat-interval evidence to assess rhythm."
    }
    AlkePanel(Modifier.fillMaxWidth().animateContentSize(), onClick = { expanded = !expanded }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Favorite, contentDescription = null, tint = Palette.restColor, modifier = Modifier.size(20.dp))
            Text("Arrhythmia Risk", modifier = Modifier.weight(1f), style = AlkeType.subhead, color = Palette.textPrimary)
            Column(horizontalAlignment = Alignment.End) {
                Text(resultLabel,
                    style = AlkeType.subhead, color = tint, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                Text(assessmentLabel, style = AlkeType.footnote, color = Palette.textTertiary)
            }
        }
        if (expanded) {
            HorizontalDivider(color = Palette.textTertiary.copy(alpha = 0.18f))
            Text(if (answer != null) "RHYTHM INSIGHT · AI" else "RHYTHM INSIGHT",
                style = AlkeType.overline, color = Palette.restColor)
            Text(answer?.text ?: fallback,
                style = AlkeType.body, color = Palette.textPrimary)
            if (current?.helioLimitedRhythm == true) {
                Text("Helio rhythm assessment is limited by the available signals. A WHOOP recording with sufficient beat-to-beat and motion data would provide a more informative screening assessment.",
                    style = AlkeType.footnote, color = Palette.textSecondary)
            }
            if (answer == null && permitted && !attempted) {
                Text(if (current == null) "Reading signal…" else "Analyzing last sleep rhythm…",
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

package com.otidotid.alke.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/**
 * The existing Today > Heart Rate rhythm route is now the single Arrhythmia Risk
 * surface. Keep the same completed main-sleep selection as the breathing card.
 * No old technical plot or independent second RR data scan.
 */
@Composable
fun RhythmRoute(viewModel: AppViewModel) {
    val context = LocalContext.current
    val id = viewModel.activeStrapId
    val sync by remember(viewModel) { SleepHypopneaData.syncStates(viewModel) }
        .collectAsStateWithLifecycle(initialValue = SleepHypopneaData.currentSyncState(viewModel))
    val revision by SleepHypopneaData.revision.collectAsStateWithLifecycle()
    val days by viewModel.recentDays.collectAsStateWithLifecycle()
    val clock by produceState(System.currentTimeMillis()/60_000L) {
        while (true) { delay(60_000L); value = System.currentTimeMillis()/60_000L }
    }
    val wakeDay = Instant.ofEpochSecond(clock*60L).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    var night by remember(id,wakeDay) { mutableStateOf<SleepHypopneaData.LatestNight?>(null) }
    val retry = if (night?.startTs != null && night?.endTs != null) 0L else clock
    LaunchedEffect(id,wakeDay,sync,revision,days,retry) {
        try {
            val habit = viewModel.repo.habitualMidsleepSec(id)
            val result = SleepHypopneaData.latestNight(context,viewModel.repo,id,
                habitualMidsleepSec=habit,syncInProgress=sync.busy,
                canPin={ !SleepHypopneaData.currentSyncState(viewModel).busy })
            if (result.wakeDay==wakeDay &&
                (result.startTs!=null && result.endTs!=null || night==null)) night=result
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* retain current same-day snapshot; retry on sync */ }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        HeartRhythmCard(viewModel,night?.startTs,night?.endTs,initiallyExpanded=true)
    }
}

package com.otidotid.alke.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.otidotid.alke.ai.AiKeyStore
import com.otidotid.alke.ai.AutomaticAiBudget
import com.otidotid.alke.ai.RunnaSync
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

internal fun summaryAllowed(context: Context) = AiKeyStore.readConsent(context) &&
    AlkePrefs.coachEnabled(context) && AlkePrefs.coachSignals(context)

internal fun SummaryScope.current(context: Context, vm: AppViewModel, focus: Boolean): Boolean =
    day == LocalDate.now().toString() && vm.activeStrapId == strap && summaryAllowed(context) &&
        (planSharing == RunnaSync.sharing(context))

internal fun SharedPreferences.Editor.stampSummary(scope: SummaryScope): SharedPreferences.Editor =
    putString(AiSummarySnapshot.OWNER, scope.strap)
        .putBoolean(AiSummarySnapshot.SHARING, scope.planSharing)
        .putLong(AiSummarySnapshot.CREATED, System.currentTimeMillis())

/** Always draw the last valid result immediately, including on tab re-entry or process restart. */
@Composable
internal fun <T> rememberAiSummary(
    vm: AppViewModel, module: AutomaticAiBudget.Module, trigger: T,
    legacyInsightKey: String? = null,
    refresh: suspend (SummaryScope) -> Unit,
): AiSummarySnapshot? {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focus = module == AutomaticAiBudget.Module.FOCUS
    val active by vm.activeStrapIdFlow.collectAsStateWithLifecycle()
    val strap = active ?: vm.activeStrapId
    var day by remember { mutableStateOf(LocalDate.now().toString()) }
    var resume by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            resume++
            while (true) {
                val now = ZonedDateTime.now()
                day = now.toLocalDate().toString()
                val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay((midnight.toInstant().toEpochMilli() - now.toInstant().toEpochMilli()).coerceAtLeast(1L))
            }
        }
    }
    val revision = RunnaSync.revision.collectAsStateWithLifecycle().value
    val activityRevision = com.otidotid.alke.ai.CloudActivitySettings.dataRevision.collectAsStateWithLifecycle().value
    val historySync = vm.lastHistorySyncAt.collectAsStateWithLifecycle().value
    val allowed = remember(resume, context, revision, day) { summaryAllowed(context) }
    if (!allowed || day != LocalDate.now().toString()) return null
    val share = remember(resume, revision) { RunnaSync.sharing(context) }
    val scope = SummaryScope(day, strap, share)
    val prefs = remember(context, focus) {
        context.getSharedPreferences(if (focus) "alke_synthesis_ai" else "alke_insights_ai", Context.MODE_PRIVATE)
    }
    val latestTrigger by rememberUpdatedState(listOf(trigger,revision,activityRevision,historySync))
    val latestRefresh by rememberUpdatedState(refresh)
    val latestLegacyKey by rememberUpdatedState(legacyInsightKey)
    fun read() = if (scope.current(context, vm, focus))
        AiSummarySnapshot.read(prefs.all, scope, focus, System.currentTimeMillis(), legacyInsightKey = latestLegacyKey)
        else null
    var displayed by remember(scope, prefs) { mutableStateOf(read()) }
    DisposableEffect(scope, prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> displayed = read() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(scope, lifecycle, prefs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            displayed = read()
            observeSummaryInputs(
                inputs = snapshotFlow { latestTrigger },
                latest = { latestTrigger },
                settleMs = if (focus) 2_500L else 650L,
                remainingMs = {
                    if (displayed == null) displayed = read()
                    val budget = AutomaticAiBudget.remaining(context, module) * 1000L
                    if (focus) maxOf(budget, AlkeSynthesisAi.retryDelay(context)) else budget
                },
                refresh = {
                    if (scope.current(context, vm, focus)) latestRefresh(scope)
                    displayed = read()
                },
            )
        }
    }
    return displayed
}

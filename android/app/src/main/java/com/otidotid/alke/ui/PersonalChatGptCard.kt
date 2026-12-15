package com.otidotid.alke.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.otidotid.alke.ai.ChatGptCoachClient
import com.otidotid.alke.ai.PersonalCoachPlan
import com.otidotid.alke.ai.PersonalCoachMemory
import com.otidotid.alke.ai.PersonalCoachMonitorScheduler
import com.otidotid.alke.BuildConfig
import kotlinx.coroutines.launch

@Composable
internal fun PersonalChatGptCard(vm: CoachViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val consent by vm.consent.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val sending by vm.sending.collectAsStateWithLifecycle()
    var connected by remember { mutableStateOf(ChatGptCoachClient.connected(context)) }
    var selected by remember { mutableStateOf(ChatGptCoachClient.selected(context)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf(PersonalCoachPlan.read(context)) }
    var savedPlan by remember { mutableStateOf(plan) }
    var updated by remember { mutableStateOf(PersonalCoachPlan.updatedAt(context)) }
    val planRevision by PersonalCoachPlan.revision.collectAsStateWithLifecycle()
    val monitoring = remember(planRevision) { PersonalCoachPlan.monitoring(context) }
    val review = remember(planRevision) { PersonalCoachPlan.review(context) }
    var fallback by remember { mutableStateOf(ChatGptCoachClient.fallback(context)) }

    AlkeCard(padding = 14.dp, tint = Palette.chargeColor) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("AI Personal Coach", style = AlkeType.headline, color = Palette.textPrimary)
            Text("Your Strength and Rest Companion", style = AlkeType.subhead, color = Palette.textSecondary)
            Text("Experimental ChatGPT plan connection. Only Coach Chat uses it; other ALKE AI features stay unchanged. When enabled, your current conversation and consented ALKE health summary are sent directly to OpenAI.",
                style = AlkeType.subhead, color = Palette.textSecondary)
            Text(if (selected) "Using ChatGPT plan" else "Using existing Coach provider",
                style = AlkeType.subhead, color = Palette.textPrimary)
            if (connected) {
                Text(ChatGptCoachClient.account(context).ifBlank { "ChatGPT connected" },
                    color = Palette.textSecondary)
                TextButton(enabled = !busy && !sending && (selected || consent), onClick = {
                    if (selected) PersonalCoachMonitorScheduler.setEnabled(context, false)
                    ChatGptCoachClient.setSelected(context, !selected)
                    selected = !selected
                }) { Text(if (selected) "Use existing Coach instead" else "Use ChatGPT for Coach Chat") }
                TextButton(enabled = !busy && !sending, onClick = {
                    scope.launch {
                        busy = true
                        try { PersonalCoachMonitorScheduler.setEnabled(context, false); ChatGptCoachClient.disconnect(context); connected = false; selected = false; fallback = false; status = "Disconnected on this device." }
                        finally { busy = false }
                    }
                }) { Text("Disconnect ChatGPT") }
            }
            TextButton(enabled = !busy && !sending, onClick = {
                scope.launch {
                    busy = true
                    status = "Finish sign-in in your browser, then return to ALKE."
                    try {
                        ChatGptCoachClient.signIn(context.applicationContext)
                        connected = ChatGptCoachClient.connected(context)
                        status = if (connected) "Connected. Enable ChatGPT for Coach Chat above." else "Plan permission unavailable."
                    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (e: Exception) { status = "Sign-in did not complete. Check browser authorization and try again." }
                    finally { busy = false }
                }
            }) { Text(if (connected) "Reconnect ChatGPT" else "Continue with ChatGPT") }
            TextButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/settings/usage")))
            }) { Text("Manage usage") }
            if (selected) {
                TextButton(enabled = !busy && !sending && consent, onClick = {
                    vm.send(context, "/test-connection")
                    status = "Connection test sent. Return to Coach Chat for the result."
                }) { Text("Test ChatGPT connection (no ALKE data)") }
            }
            if (status.isNotBlank()) Text(status, color = Palette.textSecondary)
            if (!consent) Text("Enable Coach data sharing to use ChatGPT.", color = Palette.textSecondary)
            if (selected && BuildConfig.CLOUD_COACH_BASE_URL.startsWith("https://")) {
                Text("Optional Groq fallback sends the chat, consented plan, memory, current condition, block and health data to your existing Cloud Coach when ChatGPT plan usage is limited.", style = AlkeType.subhead, color = Palette.textSecondary)
                TextButton(enabled = !sending && !busy && (fallback || consent), onClick = {
                    ChatGptCoachClient.setFallback(context, !fallback); fallback = !fallback
                }) { Text(if (fallback) "Groq fallback: on" else "Enable Groq fallback") }
            }
            PersonalCoachContextEditor(enabled = !sending && !busy)
            Text("Training plan", style = AlkeType.headline, color = Palette.textPrimary)
            Text("Saved locally across days. Review it against actual workouts and recovery; only you can replace it.",
                style = AlkeType.subhead, color = Palette.textSecondary)
            OutlinedTextField(value = plan, onValueChange = {
                if (it.length <= PersonalCoachPlan.MAX_PLAN_CHARS) plan = it
            }, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10, label = { Text("Active plan") })
            if (updated.isNotBlank()) Text("Saved: " + updated, color = Palette.textSecondary)
            TextButton(enabled = plan != savedPlan && !sending, onClick = {
                try { PersonalCoachPlan.save(context, plan); savedPlan = plan; updated = PersonalCoachPlan.updatedAt(context); if (plan.isBlank()) PersonalCoachMonitorScheduler.setEnabled(context, false); status = "Training plan saved." }
                catch (_: Exception) { status = "Unable to save training plan." }
            }) { Text("Save plan") }
            val latest = messages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }?.text
            TextButton(enabled = !sending && latest != null && latest.length <= PersonalCoachPlan.MAX_PLAN_CHARS, onClick = {
                plan = latest.orEmpty()
                status = "Latest reply copied into the draft. Save plan to replace the active plan."
            }) { Text("Copy latest Coach reply into plan") }
            TextButton(enabled = consent && selected && savedPlan.isNotBlank() && !sending && !busy, onClick = {
                vm.send(context, PersonalCoachPlan.REVIEW_QUESTION)
                status = "Review requested. Return to Coach Chat to see the result."
            }) { Text("Review training plan") }
            Text("Automatic monitoring", style = AlkeType.headline, color = Palette.textPrimary)
            Text("Explicit opt-in: allow one background ChatGPT review attempt per local day, including a weekly assessment every seven days. Uses your ChatGPT plan, may be delayed by Android, never purchases credits, and does not silently modify your plan. Manage credit permissions in ChatGPT.",
                style = AlkeType.subhead, color = Palette.textSecondary)
            TextButton(enabled = !busy && !sending && (monitoring || (selected && consent && savedPlan.isNotBlank())), onClick = {
                try { PersonalCoachMonitorScheduler.setEnabled(context, !monitoring); status = if (monitoring) "Monitoring turned off." else "Daily monitoring enabled." }
                catch (_: Exception) { status = "Could not change monitoring. Check connection and consent." }
            }) { Text(if (monitoring) "Stop automatic monitoring" else "Enable daily monitoring") }
            val monitorStatus = remember(planRevision) { PersonalCoachPlan.monitoringStatus(context) }
            if (monitoring && monitorStatus.isNotBlank()) Text(monitorStatus, color = Palette.textSecondary)
            val memoryRevision by PersonalCoachMemory.revision.collectAsStateWithLifecycle()
            val reviewCurrent = remember(memoryRevision, planRevision) { PersonalCoachPlan.reviewMatchesContext(context) }
            if (review.isNotBlank() && !reviewCurrent) Text("Earlier review is outdated after a Coach context change. Review the updated plan before training.", color = Palette.textSecondary)
            if (review.isNotBlank() && reviewCurrent) {
                Text("Latest automatic review · " + PersonalCoachPlan.reviewAt(context), style = AlkeType.subhead, color = Palette.textPrimary)
                Text(review, style = AlkeType.subhead, color = Palette.textSecondary)
            }
        }
    }
}

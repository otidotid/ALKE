package com.otidotid.alke.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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

/** Keep the personal chat first. Provider diagnostics and editable plan are progressive disclosure. */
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
    var connectionOptions by remember { mutableStateOf(false) }
    var coachingOptions by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf(PersonalCoachPlan.read(context)) }
    var savedPlan by remember { mutableStateOf(plan) }
    val planRevision by PersonalCoachPlan.revision.collectAsStateWithLifecycle()
    val memoryRevision by PersonalCoachMemory.revision.collectAsStateWithLifecycle()
    val monitoring = remember(planRevision) { PersonalCoachPlan.monitoring(context) }
    val review = remember(planRevision) { PersonalCoachPlan.review(context) }
    val reviewCurrent = remember(memoryRevision, planRevision) { PersonalCoachPlan.reviewMatchesContext(context) }
    val memoryEnabled = remember(memoryRevision) { PersonalCoachMemory.enabled(context) }
    var confirmClearMemory by remember { mutableStateOf(false) }
    var fallback by remember { mutableStateOf(ChatGptCoachClient.fallback(context)) }
    val idle = !busy && !sending

    fun signIn() {
        scope.launch {
            busy = true
            status = "Complete sign-in in your browser."
            try {
                ChatGptCoachClient.signIn(context.applicationContext)
                connected = ChatGptCoachClient.connected(context)
                if (connected && consent) {
                    ChatGptCoachClient.setSelected(context, true)
                    selected = true
                }
                status = if (connected) "ChatGPT connected." else "Plan permission unavailable."
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { status = "Sign-in did not complete. Try reconnecting." }
            finally { busy = false }
        }
    }

    AlkeCard(padding = 14.dp, tint = Palette.chargeColor) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connection & Data", style = AlkeType.headline, color = Palette.textPrimary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (selected && connected) "ChatGPT connected" else if (connected) "ChatGPT available" else "Connect ChatGPT",
                        style = AlkeType.subhead, color = Palette.textPrimary)
                    Text(if (selected && connected) "Personal Coach • ChatGPT plan" else "Use your existing ChatGPT plan when eligible.",
                        style = AlkeType.footnote, color = Palette.textSecondary)
                }
            }
            if (!connected) {
                TextButton(enabled = idle, onClick = { signIn() }) { Text("Continue with ChatGPT") }
            } else if (!selected) {
                TextButton(enabled = idle && consent, onClick = {
                    ChatGptCoachClient.setSelected(context, true); selected = true
                }) { Text("Use ChatGPT") }
            }
            if (!consent) Text("Enable data sharing to personalize your Coach.", style = AlkeType.footnote, color = Palette.textSecondary)
            if (selected && connected) {
                Text("Coach uses a compact local Health and Train snapshot, with fresh changes and relevant history. You can ask it to read your data again in chat.",
                    style = AlkeType.footnote, color = Palette.textSecondary)
                TextButton(enabled = idle && consent, onClick = {
                    vm.send(context, "Read my data")
                    status = "Return to chat for the historical summary."
                }) { Text("Read my data") }
            }
            TextButton(onClick = { connectionOptions = !connectionOptions }) {
                Text(if (connectionOptions) "Hide connection options" else "Connection options")
            }
            if (connectionOptions) {
                if (connected) {
                    Text(ChatGptCoachClient.account(context).ifBlank { "Connected account" }, style = AlkeType.footnote, color = Palette.textSecondary)
                    TextButton(enabled = idle, onClick = { signIn() }) { Text("Reconnect ChatGPT") }
                    if (selected) TextButton(enabled = idle, onClick = {
                        PersonalCoachMonitorScheduler.setEnabled(context, false)
                        ChatGptCoachClient.setSelected(context, false); selected = false
                    }) { Text("Use existing provider") }
                    TextButton(enabled = idle, onClick = {
                        scope.launch {
                            busy = true
                            try {
                                PersonalCoachMonitorScheduler.setEnabled(context, false)
                                ChatGptCoachClient.disconnect(context)
                                connected = false; selected = false; fallback = false
                                status = "Disconnected. Local AI snapshot cleared."
                            } finally { busy = false }
                        }
                    }) { Text("Disconnect") }
                }
                if (connected) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Personalization", style = AlkeType.subhead, color = Palette.textPrimary)
                            Text("Remember your preferences from chat on this device.", style = AlkeType.footnote, color = Palette.textSecondary)
                        }
                        Switch(checked = memoryEnabled, enabled = idle, onCheckedChange = {
                            try { PersonalCoachMemory.setEnabled(context, it) }
                            catch (_: Exception) { status = "Unable to change personalization." }
                        })
                    }
                    TextButton(enabled = idle, onClick = { confirmClearMemory = true }) { Text("Clear personalization") }
                }
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/settings/usage")))
                }) { Text("Manage usage") }
                if (selected) TextButton(enabled = idle && consent, onClick = {
                    vm.send(context, "/test-connection")
                    status = "Connection test sent. Return to chat."
                }) { Text("Test connection") }
                if (selected && BuildConfig.CLOUD_COACH_BASE_URL.startsWith("https://")) {
                    Text("Optional Groq fallback sends the consented chat and coaching context to the existing Cloud Coach when ChatGPT plan usage is limited.",
                        style = AlkeType.footnote, color = Palette.textSecondary)
                    TextButton(enabled = idle && (fallback || consent), onClick = {
                        ChatGptCoachClient.setFallback(context, !fallback); fallback = !fallback
                    }) { Text(if (fallback) "Groq fallback: on" else "Enable Groq fallback") }
                }
            }
            if (status.isNotBlank()) Text(status, style = AlkeType.footnote, color = Palette.textSecondary)
        }
    }
    if (confirmClearMemory) AlertDialog(
        onDismissRequest = { confirmClearMemory = false },
        title = { Text("Clear personalization?") },
        text = { Text("Removes local Coach preferences, condition notes and active training block, and turns off automatic memory. Chat history, the separate saved plan and reminder schedule are unchanged.") },
        confirmButton = { TextButton(onClick = {
            try { PersonalCoachMemory.clear(context); status = "Personalization cleared." }
            catch (_: Exception) { status = "Unable to clear personalization." }
            confirmClearMemory = false
        }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClearMemory = false }) { Text("Cancel") } }
    )
    if (connected || selected) AlkeCard(padding = 14.dp, tint = Palette.chargeColor) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Personal Coaching", style = AlkeType.headline, color = Palette.textPrimary)
            Text(if (savedPlan.isBlank()) "Tell your Coach about your goals in chat. No form is required." else "Your active training plan is saved.",
                style = AlkeType.footnote, color = Palette.textSecondary)
            val reminderMinute = com.otidotid.alke.ai.TrainingBlockReminder.minute(context)
            Text(if (reminderMinute >= 0) "Daily training reminder · " + com.otidotid.alke.ai.TrainingBlockReminder.label(reminderMinute)
                else "Set a training reminder in chat.",
                style = AlkeType.footnote, color = Palette.textSecondary)
            Text(if (PersonalCoachMemory.block(context).isNotBlank()) "Active training block saved."
                else "Manage your training block in chat.", style = AlkeType.footnote, color = Palette.textSecondary)
            TextButton(onClick = { coachingOptions = !coachingOptions }) {
                Text(if (coachingOptions) "Hide training plan & monitoring" else "Training plan & monitoring")
            }
            if (coachingOptions) {
                OutlinedTextField(value = plan, onValueChange = {
                    if (it.length <= PersonalCoachPlan.MAX_PLAN_CHARS) plan = it
                }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                    enabled = idle, label = { Text("Active plan") })
                TextButton(enabled = idle && plan != savedPlan, onClick = {
                    try {
                        PersonalCoachPlan.save(context, plan); savedPlan = plan
                        if (plan.isBlank()) PersonalCoachMonitorScheduler.setEnabled(context, false)
                        status = "Training plan saved."
                    } catch (_: Exception) { status = "Unable to save plan." }
                }) { Text("Save plan") }
                val latest = messages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }?.text
                TextButton(enabled = idle && latest != null && latest.length <= PersonalCoachPlan.MAX_PLAN_CHARS,
                    onClick = { plan = latest.orEmpty() }) { Text("Use latest reply as draft") }
                TextButton(enabled = idle && consent && selected && savedPlan.isNotBlank(), onClick = {
                    vm.send(context, PersonalCoachPlan.REVIEW_QUESTION)
                }) { Text("Review training plan") }
                Text("Daily monitoring", style = AlkeType.subhead, color = Palette.textPrimary)
                Text("Optional daily review using your ChatGPT plan; Android scheduling is best-effort. Your plan is never replaced without approval.",
                    style = AlkeType.footnote, color = Palette.textSecondary)
                TextButton(enabled = idle && (monitoring || (selected && consent && savedPlan.isNotBlank())), onClick = {
                    try {
                        PersonalCoachMonitorScheduler.setEnabled(context, !monitoring)
                        status = if (monitoring) "Monitoring off." else "Daily monitoring enabled."
                    } catch (_: Exception) { status = "Unable to change monitoring." }
                }) { Text(if (monitoring) "Stop automatic monitoring" else "Enable daily monitoring") }
                val monitorStatus = remember(planRevision) { PersonalCoachPlan.monitoringStatus(context) }
                if (monitoring && monitorStatus.isNotBlank()) Text(monitorStatus, style = AlkeType.footnote, color = Palette.textSecondary)
                if (review.isNotBlank() && !reviewCurrent) Text("Earlier review is outdated after a context change.", style = AlkeType.footnote, color = Palette.textSecondary)
                if (review.isNotBlank() && reviewCurrent) {
                    Text("Latest review", style = AlkeType.subhead, color = Palette.textPrimary)
                    Text(review, style = AlkeType.footnote, color = Palette.textSecondary)
                }
            }
        }
    }
}

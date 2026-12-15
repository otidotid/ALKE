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

    AlkeCard(padding = 14.dp, tint = Palette.chargeColor) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Personal Coach", style = AlkeType.headline, color = Palette.textPrimary)
            Text("Experimental ChatGPT plan connection. Only Coach Chat uses it; other ALKE AI features stay unchanged. When enabled, your current conversation and consented ALKE health summary are sent directly to OpenAI.",
                style = AlkeType.subhead, color = Palette.textSecondary)
            Text(if (selected) "Using ChatGPT plan" else "Using existing Coach provider",
                style = AlkeType.subhead, color = Palette.textPrimary)
            if (connected) {
                Text(ChatGptCoachClient.account(context).ifBlank { "ChatGPT connected" },
                    color = Palette.textSecondary)
                TextButton(enabled = !busy && !sending && (selected || consent), onClick = {
                    ChatGptCoachClient.setSelected(context, !selected)
                    selected = !selected
                }) { Text(if (selected) "Use existing Coach instead" else "Use ChatGPT for Coach Chat") }
                TextButton(enabled = !busy && !sending, onClick = {
                    scope.launch {
                        busy = true
                        try { ChatGptCoachClient.disconnect(context); connected = false; selected = false; status = "Disconnected on this device." }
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
            if (status.isNotBlank()) Text(status, color = Palette.textSecondary)
            if (!consent) Text("Enable Coach data sharing to use ChatGPT.", color = Palette.textSecondary)
            Text("Training plan", style = AlkeType.headline, color = Palette.textPrimary)
            Text("Saved locally across days. Review it against actual workouts and recovery; only you can replace it.",
                style = AlkeType.subhead, color = Palette.textSecondary)
            OutlinedTextField(value = plan, onValueChange = {
                if (it.length <= PersonalCoachPlan.MAX_PLAN_CHARS) plan = it
            }, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10, label = { Text("Active plan") })
            if (updated.isNotBlank()) Text("Saved: " + updated, color = Palette.textSecondary)
            TextButton(enabled = plan != savedPlan && !sending, onClick = {
                try { PersonalCoachPlan.save(context, plan); savedPlan = plan; updated = PersonalCoachPlan.updatedAt(context); status = "Training plan saved." }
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
        }
    }
}

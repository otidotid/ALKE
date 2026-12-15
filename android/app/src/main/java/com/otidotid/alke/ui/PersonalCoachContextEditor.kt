package com.otidotid.alke.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.otidotid.alke.ai.PersonalCoachMemory

@Composable
internal fun PersonalCoachContextEditor(enabled: Boolean) {
    val ctx = LocalContext.current
    val revision by PersonalCoachMemory.revision.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var notes by remember(revision) { mutableStateOf(PersonalCoachMemory.notes(ctx)) }
    var condition by remember(revision) { mutableStateOf(PersonalCoachMemory.condition(ctx)) }
    var block by remember(revision) { mutableStateOf(PersonalCoachMemory.block(ctx)) }
    val learning = remember(revision) { PersonalCoachMemory.enabled(ctx) }
    val dirty = notes != PersonalCoachMemory.notes(ctx) || condition != PersonalCoachMemory.condition(ctx) ||
        block != PersonalCoachMemory.block(ctx)
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Hide Coach Memory & Training Block" else "Coach Memory & Training Block")
    }
    if (expanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Memory is encrypted on this device, separate from daily chat. If enabled, ChatGPT may save exact excerpts of your own messages about training preferences and current conditions, without an extra model call. Edit or clear them here. Saved context is sent only through the consented Coach route.",
            style = AlkeType.subhead, color = Palette.textSecondary)
        TextButton(enabled = enabled && !dirty, onClick = {
            try { PersonalCoachMemory.setEnabled(ctx, !learning); status = if (learning) "Automatic learning off. Existing notes remain." else "Automatic learning on." }
            catch (_: Exception) { status = "Unable to change learning setting." }
        }) { Text(if (learning) "Automatic memory: on" else "Enable automatic memory") }
        OutlinedTextField(value = notes, onValueChange = { if (it.length <= 20000) notes = it },
            enabled = enabled, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8, label = { Text("Athlete profile & preferences") })
        OutlinedTextField(value = condition, onValueChange = { if (it.length <= 4000) condition = it },
            enabled = enabled, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 8, label = { Text("Current condition / illness / injury") })
        if (PersonalCoachMemory.conditionAt(ctx).isNotBlank()) Text("Condition updated: " + PersonalCoachMemory.conditionAt(ctx),
            style = AlkeType.subhead, color = Palette.textSecondary)
        Text("Update or clear resolved conditions yourself; an old report is not medical clearance.", style = AlkeType.subhead, color = Palette.textSecondary)
        OutlinedTextField(value = block, onValueChange = { if (it.length <= 8000) block = it },
            enabled = enabled, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8, label = { Text("Active training block") })
        Text("Goal, dates, phase, weekly progression and deload. Coach recommends adjustments; you approve changes.",
            style = AlkeType.subhead, color = Palette.textSecondary)
        TextButton(enabled = enabled && dirty, onClick = {
            try { PersonalCoachMemory.saveManual(ctx, notes, condition, block); status = "Coach context saved." }
            catch (_: Exception) { status = "Unable to save Coach context." }
        }) { Text("Save Coach context") }
        TextButton(enabled = enabled, onClick = { confirmClear = true }) { Text("Clear memory & block") }
        if (status.isNotBlank()) Text(status, color = Palette.textSecondary)
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("Clear Coach context?") },
        text = { Text("Deletes local Coach memory, condition notes and block, and disables automatic learning. Chat history and saved training plan are separate.") },
        confirmButton = { TextButton(onClick = {
            try { PersonalCoachMemory.clear(ctx); status = "Coach context cleared." }
            catch (_: Exception) { status = "Unable to clear Coach context." }
            confirmClear = false
        }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
}

package com.otidotid.alke.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.otidotid.alke.websync.WebSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun WebSyncScreen() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(WebSync.Status(false, 0L, "Not connected")) }
    var origin by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            if (!busy) {
                try { status = WebSync.status(context) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "Local configuration unavailable" }
            }
            delay(2000)
        }
    }
    ScreenScaffold(title = "Web Sync", subtitle = "Personal Health Analytics") {
        AlkeCard(padding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (status.enabled) "Automatic sync enabled" else "Web Sync is off",
                    style = AlkeType.title2, color = Palette.textPrimary)
                Text(status.message, color = Palette.textSecondary)
                Text("Last successful sync: " + if (status.lastSuccess > 0)
                    DateFormat.getDateTimeInstance().format(Date(status.lastSuccess)) else "Never",
                    color = Palette.textSecondary)
                Text("Daily metrics, weekly scores, fitness factors, sleep, workout, numeric labs, cached AI Insights and recent HR/RR samples · read-only web dashboard", color = Palette.textSecondary)
                if (status.enabled) {
                    Button(onClick = { WebSync.enqueue(context, manual = true); message = "Sync requested" }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth()) { Text("Sync now") }
                    TextButton(onClick = {
                        scope.launch {
                            busy = true
                            try { WebSync.disable(context); status = WebSync.status(context); message = "Automatic sync paused" }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "Could not pause sync" }
                            finally { busy = false }
                        }
                    }, enabled = !busy) { Text("Pause and remove saved token") }
                } else {
                    OutlinedTextField(value = origin, onValueChange = { origin = it }, label = { Text("Worker HTTPS URL") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("New sync token") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = consent, onCheckedChange = { consent = it })
                        Text("I have rotated both Cloudflare tokens, verified read/write separation, and consent to upload daily health metrics, weekly fitness scores and factors, sleep, workout, numeric lab readings, previously generated AI Insights summaries and recent HR/RR sample history.")
                    }
                    Button(onClick = {
                        scope.launch {
                            busy = true
                            try {
                                WebSync.enable(context, origin, token)
                                token = ""
                                status = WebSync.status(context)
                                message = "Connection verified; sync queued"
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "Connection failed. Verify URL and new sync token." }
                            finally { busy = false }
                        }
                    }, enabled = !busy && consent && origin.isNotBlank() && token.length == 64,
                        modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Checking…" else "Connect and enable automatic sync") }
                }
                if (message.isNotEmpty()) Text(message, color = Palette.textSecondary)
                Text("Pausing stops future uploads; it does not erase records already in the cloud. This beta exports locally available daily, fitness, sleep, workout and numeric lab history plus a rolling 14-day HR/RR sample window. It does not retrieve archived history or send GPS routes, raw journal entries, notes or qualitative lab text. Cached AI summaries may contain derived personal information. Previously uploaded summaries remain in the cloud after pausing. Explicit matching sleep and detected workout dismissals are synchronized; other deletions are not yet supported.",
                    color = Palette.textSecondary)
            }
        }
    }
}

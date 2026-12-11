package com.otidotid.alke.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.otidotid.alke.data.PairedDeviceRow
import com.otidotid.alke.data.SourceKind
import com.otidotid.alke.data.DeviceStatus
import com.otidotid.alke.helio.HelioLab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.openstrap.app.ble.BleScanner
import org.openstrap.app.ble.HELIO_STRAP_NAMES

private data class HelioChoice(val address: String, val name: String, val origin: String)

@SuppressLint("MissingPermission")
private fun existingHelioChoices(context: Context): List<HelioChoice> {
    val manager = context.getSystemService(BluetoothManager::class.java) ?: return emptyList()
    val connected = runCatching { manager.getConnectedDevices(BluetoothProfile.GATT) }.getOrDefault(emptyList())
    val bonded = runCatching { manager.adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
    val connectedAddresses = connected.map { it.address }.toSet()
    return (connected + bonded).distinctBy { it.address }.mapNotNull { device ->
        val name = runCatching { device.name }.getOrNull().orEmpty()
        if (!HELIO_STRAP_NAMES.any { name.startsWith(it, ignoreCase = true) } &&
            !name.startsWith("Helio Strap", ignoreCase = true)) return@mapNotNull null
        HelioChoice(device.address, name, if (device.address in connectedAddresses) "Connected in Android" else "Paired in Android")
    }
}

@Composable
internal fun HelioPairDialog(viewModel: AppViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember { BleScanner(ctx.applicationContext) }
    var existing by remember { mutableStateOf(existingHelioChoices(ctx)) }
    var found by remember { mutableStateOf<List<HelioChoice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("") }
    var fullSync by remember { mutableStateOf(true) }
    var key by remember { mutableStateOf("") }
    var showZepp by remember { mutableStateOf(false) }
    var zeppAddress by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val requestScan = rememberRequestScan {
        existing = existingHelioChoices(ctx)
        found = emptyList()
        error = ""
        scanning = true
    }
    LaunchedEffect(scanning) {
        if (scanning) {
            try {
                withTimeoutOrNull(15000L) {
                    scanner.scan().collect { device ->
                        found = (found.filterNot { it.address == device.address } +
                            HelioChoice(device.address, device.name, "Nearby · ${device.rssi} dBm"))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Bluetooth scan failed"
            } finally { scanning = false }
        }
    }
    val choices = (existing + found).distinctBy { it.address }
    if (showZepp) {
        HelioZeppSignIn(onDismiss = { showZepp = false }, onSelect = { device ->
            val auth = device.authKey
            if (auth != null) {
                found = found.filterNot { it.address == device.macAddress } + HelioChoice(device.macAddress, "Helio Strap", "Zepp account · verified device")
                selected = device.macAddress
                zeppAddress = device.macAddress
                key = auth
                fullSync = true
                error = ""
            }
            showZepp = false
        })
    }
    val requestConnect = rememberRequestScan {
        if (selected.isBlank() || choices.none { it.address == selected }) {
            error = "Select a Helio Strap first."
        } else if (fullSync && key.isNotBlank() && !Regex("(?i)(0x)?[0-9a-f]{32}").matches(key.trim())) {
            error = "Key must contain 32 hexadecimal characters."
        } else {
            scanning = false
            busy = true
            scope.launch {
                try {
                    if (fullSync && key.isNotBlank() && !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HelioLab.saveKey(ctx, key, selected) }) {
                        busy = false
                        error = "Unable to save authentication key."
                        return@launch
                    }
                    HelioLab.setLiveOnly(ctx, !fullSync)
                    val now = System.currentTimeMillis()/1000
                    viewModel.registerDevice(PairedDeviceRow(id=HelioLab.ID,brand="Amazfit",model="Helio Strap",nickname="Helio Strap",peripheralId=selected,sourceKind=SourceKind.huami.name,capabilities=if(fullSync) "hr,rr,sleep,hrv,spo2,steps,workouts,battery" else "hr,battery",status=DeviceStatus.paired.name,addedAt=now,lastSeenAt=now),makeActive=viewModel.pairedDevices().none { it.status == DeviceStatus.active.name && it.brand.equals("WHOOP", ignoreCase=true) })
                    viewModel.connect(promoteService=true)
                    onClose()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { busy = false; error = "Connection could not start: " + e.javaClass.simpleName }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Connect Helio Strap") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sign in to Zepp to sync your Helio Strap. Keep the strap paired in Zepp.")
                TextButton(onClick = { requestScan() }, enabled = !busy && !scanning) { Text(if (scanning) "Searching…" else "Find Helio Strap") }
                choices.forEach { device ->
                    TextButton(onClick = {
                        if (selected != device.address) { key = ""; zeppAddress = null }
                        selected = device.address
                    }, enabled = !busy) {
                        Column {
                            Text(device.name + if (selected == device.address) "  ✓" else "")
                            Text(if (device.origin.startsWith("Zepp")) "Zepp account" else "Nearby device", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (!scanning && choices.isEmpty()) Text("No Helio found yet. Tap Find Helio Strap.")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = fullSync, onCheckedChange = { fullSync = it }, enabled = !busy)
                    Text("Sync health history")
                }
                if (fullSync) {
                    Button(onClick = { scanning = false; showZepp = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Sign in with Zepp") }
                    if (zeppAddress == selected && zeppAddress != null) Text("Helio is ready to connect.")
                    else {
                        Text("Or enter your existing device key. Leave blank to reuse a saved key.")
                        OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("Zepp authentication key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = !busy && selected.isNotBlank(), onClick = requestConnect) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } },
    )
}

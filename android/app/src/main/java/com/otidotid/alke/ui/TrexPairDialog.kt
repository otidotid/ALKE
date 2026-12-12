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
import com.otidotid.alke.trex.TrexLab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.otidotid.alke.trex.TrexBleScanner
import com.otidotid.alke.trex.TrexIdentity

private data class TrexChoice(val address: String, val name: String, val origin: String)

@SuppressLint("MissingPermission")
private fun existingTrexChoices(context: Context): List<TrexChoice> {
    val manager = context.getSystemService(BluetoothManager::class.java) ?: return emptyList()
    val connected = runCatching { manager.getConnectedDevices(BluetoothProfile.GATT) }.getOrDefault(emptyList())
    val bonded = runCatching { manager.adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
    val connectedAddresses = connected.map { it.address }.toSet()
    return (connected + bonded).distinctBy { it.address }.mapNotNull { device ->
        val name = runCatching { device.name }.getOrNull().orEmpty()
        if (!TrexIdentity.acceptsName(name)) return@mapNotNull null
        TrexChoice(device.address, name, if (device.address in connectedAddresses) "Connected in Android" else "Paired in Android")
    }
}

@Composable
internal fun TrexPairDialog(viewModel: AppViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember { TrexBleScanner(ctx.applicationContext) }
    var existing by remember { mutableStateOf(existingTrexChoices(ctx)) }
    var found by remember { mutableStateOf<List<TrexChoice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("") }
    var fullSync by remember { mutableStateOf(true) }
    var key by remember { mutableStateOf("") }
    var showZepp by remember { mutableStateOf(false) }
    var zeppAddress by remember { mutableStateOf<String?>(null) }
    var cloudChoice by remember { mutableStateOf<TrexChoice?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val requestScan = rememberRequestScan {
        existing = existingTrexChoices(ctx)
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
                            TrexChoice(device.address, device.name, "Nearby · ${device.rssi} dBm"))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Bluetooth scan failed"
            } finally { scanning = false }
        }
    }
    val localChoices = (found + existing).distinctBy { it.address.uppercase(java.util.Locale.ROOT) }
    val choices = (localChoices + listOfNotNull(cloudChoice)).distinctBy { it.address.uppercase(java.util.Locale.ROOT) }
    if (showZepp) {
        TrexZeppSignIn(onDismiss = { showZepp = false }, onSelect = { device ->
            val auth = device.authKey
            if (auth != null) {
                val cloud = TrexChoice(device.macAddress, "T-Rex Ultra 2", "Zepp account")
                cloudChoice = cloud
                val local = localChoices.firstOrNull { it.address.equals(device.macAddress, ignoreCase = true) }
                val previous = selected
                selected = local?.address ?: device.macAddress
                zeppAddress = device.macAddress
                key = auth
                fullSync = true
                error = if (previous.isNotBlank() && !previous.equals(device.macAddress, ignoreCase = true))
                    "Zepp address differs from the selected Bluetooth device. Verify the address before connecting." else ""
            }
            showZepp = false
        })
    }
    val requestConnect = rememberRequestScan {
        if (selected.isBlank() || choices.none { it.address == selected }) {
            error = "Select a T-Rex Ultra 2 first."
        } else if (fullSync && key.isNotBlank() && !Regex("(?i)(0x)?[0-9a-f]{32}").matches(key.trim())) {
            error = "Key must contain 32 hexadecimal characters."
        } else {
            scanning = false
            busy = true
            scope.launch {
                try {
                    if (fullSync && key.isNotBlank() && !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { TrexLab.saveKey(ctx, key, selected) }) {
                        busy = false
                        error = "Unable to save authentication key."
                        return@launch
                    }
                    TrexLab.setLiveOnly(ctx, !fullSync)
                    val now = System.currentTimeMillis()/1000
                    viewModel.registerDevice(PairedDeviceRow(id=TrexLab.ID,brand="Amazfit",model="T-Rex Ultra 2",nickname="T-Rex Ultra 2",peripheralId=selected,sourceKind=SourceKind.huami.name,capabilities=if(fullSync) "hr,sleep,hrv,spo2,steps,workouts,battery" else "hr,battery",status=DeviceStatus.paired.name,addedAt=now,lastSeenAt=now),makeActive=viewModel.pairedDevices().none { it.status == DeviceStatus.active.name && it.brand.equals("WHOOP", ignoreCase=true) })
                    viewModel.reconnectTrex(force = false)
                    onClose()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { busy = false; error = "Connection could not start: " + e.javaClass.simpleName }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Connect T-Rex Ultra 2") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Find your T-Rex over Bluetooth first, then link Zepp for health history. Keep the watch paired in Zepp.")
                TextButton(onClick = { requestScan() }, enabled = !busy && !scanning) { Text(if (scanning) "Searching…" else "Find T-Rex Ultra 2") }
                choices.forEach { device ->
                    TextButton(onClick = {
                        if (!selected.equals(device.address, ignoreCase = true) && !device.address.equals(zeppAddress, ignoreCase = true)) { key = ""; zeppAddress = null }
                        selected = device.address
                    }, enabled = !busy) {
                        Column {
                            Text(device.name + if (selected == device.address) "  ✓" else "")
                            Text("${device.origin} · ${device.address.takeLast(5)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (!scanning && choices.isEmpty()) Text("No T-Rex found yet. Tap Find T-Rex Ultra 2.")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = fullSync, onCheckedChange = { fullSync = it }, enabled = !busy)
                    Text("Sync health history")
                }
                if (fullSync) {
                    Button(onClick = { scanning = false; showZepp = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Sign in with Zepp") }
                    if (zeppAddress != null && selected.equals(zeppAddress, ignoreCase = true)) Text(if (localChoices.any { it.address.equals(selected, ignoreCase = true) }) "Bluetooth address matches Zepp. Ready to connect." else "Key found. Bluetooth address not yet verified. Tap Find T-Rex to check.")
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

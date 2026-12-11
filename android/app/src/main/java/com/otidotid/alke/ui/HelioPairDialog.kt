package com.otidotid.alke.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.otidotid.alke.ble.WhoopConnectionService
import com.otidotid.alke.data.PairedDeviceRow
import com.otidotid.alke.data.SourceKind
import com.otidotid.alke.data.DeviceStatus
import com.otidotid.alke.helio.HelioLab
import kotlinx.coroutines.launch

@Composable
internal fun HelioPairDialog(viewModel: AppViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember { viewModel.makeHuamiScanner() }
    val found by scanner.discovered.collectAsState()
    val scanning by scanner.scanning.collectAsState()
    val status by HelioLab.status.collectAsState()
    val scanError by scanner.needsPairing.collectAsState()
    var selected by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val requestScan = rememberRequestScan { scanner.scan() }
    LaunchedEffect(Unit) {
        selected = viewModel.pairedDevices().firstOrNull { it.id==HelioLab.ID }?.peripheralId.orEmpty()
    }
    LaunchedEffect(scanning) { if (scanning) { kotlinx.coroutines.delay(15_000); scanner.stopScan() } }
    DisposableEffect(Unit) { onDispose { scanner.stop() } }
    val requestConnect = rememberRequestScan {
        if (android.os.Build.VERSION.SDK_INT>=31 && androidx.core.content.ContextCompat.checkSelfPermission(ctx,android.Manifest.permission.BLUETOOTH_CONNECT)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            error = "Allow Nearby devices permission in Android settings."
        } else if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(selected.trim().uppercase())) {
            error = "Select your Helio or enter its Bluetooth address."
        } else if (found.any { it.address.equals(selected.trim(), true) && !it.connectable }) {
            error = "This advertisement is not connectable. Wait for a connectable Helio result or scan again."
        } else if (key.isNotBlank() && !Regex("(?i)(0x)?[0-9a-f]{32}").matches(key.trim())) {
            error = "Key must contain 32 hexadecimal characters."
        } else {
            scanner.stop(); busy=true
            scope.launch {
                try {
                    if (key.isNotBlank() && !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HelioLab.saveKey(ctx, key) }) {
                        busy=false; error="Unable to store key securely. Retry or leave it blank for live HR only."
                        return@launch
                    }
                    val now=System.currentTimeMillis()/1000
                    viewModel.registerDevice(PairedDeviceRow(id=HelioLab.ID,brand="Amazfit",model="Helio Strap",nickname="Helio Strap",peripheralId=selected.trim().uppercase(),sourceKind=SourceKind.huami.name,capabilities="hr",status=DeviceStatus.paired.name,addedAt=now,lastSeenAt=now),makeActive=true)
                    viewModel.connect(promoteService=true)
                    onClose()
                } catch(e:Exception) { busy=false; error="Pairing could not start: "+e.javaClass.simpleName }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Amazfit Helio Strap") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Keep Zepp paired. Enable Heart Rate Push there. History needs your existing 32-hex Zepp device authentication key; no factory reset or new binding.")
                Text(status, color = MaterialTheme.colorScheme.primary)
                scanError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { requestScan() }, enabled = !busy && !scanning) { Text(if (scanning) "Scanning…" else "Scan for Helio") }
                found.forEach { device ->
                    TextButton(onClick = { selected = device.address }, enabled = !busy && device.connectable) {
                        Text(device.name + " · " + device.address.takeLast(5) + " · " + device.rssi + " dBm" + (if (device.connectable) "" else " · Not connectable") + if (selected == device.address) "  ✓" else "")
                    }
                }
                if (!scanning && found.isEmpty()) Text("No devices found? Check Heart Rate Push or enter Helio's address manually.")
                OutlinedTextField(value = selected, onValueChange = { selected = it }, label = { Text("Helio Bluetooth address") }, singleLine = true)
                OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("Zepp auth key (optional for live HR)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = requestConnect) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } },
    )
}

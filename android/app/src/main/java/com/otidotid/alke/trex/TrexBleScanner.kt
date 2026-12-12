package com.otidotid.alke.trex

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.openstrap.app.ble.FoundDevice

/** Discovery only; do not connect based on a generic Amazfit advertising name. */
internal class TrexBleScanner(private val context: Context) {
    @SuppressLint("MissingPermission")
    fun scan(expectedAddress: String? = null): Flow<FoundDevice> = callbackFlow {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                // A registered exact address can be recognized even when the advertisement
                // omits its name. Discovery of a new device still requires the model identity.
                val exact = expectedAddress != null && result.device.address.equals(expectedAddress, ignoreCase = true)
                val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull()
                if (exact || (name != null && TrexIdentity.acceptsName(name))) {
                    if (android.os.Build.VERSION.SDK_INT >= 26 && !result.isConnectable) return
                    trySend(FoundDevice(result.device.address, name ?: "T-Rex Ultra 2", result.rssi))
                }
            }
            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("Scan failed ($errorCode)"))
            }
        }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }
}

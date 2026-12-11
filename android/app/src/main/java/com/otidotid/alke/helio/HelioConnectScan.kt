package com.otidotid.alke.helio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Do not substitute another anonymous sensor for the explicitly selected device. */
internal object HelioConnectScan {
    @SuppressLint("MissingPermission")
    suspend fun find(context: Context, address: String): BluetoothDevice? = withContext(Dispatchers.Main.immediate) {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val scanner = manager?.adapter?.bluetoothLeScanner ?: return@withContext null
        val result = CompletableDeferred<BluetoothDevice?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, scan: ScanResult) {
                if (scan.isConnectable && scan.device.address.equals(address, true)) {
                    result.complete(scan.device)
                }
            }
            override fun onScanFailed(errorCode: Int) { result.complete(null) }
        }
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            withTimeoutOrNull(8_000L) { result.await() }
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }
}

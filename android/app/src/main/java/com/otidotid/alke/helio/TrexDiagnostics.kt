package com.otidotid.alke.helio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.UUID

/** Bounded, private, in-session diagnostic log. Only controlled events and sanitized socket errors. */
internal object TrexDiagnostics {
    val lines = MutableStateFlow<List<String>>(emptyList())
    @Synchronized fun add(message: String) {
        val line = "${Instant.now()}  ${sanitize(message)}"
        lines.value = (lines.value + line).takeLast(300)
    }
    fun sanitize(message: String): String = message
        .replace(Regex("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}"), "[address]")
        .replace(Regex("(?i)\\b[0-9a-f]{24,}\\b"), "[redacted]")
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .take(300)
    // Socket exceptions only; NEVER pass protocol/auth exceptions or arbitrary device payloads here.
    fun socketError(e: Exception): String {
        val details = generateSequence<Throwable>(e) { it.cause }.take(3).joinToString(" / ") {
            it.javaClass.simpleName + ": " + sanitize(it.message.orEmpty())
        }
        return sanitize(details)
    }
    fun report(): String = "ALKE - TREX R5 · Bluetooth connection diagnostics\n" +
        "Android API ${android.os.Build.VERSION.SDK_INT}\n" +
        "No auth keys, raw Bluetooth payloads, or individual health readings included; sync counts and status only.\n" +
        lines.value.joinToString("\n", postfix = "\n")
}

/** Android SDP results may contain cached UUIDs; absent UUID is not proof that the service is absent. */
@SuppressLint("MissingPermission")
internal suspend fun probeTrexSdp(context: Context, device: BluetoothDevice, service: UUID) {
    val cached = device.uuids.orEmpty().map { it.uuid }
    TrexDiagnostics.add("SDP cache: ${cached.size} UUIDs; target=${service in cached}")
    val result = CompletableDeferred<Array<ParcelUuid>?>()
    val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_UUID) return
            val remote = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            if (remote?.address != device.address) return
            val uuids = intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
                ?.filterIsInstance<ParcelUuid>()?.toTypedArray()
            result.complete(uuids)
        }
    }
    var registered = false
    try {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_UUID), ContextCompat.RECEIVER_EXPORTED)
        registered = true
        if (!device.fetchUuidsWithSdp()) {
            TrexDiagnostics.add("SDP query not started by Android; continuing with UUID socket")
            return
        }
        val reply = withTimeoutOrNull(12_000L) { result.await() }
        if (reply == null) TrexDiagnostics.add("SDP result absent or timed out; continuing with UUID socket")
        else TrexDiagnostics.add("SDP callback: ${reply.size} UUIDs; target=${reply.any { it.uuid == service }} (may be cached)")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        TrexDiagnostics.add("SDP error: " + TrexDiagnostics.socketError(e))
    } finally {
        if (registered) runCatching { context.unregisterReceiver(receiver) }
    }
}

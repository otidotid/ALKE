package com.otidotid.alke.helio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.openstrap.protocol.StrapLink
import org.openstrap.app.ble.StrapUuids
import java.io.BufferedInputStream
import java.security.SecureRandom
import java.util.UUID

/** A fresh authenticated Zepp session can run over logical 0016/0017 channels on RFCOMM.
 * Uses Android's secure, UUID-based socket (SDP), not a hard-coded RFCOMM channel.
 */
@SuppressLint("MissingPermission")
internal class TrexRfcommLink(private val device: BluetoothDevice) : StrapLink, AutoCloseable {
    private lateinit var socket: BluetoothSocket
    private val frames = Channel<TrexRfcommCodec.Frame>(64)
    private val writeLock = Mutex()
    private val dataWriteLock = Mutex()
    private val ackGate = TrexRfcommAckGate()
    private val txCount = java.util.concurrent.atomic.AtomicLong(0)
    private val ackCount = java.util.concurrent.atomic.AtomicLong(0)
    private val unmatchedAckCount = java.util.concurrent.atomic.AtomicLong(0)
    private var sequence = 0
    private var reader: Job? = null
    private var router: Job? = null
    private var channels: Map<Int, UUID> = emptyMap()
    @Volatile private var session = -1
    override var payloadMtu = 20
        private set
    private val control = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    private val data = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    private val historyControl = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    private val historyData = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    private val historyControlUuid = UUID.fromString("00000004-0000-3512-2118-0009af100700")
    private val historyDataUuid = UUID.fromString("00000005-0000-3512-2118-0009af100700")
    val historyControlNotifications: Flow<ByteArray> = historyControl
    val historyDataNotifications: Flow<ByteArray> = historyData
    fun hasHistoryControl() = historyControlUuid in channels.values
    fun hasHistoryData() = historyDataUuid in channels.values
    suspend fun writeHistoryControl(bytes: ByteArray) = write(historyControlUuid, bytes)
    @Volatile var endReason = "Session ended"
        private set
    @Volatile var lastTraffic = 0L
        private set
    val active: Boolean get() = !ended.isCompleted

    override val controlNotifications: Flow<ByteArray> = control
    override val dataNotifications: Flow<ByteArray> = data
    val ended = CompletableDeferred<Unit>()

    suspend fun open(scope: CoroutineScope, status: (String) -> Unit) {
        var connected = false
        var lastError = "No socket attempt"
        for (secure in listOf(true, false)) {
            val method = if (secure) "Secure RFCOMM" else "Insecure RFCOMM fallback"
            status("$method · connecting")
            val begin = android.os.SystemClock.elapsedRealtime()
            var candidate: BluetoothSocket? = null
            try {
                // Only the selected, existing bonded device; application auth is still mandatory.
                check(device.bondState == BluetoothDevice.BOND_BONDED) { "Bond no longer present" }
                val attempt = if (secure) device.createRfcommSocketToServiceRecord(TrexRfcommCodec.service)
                    else device.createInsecureRfcommSocketToServiceRecord(TrexRfcommCodec.service)
                candidate = attempt
                withTimeout(25_000L) {
                    suspendCancellableCoroutine<Unit> { continuation ->
                        continuation.invokeOnCancellation { runCatching { attempt.close() } }
                        Thread({
                            continuation.resumeWith(runCatching { attempt.connect() })
                        }, "trex-rfcomm-connect").apply { isDaemon = true }.start()
                    }
                }
                socket = attempt
                connected = true
                TrexDiagnostics.add("$method: connected in ${android.os.SystemClock.elapsedRealtime()-begin} ms")
                break
            } catch (e: Exception) {
                runCatching { candidate?.close() }
                if (!currentCoroutineContext().isActive) throw e
                lastError = "$method: ${TrexDiagnostics.socketError(e)}"
                TrexDiagnostics.add("$lastError (${android.os.SystemClock.elapsedRealtime()-begin} ms)")
                if (secure) delay(1200)
            }
        }
        check(connected) { lastError }
        status("RFCOMM socket connected · discovering channels")
        reader = scope.launch(Dispatchers.IO) {
            try {
                val input = BufferedInputStream(socket.inputStream)
                while (isActive) {
                    val frame = TrexRfcommCodec.read(input)
                    lastTraffic = android.os.SystemClock.elapsedRealtime()
                    if (frame.command == 8) {
                        when (ackGate.accept(frame.payload)) {
                            1 -> ackCount.incrementAndGet()
                            -1 -> TrexDiagnostics.add("RFCOMM matching ACK rejected")
                            else -> unmatchedAckCount.incrementAndGet()
                        }
                    } else frames.send(frame)
                }
            } catch (e: Exception) {
                if (isActive) {
                    if (endReason == "Session ended") endReason = "Socket read: " + TrexDiagnostics.socketError(e)
                    TrexDiagnostics.add(endReason)
                    frames.close(e)
                }
            } finally {
                ackGate.fail()
                frames.close()
                ended.complete(Unit)
            }
        }
        send(1)
        val directory = await(2)
        channels = TrexRfcommCodec.channels(directory.payload)
        require(StrapUuids.CHANNEL_CONTROL in channels.values && StrapUuids.CHANNEL_DATA in channels.values) { "Zepp channel pair missing" }
        status("RFCOMM · ${channels.size} channels discovered")
        TrexDiagnostics.add("Logical history control=${hasHistoryControl()}, history data=${hasHistoryData()}")
        val nonce = ByteArray(4).also { SecureRandom().nextBytes(it) }
        send(3, nonce)
        val response = TrexRfcommCodec.session(await(4).payload, nonce)
        session = response.id
        // Preserve conservative fragmentation. Never exceed the advertised serial MTU.
        payloadMtu = (response.mtu - 4).coerceIn(19, 1024)
        status("RFCOMM session ready · MTU ${response.mtu}")
        router = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                for (frame in frames) {
                    val p = frame.payload
                    when (frame.command) {
                        5 -> if (p.isNotEmpty() && TrexRfcommCodec.u8(p[0]) == session) {
                            endReason = "Watch ended RFCOMM session"
                            TrexDiagnostics.add(endReason)
                            break
                        }
                        7 -> {
                            if (p.size < 4 || TrexRfcommCodec.u8(p[0]) != session) continue
                            val uuid = channels[TrexRfcommCodec.u16(p,1)] ?: continue
                            if (p[3] != 0.toByte()) send(8, TrexRfcommCodec.ack(session,frame.sequence))
                            val body = p.copyOfRange(4,p.size)
                            when (uuid) {
                                StrapUuids.CHANNEL_CONTROL -> control.emit(body)
                                StrapUuids.CHANNEL_DATA -> data.emit(body)
                                historyControlUuid -> historyControl.emit(body)
                                historyDataUuid -> historyData.emit(body)
                            }
                        }
                        9 -> if (p.isNotEmpty() && TrexRfcommCodec.u8(p[0]) == session)
                            send(10,byteArrayOf(session.toByte(),1,0,0))
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (endReason == "Session ended") endReason = "Frame router: " + e.javaClass.simpleName
                TrexDiagnostics.add("Frame router: " + e.javaClass.simpleName)
            } finally { ackGate.fail(); ended.complete(Unit) }
        }
    }
    private suspend fun await(command: Int): TrexRfcommCodec.Frame = withTimeout(12_000L) {
        var frame = frames.receive()
        while (frame.command != command) frame = frames.receive()
        frame
    }
    private suspend fun send(command: Int, bytes: ByteArray = byteArrayOf()) = writeLock.withLock {
        val frame = TrexRfcommCodec.encode(command, sequence, bytes)
        sequence = (sequence + 1) and 255
        withContext(Dispatchers.IO) { socket.outputStream.write(frame); socket.outputStream.flush() }
    }
    private suspend fun write(uuid: UUID, bytes: ByteArray) {
        val number = channels.entries.firstOrNull { it.value == uuid }?.key ?: error("Logical channel unavailable")
        check(session >= 0)
        dataWriteLock.withLock {
            var waiting: TrexRfcommAckGate.Pending? = null
            try {
                check(active) { "RFCOMM session ended" }
                writeLock.withLock {
                    val seq = sequence
                    val entry = ackGate.begin(session, seq)
                    waiting = entry
                    val frame = TrexRfcommCodec.encode(7, seq, TrexRfcommCodec.channelPayload(session,number,bytes))
                    sequence = (sequence + 1) and 255
                    txCount.incrementAndGet()
                    withContext(Dispatchers.IO) { socket.outputStream.write(frame); socket.outputStream.flush() }
                }
                // No output lock is held during the ACK wait, so inbound control responses remain possible.
                val entry = checkNotNull(waiting)
                if (withTimeoutOrNull(5_000L) { entry.result.await(); true } != true) {
                    throw java.io.IOException("RFCOMM ACK timeout")
                }
            } catch (e: Exception) {
                if (waiting != null && active && endReason == "Session ended") {
                    endReason = if (e is CancellationException) "RFCOMM write cancelled before completion"
                        else "RFCOMM data write/ACK failed: " + e.javaClass.simpleName
                    TrexDiagnostics.add(endReason)
                    // Do not replay a possibly accepted data frame. Recover using a fresh authenticated session.
                    if (::socket.isInitialized) runCatching { socket.close() }
                    ended.complete(Unit)
                }
                throw e
            } finally {
                waiting?.let { ackGate.finish(it) }
            }
        }
    }
    override suspend fun writeControl(data: ByteArray) = write(StrapUuids.CHANNEL_CONTROL,data)
    override suspend fun writeData(data: ByteArray) = write(StrapUuids.CHANNEL_DATA,data)
    override fun close() {
        if (::socket.isInitialized) runCatching { socket.close() }
        ackGate.fail()
        TrexDiagnostics.add("RFCOMM flow summary: sent=${txCount.get()}; acked=${ackCount.get()}; unmatched=${unmatchedAckCount.get()}")
        reader?.cancel()
        router?.cancel()
        frames.cancel()
        ended.complete(Unit)
    }
}

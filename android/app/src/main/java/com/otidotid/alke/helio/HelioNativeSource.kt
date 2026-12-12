package com.otidotid.alke.helio

import android.content.Context
import com.otidotid.alke.ai.CloudActivityScheduler
import com.otidotid.alke.ai.CloudSleepSettings
import com.otidotid.alke.ble.LiveHrSource
import com.otidotid.alke.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.openstrap.protocol.ChannelSession
import org.openstrap.protocol.history.*
import org.openstrap.protocol.services.BatteryInfo
import org.openstrap.protocol.services.DeviceFeatures
import org.openstrap.protocol.services.Endpoints
import org.openstrap.protocol.services.LiveHeartRate
import org.openstrap.protocol.services.ConnectCodec
import org.openstrap.protocol.u8
import java.time.ZoneId

/** Independent native ALKE source. Never changes the strap's binding or firmware. */
class HelioNativeSource(
    private val context: Context,
    private val id: String,
    private val repo: WhoopRepository,
    private val live: (Int, List<Int>) -> Unit,
    private val battery: (Int) -> Unit,
    private val log: (String) -> Unit,
) : LiveHrSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = Channel<Unit>(Channel.CONFLATED)
    private var runner: Job? = null
    @Volatile private var address: String? = null
    @Volatile private var connecting = false
    @Volatile private var runningLiveOnly = true
    @Volatile private var runningKeyRevision = -1L
    private val zone = ZoneId.systemDefault()
    private fun say(s: String) { HelioLab.status.value = s; log( "T-Rex: " + s) }
    override fun scan() { say("Select the T-Rex Ultra 2 in Add Device") }
    @Synchronized override fun connect(address: String) {
        // SourceCoordinator and foreground-service entry points may both start the same source.
        // Do not cancel a Classic handshake already running for the selected address.
        if (this.address == address && runningLiveOnly == HelioLab.liveOnly(context) && (runningLiveOnly || runningKeyRevision == HelioLab.keyRevision) && runner?.isActive == true) return
        startLink(address)
    }
    @Synchronized private fun startLink(address: String) {
        this.address = address
        val liveOnly = HelioLab.liveOnly(context)
        runningLiveOnly = liveOnly
        runningKeyRevision = HelioLab.keyRevision
        HelioLab.addressStatus.value = address.takeLast(8)
        val old = runner
        old?.cancel()
        runner = scope.launch {
            old?.join()
            HelioLab.loadContact(context, address)
            var attempt = 0
            while (isActive) {
                HelioLab.attemptCount.value++
                val started = android.os.SystemClock.elapsedRealtime()
                try { TrexDiagnostics.add("Connection attempt " + HelioLab.attemptCount.value); connectedClassic(address, liveOnly); if (android.os.SystemClock.elapsedRealtime()-started >= 60000) attempt = 0 }
                catch (e: Exception) {
                    if (!currentCoroutineContext().isActive) throw e
                    val message = e.message.orEmpty().replace(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"),"[address]").take(160)
                    HelioLab.linkFailure.value = e.javaClass.simpleName + if(message.isBlank()) "" else ": $message"
                    TrexDiagnostics.add("Attempt ended: " + HelioLab.linkFailure.value)
                    say("Link failed · retrying")
                } finally { connecting=false }
                val backoff = longArrayOf(5, 15, 30, 60, 120, 300)
                delay(backoff[minOf(attempt++, backoff.lastIndex)] * 1000L)
            }
        }
    }
    fun syncNow() { request.trySend(Unit); if (runner?.isActive != true) reconnect() }
    @Synchronized fun reconnect(force: Boolean = false) {
        if(!force && runner?.isActive==true) return
        address?.let { startLink(it) }
    }
    @Synchronized override fun stop() { runner?.cancel(); say("Disconnected"); HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false, historyReady=false, backfilling=false, batteryPct=null) } }

    private fun publishHistoryState(ready: Boolean, syncing: Boolean, completed: Boolean = false, error: String? = null) {
        HelioLab.liveState.update { it.copy(historyReady=ready, backfilling=syncing,
            lastSyncAt=if(completed) System.currentTimeMillis()/1000 else it.lastSyncAt, lastSyncError=error) }
    }

    /** A role change waits for old Classic teardown before a new driver can publish state. */
    suspend fun stopAndAwait() {
        val old = synchronized(this) { runner.also { stop() } }
        old?.join()
    }

    /** R5 uses the R4 device-verified Classic transport for all authenticated data. */
    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun connectedClassic(addr: String, diagnosticOnly: Boolean) = coroutineScope {
        HelioLab.authStatus.value = "Not attempted"
        HelioLab.hrStatus.value = "Waiting for authentication"
        HelioLab.batteryStatus.value = "Not read"
        HelioLab.historyStatus.value = "Waiting for authentication"
        HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false, historyReady=false, backfilling=false, batteryPct=null) }
        connecting = true
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Nearby devices permission is required")
        }
        val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            ?: error("Bluetooth unavailable")
        check(adapter.isEnabled) { "Bluetooth is disabled" }
        val device = adapter.getRemoteDevice(addr)
        TrexDiagnostics.add("Selected device: type=${device.type}; bond=${device.bondState}; name matches=${TrexIdentity.acceptsName(device.name.orEmpty())}")
        TrexDiagnostics.add("Matching bonded T-Rex devices: " + adapter.bondedDevices.count { TrexIdentity.acceptsName(it.name.orEmpty()) })
        check(device.type != android.bluetooth.BluetoothDevice.DEVICE_TYPE_LE) { "Selected device is LE-only; choose Android-bonded Classic T-Rex" }
        check(device.bondState == android.bluetooth.BluetoothDevice.BOND_BONDED) { "Use the T-Rex already paired in Android Bluetooth settings" }
        val transport = TrexRfcommLink(device)
        var session: ChannelSession? = null
        val jobs = mutableListOf<Job>()
        var stage = "RFCOMM socket"
        try {
            say("Checking Bluetooth Classic services")
            TrexDiagnostics.add("Checking Bluetooth Classic service")
            // Discovery can delay Classic connection; never unpair or remove an existing bond.
            runCatching { adapter.cancelDiscovery() }
            probeTrexSdp(context, device, TrexRfcommCodec.service)
            transport.open(this) { status -> stage = status; say(status); TrexDiagnostics.add(status) }
            connecting = false
            HelioLab.linkFailure.value = "None"
            if (diagnosticOnly) {
                HelioLab.authStatus.value = "Transport verified · auth not selected"
                say("RFCOMM ready · diagnostic mode")
                transport.ended.await()
                return@coroutineScope
            }
            stage = "Zepp authentication"
            val auth = HelioLab.key(context, addr)
                ?: throw IllegalStateException("Select the bonded T-Rex and provide its Zepp authentication key")
            val s = ChannelSession(transport) { message ->
                // Do not log authentication payloads, keys, or raw device data.
                when {
                    message.startsWith("channel v") -> HelioLab.authStatus.value = "Zepp channel negotiated"
                    message.startsWith("services:") -> HelioLab.authStatus.value = "Services discovered · authenticating"
                }
            }
            session = s
            s.start(this)
            HelioLab.authStatus.value = "Authenticating over RFCOMM"
            try {
                withTimeout(65_000L) { s.handshake(auth) }
                check(s.isAuthenticated) { "Zepp authentication not confirmed" }
            } finally { auth.fill(0) }
            HelioLab.authStatus.value = "Authenticated"
            TrexDiagnostics.add("Zepp authentication confirmed")
            HelioLab.markContact(context, addr)
            HelioLab.liveState.update { it.copy(connected=true) }
            repo.upsertDevice(id, addr, "Amazfit T-Rex Ultra 2")
            stage = "Battery read"
            say("Authenticated · reading battery")
            val level = if (s.services.has(Endpoints.BATTERY)) {
                runCatching { s.request(Endpoints.BATTERY, BatteryInfo.VERSION, 5000) { it.isNotEmpty() && it.u8(0) == BatteryInfo.VERSION_REPLY } }
                val response = runCatching {
                    s.request(Endpoints.BATTERY, BatteryInfo.GET, 10000) { it.isNotEmpty() && it.u8(0) == 4 }
                }.getOrNull()
                response?.let { BatteryInfo.parseChannel(it)?.level }
            } else null
            if (level != null && level in 0..100) {
                HelioLab.markContact(context, addr)
                HelioLab.liveState.update { it.copy(batteryPct=level.toDouble()) }
                HelioLab.batteryStatus.value = "$level% received"
                battery(level)
                repo.insert(StreamBatch(battery=listOf(BatteryRow(System.currentTimeMillis()/1000,level.toDouble(),null))),id)
                say("RFCOMM authenticated · battery verified")
                TrexDiagnostics.add("Battery response validated")
            } else {
                HelioLab.batteryStatus.value = "No valid battery response"
                say("RFCOMM authenticated · battery unavailable")
                TrexDiagnostics.add("Battery response unavailable")
            }
            stage = "Health session"
            TrexDiagnostics.add("Authenticated service list: history=${s.services.has(Endpoints.HISTORY)}, HR=${s.services.has(Endpoints.HEART_RATE)}, open app=${s.services.has(Endpoints.OPEN_APP)}")
            if (s.services.has(DeviceFeatures.ENDPOINT)) {
                s.features = try {
                    DeviceFeatures.parseMessage(s.request(DeviceFeatures.ENDPOINT, DeviceFeatures.request, 5000) {
                        it.isNotEmpty() && it.u8(0) == DeviceFeatures.REPLY
                    })
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { TrexDiagnostics.add("Device feature query: " + e.javaClass.simpleName); null }
            }
            // Never invent samples; only accept valid native live BPM from the Zepp endpoint.
            if (s.services.has(Endpoints.HEART_RATE) && s.services.has(Endpoints.OPEN_APP)) {
                var lastHrArrival = 0L
                var lastHrTs = 0L
                val hrLock = Mutex()
                val readings = java.util.concurrent.atomic.AtomicLong(0)
                jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                    s.messagesFor(Endpoints.HEART_RATE).collect { packet ->
                        val bpm = LiveHeartRate.parsePush(packet) ?: return@collect
                        if (bpm !in 30..220 || !transport.active) return@collect
                        hrLock.withLock {
                        lastHrArrival = android.os.SystemClock.elapsedRealtime()
                        val received = readings.incrementAndGet()
                        HelioLab.markContact(context, addr)
                        HelioLab.hrStatus.value = "Zepp live HR · $received readings"
                        HelioLab.liveState.update { it.copy(heartRate=bpm, connected=true, streamingLiveHR=true) }
                        live(bpm, emptyList())
                        val now = System.currentTimeMillis()/1000
                        if (lastHrTs != now) {
                            repo.insert(StreamBatch(hr=listOf(HrRow(now,bpm))),id)
                            lastHrTs = now
                        }
                        }
                    }
                }
                jobs += launch {
                    while (isActive && transport.active) {
                        delay(2000)
                        hrLock.withLock {
                        if (lastHrArrival > 0 && android.os.SystemClock.elapsedRealtime()-lastHrArrival > 12000) {
                            lastHrArrival = 0
                            HelioLab.hrStatus.value = "No recent live HR samples"
                            HelioLab.liveState.update { it.clearedBiometrics().copy(streamingLiveHR=false) }
                        }
                        }
                    }
                }
                jobs += launch {
                    while (isActive && transport.active) {
                        try {
                            val opened = s.request(Endpoints.OPEN_APP, LiveHeartRate.OPEN, 15000) { it.isNotEmpty() && it.u8(0)==5 }
                            check(opened.size>=2 && opened.u8(1)==0) { "HR open refused" }
                            s.request(Endpoints.HEART_RATE, LiveHeartRate.SUBSCRIBE, 5000) { it.isNotEmpty() && it.u8(0)==4 }
                            if (readings.get() == 0L) HelioLab.hrStatus.value = "Subscribed · awaiting live samples"
                            TrexDiagnostics.add("Live HR subscription accepted")
                            while (isActive && transport.active) {
                                delay(LiveHeartRate.KEEP_ALIVE_MS)
                                if (transport.active) s.send(Endpoints.OPEN_APP, LiveHeartRate.KEEP_ALIVE)
                            }
                        } catch (e: CancellationException) { throw e }
                          catch (e: Exception) {
                            HelioLab.hrStatus.value = "Live HR unavailable · retrying"
                            TrexDiagnostics.add("Live HR start/keepalive: " + e.javaClass.simpleName)
                            delay(15000)
                        }
                    }
                }
            } else {
                HelioLab.hrStatus.value = "Live HR endpoint not offered"
            }
            // Retain the reference channel-level pong handler and keep the Classic session alive.
            jobs += launch {
                while (isActive && transport.active) {
                    delay(60000)
                    if (transport.active && android.os.SystemClock.elapsedRealtime()-transport.lastTraffic >= 60000) {
                        try { transport.keepAlive() }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { TrexDiagnostics.add("Classic keepalive failed: " + e.javaClass.simpleName); transport.close() }
                    }
                }
            }
            // Battery pushes and periodic read use the same already-proven endpoint.
            if (s.services.has(Endpoints.BATTERY)) {
                suspend fun updateBattery(pct: Int) {
                    if (pct !in 0..100 || !transport.active) return
                    HelioLab.markContact(context,addr)
                    HelioLab.liveState.update { it.copy(batteryPct=pct.toDouble()) }
                    HelioLab.batteryStatus.value = "$pct% received"
                    battery(pct)
                    repo.insert(StreamBatch(battery=listOf(BatteryRow(System.currentTimeMillis()/1000,pct.toDouble(),null))),id)
                }
                jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                    s.messagesFor(Endpoints.BATTERY).collect { packet -> BatteryInfo.parseChannel(packet)?.let { updateBattery(it.level) } }
                }
                jobs += launch {
                    while (isActive && transport.active) {
                        delay(300000)
                        if (!transport.active) break
                        try {
                            val reply = s.request(Endpoints.BATTERY,BatteryInfo.GET,10000) { it.isNotEmpty() && it.u8(0)==4 }
                            BatteryInfo.parseChannel(reply)?.let { updateBattery(it.level) }
                        } catch (e: CancellationException) { throw e }
                          catch (e: Exception) { TrexDiagnostics.add("Battery refresh: " + e.javaClass.simpleName) }
                    }
                }
            }
            val historyAvailable = transport.hasHistoryData() && (s.services.has(Endpoints.HISTORY) || transport.hasHistoryControl())
            if (historyAvailable) {
                publishHistoryState(ready=true,syncing=false)
                jobs += launch {
                    while (isActive && transport.active) {
                        try {
                            publishHistoryState(ready=true,syncing=true)
                            HelioLab.historyStatus.value = "Querying supported history"
                            val completed = withTimeoutOrNull(480_000L) { history(transport,s,addr); true }
                            if (completed != true) {
                                HelioLab.historyStatus.value = "Sync timed out · reconnecting"
                                publishHistoryState(ready=false,syncing=false,error="History pass timed out")
                                TrexDiagnostics.add("History pass timed out; reopening session")
                                transport.close()
                                break
                            }
                        } catch (e: CancellationException) { throw e }
                          catch (e: Exception) {
                            HelioLab.historyStatus.value = "Incomplete · reconnecting"
                            publishHistoryState(ready=false,syncing=false,error="T-Rex history incomplete")
                            TrexDiagnostics.add("History pass failed: " + e.javaClass.simpleName)
                            transport.close()
                            break
                        }
                        if (!transport.active) break
                        withTimeoutOrNull(300_000L) { request.receive() }
                    }
                }
            } else {
                HelioLab.historyStatus.value = "History data channel not offered"
                publishHistoryState(ready=false,syncing=false,error="T-Rex history channel unavailable")
                TrexDiagnostics.add("No supported logical history channel pair")
                say("Authenticated · history channel unavailable")
            }
            transport.ended.await()
            TrexDiagnostics.add("Disconnected: " + transport.endReason)
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) throw e
            if (stage == "Zepp authentication") HelioLab.authStatus.value = "Failed: " + e.javaClass.simpleName
            HelioLab.linkFailure.value = stage + ": " + e.javaClass.simpleName
            // Do not include protocol exception payloads in diagnostics.
            val detail = if (stage.endsWith("· connecting")) TrexDiagnostics.socketError(e) else e.javaClass.simpleName
            throw IllegalStateException(stage + " failed: " + detail)
        } finally {
            jobs.forEach { it.cancel() }
            session?.stop()
            transport.close()
            connecting = false
            if (HelioLab.authStatus.value == "Authenticated") HelioLab.authStatus.value = "Disconnected · authentication required"
            HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false,historyReady=false,backfilling=false,batteryPct=null) }
        }
    }

    private suspend fun history(transport: TrexRfcommLink, s: ChannelSession, addr: String) = coroutineScope {
        val channel = s.services.has(Endpoints.HISTORY)
        val ctrl = Channel<GdspMessage>(128)
        val data = Channel<ByteArray>(256)
        val listeners = launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                transport.historyDataNotifications.collect { data.send(it) }
            }
            if (channel) launch(start = CoroutineStart.UNDISPATCHED) {
                s.messagesFor(Endpoints.HISTORY).collect { ctrl.send(FetchCodec.parse(it)) }
            } else launch(start = CoroutineStart.UNDISPATCHED) {
                transport.historyControlNotifications.collect { ctrl.send(FetchCodec.parse(it)) }
            }
        }
        try {
            val client = GdspClient({ msg ->
                if (channel) s.send(Endpoints.HISTORY, msg) else transport.writeHistoryControl(msg)
            }, ctrl, data)
            val version = client.queryVersion()
            val advertised = version?.supportedTypes()
            TrexDiagnostics.add("GDSP supported types: " + (advertised?.joinToString(",") ?: "no version response"))
            val specs = if (advertised == null) emptyList() else HistoryTypeSpecs.plan(advertised, s.features).filter { it.parser != null && it.code in setOf(1,2,5,18,19,37,38,46,56,58,72,73,76,78,86,87) }
            val store = HelioHistoryStore(repo, id, zone)
            val prefs = context.getSharedPreferences("trex-history-cursors-r5", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis() / 1000
            var failures = 0
            var count = 0
            for ((index, spec) in specs.withIndex()) {
                if (!transport.active) break
                say("Sync ${index+1}/${specs.size} · ${spec.type}")
                val key = addr.uppercase(java.util.Locale.ROOT) + "_cursor_" + spec.code
                var cursor = prefs.getLong(key, now - 7L * 86400).coerceIn(now-30L*86400, now)
                var previous: PreviousChunk? = null
                var rounds = 0
                while (rounds++ < 48 && transport.active) {
                    when (val chunk = client.fetch(spec.code, cursor, zone, previous)) {
                        GdspFetch.Empty -> break
                        is GdspFetch.Failed -> { failures++; TrexDiagnostics.add("GDSP type ${spec.code}: incomplete; status=${chunk.ack}"); break }
                        is GdspFetch.Chunk -> {
                            val parser = spec.parser ?: break
                            val parseContext = ParseContext(chunk.headerTime,
                                activityRecordSize = if (spec.code == 1) ActivityLayout.recordSize(chunk.payload, chunk.sizeField, s.features) else 4)
                            when (val parsed = parser.parse(chunk.payload, parseContext)) {
                                is ParseResult.Failure -> { failures++; TrexDiagnostics.add("GDSP type ${spec.code}: decode failed"); break }
                                is ParseResult.Success -> {
                                    store.accept(parsed.records)
                                    if (parsed.records.isNotEmpty()) HelioLab.markContact(context, addr)
                                    count += parsed.records.size
                                    if (spec.followedBy != null) {
                                        val detail = client.fetch(spec.followedBy.code, cursor, zone)
                                        if (detail is GdspFetch.Chunk) {
                                            val decoded = HistoryTypeSpecs.forCode(spec.followedBy.code)?.parser?.parse(detail.payload, ParseContext(detail.headerTime))
                                            if (decoded is ParseResult.Success) { store.accept(decoded.records); count += decoded.records.size }
                                            else { failures++; break }
                                        } else if (detail is GdspFetch.Failed) { failures++; break }
                                    }
                                    // Each cursor advances only after records were written; repeat a revised sleep day on next sync.
                                    val next = parsed.nextCursor
                                    if (next == null || next <= cursor || next > now+86400) { if (parsed.records.isNotEmpty()) failures++; break }
                                    val saved = if (spec.code == 72) (next-2*86400).coerceAtLeast(cursor) else next
                                    prefs.edit().putLong(key, saved.coerceAtMost(now)).apply()
                                    if (!spec.loops) break
                                    previous = PreviousChunk(cursor, chunk.headerTime)
                                    cursor = next
                                }
                            }
                        }
                    }
                }
                if (rounds > 48) failures++
            }
            store.refreshDays()
            val complete = version != null && specs.isNotEmpty() && failures == 0 && transport.active
            publishHistoryState(ready=true, syncing=false, completed=complete,
                error=if (complete) null else "T-Rex history incomplete")
            if (count > 0) {
                // Honor existing per-installation consent/token gates. Never copy credentials from production.
                CloudSleepSettings.schedule(context, immediate = true)
                CloudActivityScheduler.afterOffload(context)
            }
            HelioLab.historyStatus.value=if (specs.isEmpty()) "No supported history types" else "$count decoded records · $failures incomplete types"
            TrexDiagnostics.add("History pass: records=$count; incomplete types=$failures; complete=$complete")
            say(if (complete) "Authenticated · history synced" else "Authenticated · history incomplete")
        } finally {
            listeners.cancel()
            withContext(NonCancellable) { listeners.join() }
            ctrl.close(); data.close()
        }
    }
}

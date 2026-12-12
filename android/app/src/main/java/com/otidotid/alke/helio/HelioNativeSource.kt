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
    private val schedules = java.util.concurrent.ConcurrentHashMap<String, TrexSyncSchedule>()
    private fun clock() = android.os.SystemClock.elapsedRealtime()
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
        if (old?.isActive == true) TrexDiagnostics.add("Local restart requested")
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
                    say("Link failed · retry scheduled")
                } finally { connecting=false }
                val backoff = longArrayOf(5, 15, 30, 60, 120, 300)
                delay(backoff[minOf(attempt++, backoff.lastIndex)] * 1000L)
            }
        }
    }
    fun syncNow() { request.trySend(Unit); if (runner?.isActive != true) reconnect() }
    @Synchronized fun reconnect(force: Boolean = false) {
        if (runner?.isActive == true && (!force || connecting || HelioLab.liveState.value.connected)) return
        address?.let { startLink(it) }
    }
    @Synchronized override fun stop() { if (runner?.isActive == true) TrexDiagnostics.add("Local stop requested"); runner?.cancel(); say("Disconnected"); HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false, historyReady=false, backfilling=false, batteryPct=null) } }

    private fun publishHistoryState(ready: Boolean, syncing: Boolean, completed: Boolean = false, error: String? = null) {
        HelioLab.liveState.update { it.copy(historyReady=ready, backfilling=syncing,
            lastSyncAt=if(completed) System.currentTimeMillis()/1000 else it.lastSyncAt, lastSyncError=error) }
    }

    /** A role change waits for old Classic teardown before a new driver can publish state. */
    suspend fun stopAndAwait() {
        val old = synchronized(this) { runner.also { stop() } }
        old?.join()
    }

    /** R6 separates native live commands and history transactions on the verified Classic transport. */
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
        TrexDiagnostics.add("Selected device: type=${device.type}; bond=${device.bondState}; name matches=${TrexIdentity.acceptsName(device.name.orEmpty())}; bound key=${HelioLab.hasAddressBoundKey(context,addr)}")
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
            if (device.uuids.orEmpty().any { it.uuid == TrexRfcommCodec.service }) {
                TrexDiagnostics.add("Known SDP service cached; UUID socket will resolve service")
            } else probeTrexSdp(context, device, TrexRfcommCodec.service)
            transport.open(this) { status -> stage = status; say(status); TrexDiagnostics.add(status) }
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
            connecting = false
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
            val supportsHr = s.services.has(Endpoints.HEART_RATE) && s.services.has(Endpoints.OPEN_APP)
            val supportsHistory = transport.hasHistoryData() && (s.services.has(Endpoints.HISTORY) || transport.hasHistoryControl())
            val schedule = schedules.getOrPut(addr.uppercase(java.util.Locale.ROOT)) { TrexSyncSchedule() }
            val hrEnabled = java.util.concurrent.atomic.AtomicBoolean(false)
            val hrLock = Mutex()
            var lastHrArrival = 0L
            var lastHrTs = 0L
            val readings = java.util.concurrent.atomic.AtomicLong(0)
            if (supportsHr) {
                jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                    s.messagesFor(Endpoints.HEART_RATE).collect { packet ->
                        val bpm = LiveHeartRate.parsePush(packet) ?: return@collect
                        if (bpm !in 30..220 || !transport.active || !hrEnabled.get()) return@collect
                        hrLock.withLock {
                            if (!hrEnabled.get() || !transport.active) return@withLock
                            lastHrArrival = clock()
                            val received = readings.incrementAndGet()
                            HelioLab.markContact(context, addr)
                            HelioLab.hrStatus.value = "Zepp live HR · $received readings"
                            HelioLab.liveState.update { it.copy(heartRate=bpm,connected=true,streamingLiveHR=true) }
                            live(bpm,emptyList())
                            val now = System.currentTimeMillis()/1000
                            if (lastHrTs != now) {
                                try {
                                    repo.insert(StreamBatch(hr=listOf(HrRow(now,bpm))),id)
                                    lastHrTs = now
                                } catch (e: CancellationException) { throw e }
                                  catch (e: Exception) { TrexDiagnostics.add("Live HR storage: " + e.javaClass.simpleName) }
                            }
                        }
                    }
                }
            } else HelioLab.hrStatus.value = "Live HR endpoint not offered"

            suspend fun clearHr() {
                hrEnabled.set(false)
                hrLock.withLock {
                    lastHrArrival = 0L
                    HelioLab.liveState.update { it.clearedBiometrics().copy(streamingLiveHR=false) }
                }
            }
            // A failed close is not permission to start a competing GDSP operation.
            suspend fun pauseHr(): Boolean {
                clearHr()
                if (!supportsHr || !transport.active) return transport.active
                return try {
                    s.request(Endpoints.HEART_RATE, LiveHeartRate.UNSUBSCRIBE, 5000) { it.isNotEmpty() && it.u8(0)==4 }
                    val closed = s.request(Endpoints.OPEN_APP, LiveHeartRate.CLOSE, 5000) { it.isNotEmpty() && it.u8(0)==5 }
                    val ok = closed.size>=2 && closed.u8(1)==0
                    TrexDiagnostics.add("Live HR pause confirmed=$ok")
                    ok
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { TrexDiagnostics.add("Live HR pause failed: " + e.javaClass.simpleName); false }
            }
            suspend fun startHr(): Boolean {
                if (!supportsHr || !transport.active) return false
                return try {
                    val opened = s.request(Endpoints.OPEN_APP,LiveHeartRate.OPEN,15000) { it.isNotEmpty() && it.u8(0)==5 }
                    check(opened.size>=2 && opened.u8(1)==0) { "HR open refused" }
                    hrEnabled.set(true)
                    s.request(Endpoints.HEART_RATE,LiveHeartRate.SUBSCRIBE,5000) { it.isNotEmpty() && it.u8(0)==4 }
                    if (readings.get()==0L) HelioLab.hrStatus.value="Subscribed · awaiting live samples"
                    TrexDiagnostics.add("Live HR subscription accepted")
                    true
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) {
                    clearHr()
                    HelioLab.hrStatus.value="Live HR unavailable"
                    TrexDiagnostics.add("Live HR start failed: " + e.javaClass.simpleName)
                    false
                }
            }
            // Battery notifications are passive. Periodic GETs and HR keepalives are owned by the
            // same sequential worker as GDSP, never started in a competing job.
            suspend fun updateBattery(pct: Int) {
                if (pct !in 0..100 || !transport.active) return
                HelioLab.markContact(context,addr)
                HelioLab.liveState.update { it.copy(batteryPct=pct.toDouble()) }
                HelioLab.batteryStatus.value="$pct% received"
                battery(pct)
                try {
                    repo.insert(StreamBatch(battery=listOf(BatteryRow(System.currentTimeMillis()/1000,pct.toDouble(),null))),id)
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { TrexDiagnostics.add("Battery storage: " + e.javaClass.simpleName) }
            }
            if (s.services.has(Endpoints.BATTERY)) jobs += launch(start=CoroutineStart.UNDISPATCHED) {
                s.messagesFor(Endpoints.BATTERY).collect { packet -> BatteryInfo.parseChannel(packet)?.let { updateBattery(it.level) } }
            }
            publishHistoryState(ready=supportsHistory,syncing=false,
                error=if (supportsHistory) null else "History channel unavailable")
            if (!supportsHistory) HelioLab.historyStatus.value="History data channel not offered"
            jobs += launch {
                var hrRunning = false
                var hrMayBeOpen = false
                var hrNext = 0L
                var batteryNext = clock()+300000L
                var historyQuarantined = false
                try {
                    while (isActive && transport.active) {
                        if (request.tryReceive().isSuccess) schedule.manual(clock())
                        if (supportsHistory && !historyQuarantined && schedule.due(clock())) {
                            if (hrMayBeOpen) {
                                val paused = pauseHr()
                                hrRunning = false
                                hrMayBeOpen = !paused
                                if (!paused) {
                                    schedule.finish(clock(),false)
                                    HelioLab.historyStatus.value="Deferred · HR pause not confirmed"
                                    publishHistoryState(ready=true,syncing=false,error="HR pause not confirmed")
                                    delay(1000)
                                    continue
                                }
                            }
                            schedule.begin(clock())
                            publishHistoryState(ready=true,syncing=true)
                            HelioLab.hrStatus.value=if(supportsHr) "Paused during history sync" else "Live HR endpoint not offered"
                            HelioLab.historyStatus.value="Querying supported history"
                            TrexDiagnostics.add("History pass started · live HR inactive")
                            var complete = false
                            try {
                                val result = withTimeoutOrNull(480_000L) { history(transport,s,addr) }
                                complete = result == true
                                if (result == null) {
                                    historyQuarantined = true
                                    HelioLab.historyStatus.value="Incomplete · history timed out"
                                    TrexDiagnostics.add("GDSP timed out; history suspended for this session")
                                    publishHistoryState(ready=false,syncing=false,error="History pass timed out")
                                }
                            } catch (e: CancellationException) { throw e }
                              catch (e: Exception) {
                                historyQuarantined = true
                                HelioLab.historyStatus.value="Incomplete · history paused"
                                publishHistoryState(ready=false,syncing=false,error="History pass incomplete")
                                TrexDiagnostics.add("History exception: " + e.javaClass.simpleName)
                            } finally {
                                schedule.finish(clock(),complete)
                                request.tryReceive() // Coalesce requests arriving during the current pass.
                                if (HelioLab.liveState.value.backfilling) publishHistoryState(ready=transport.active,syncing=false,error="History interrupted")
                            }
                            if (!transport.active) break
                            hrNext=clock()
                        } else if (supportsHistory && !historyQuarantined && !hrRunning) {
                            HelioLab.historyStatus.value="Next sync in ${(schedule.remaining(clock())+999)/1000}s"
                        }
                        if (historyQuarantined) {
                            // An aborted GDSP transaction may still be active on the watch. Do not
                            // overlap it with HR commands or immediately reopen the socket.
                            say("Authenticated · history paused")
                            delay(schedule.remaining(clock()).coerceAtLeast(1000L))
                            if (transport.active) {
                                TrexDiagnostics.add("Controlled reconnect after history cooldown")
                                transport.close()
                            }
                            break
                        }
                        if (!transport.active) break
                        if (supportsHr && !hrRunning && clock()>=hrNext) {
                            hrMayBeOpen=true
                            hrRunning=startHr()
                            hrNext=clock()+if(hrRunning) LiveHeartRate.KEEP_ALIVE_MS else 30000L
                            if(!hrRunning && transport.active) hrMayBeOpen=!pauseHr()
                        } else if (hrRunning && clock()>=hrNext) {
                            try {
                                s.send(Endpoints.OPEN_APP,LiveHeartRate.KEEP_ALIVE)
                                hrNext=clock()+LiveHeartRate.KEEP_ALIVE_MS
                            } catch (e: CancellationException) { throw e }
                              catch (e: Exception) {
                                TrexDiagnostics.add("HR keepalive: " + e.javaClass.simpleName)
                                hrRunning=false
                                hrMayBeOpen=!pauseHr()
                                hrNext=clock()+30000L
                            }
                        }
                        hrLock.withLock {
                            if (lastHrArrival>0 && clock()-lastHrArrival>12000) {
                                lastHrArrival=0L
                                HelioLab.hrStatus.value="No recent live HR samples"
                                HelioLab.liveState.update { it.clearedBiometrics().copy(streamingLiveHR=false) }
                            }
                        }
                        if (clock()>=batteryNext && s.services.has(Endpoints.BATTERY) && transport.active) {
                            batteryNext=clock()+300000L
                            try {
                                val reply=s.request(Endpoints.BATTERY,BatteryInfo.GET,10000) { it.isNotEmpty() && it.u8(0)==4 }
                                BatteryInfo.parseChannel(reply)?.let { updateBattery(it.level) }
                            } catch (e: CancellationException) { throw e }
                              catch (e: Exception) { TrexDiagnostics.add("Battery refresh: " + e.javaClass.simpleName) }
                        }
                        delay(1000)
                    }
                } finally { hrEnabled.set(false) }
            }
            transport.ended.await()
            TrexDiagnostics.add("Disconnected: " + transport.endReason)
            say("Offline · reconnect scheduled")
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

    private suspend fun history(transport: TrexRfcommLink, s: ChannelSession, addr: String): Boolean = coroutineScope {
        val channel = s.services.has(Endpoints.HISTORY)
        val ctrl = Channel<GdspMessage>(128)
        val data = Channel<ByteArray>(256)
        val store = HelioHistoryStore(repo, id, zone)
        val prefs = context.getSharedPreferences("trex-history-cursors-r5", Context.MODE_PRIVATE)
        val checkpoints = linkedMapOf<String,Long>()
        var refreshed = false
        var storedAny = false
        fun commitCheckpoints() {
            if (checkpoints.isNotEmpty()) {
                val editor = prefs.edit()
                checkpoints.forEach { (key,value) -> editor.putLong(key,value) }
                check(editor.commit()) { "History checkpoint commit failed" }
            }
        }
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
            val now = System.currentTimeMillis() / 1000
            var failures = 0
            var count = 0
            for ((index, spec) in specs.withIndex()) {
                if (!transport.active) break
                say("Sync ${index+1}/${specs.size} · ${spec.type}")
                TrexDiagnostics.add("GDSP type ${spec.code} started (${index+1}/${specs.size})")
                val beforeCount = count
                val beforeFailures = failures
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
                                    if (parsed.records.isNotEmpty()) storedAny = true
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
                                    checkpoints[key] = saved.coerceAtMost(now)
                                    if (!spec.loops) break
                                    previous = PreviousChunk(cursor, chunk.headerTime)
                                    cursor = next
                                }
                            }
                        }
                    }
                }
                if (rounds > 48) failures++
                TrexDiagnostics.add("GDSP type ${spec.code} ended: decoded=${count-beforeCount}; incomplete=${failures>beforeFailures}")
            }
            HelioLab.historyStatus.value="Processing stored health data"
            say("Processing stored health data")
            store.refreshDays()
            commitCheckpoints()
            refreshed = true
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
            complete
        } finally {
            listeners.cancel()
            withContext(NonCancellable) {
                listeners.join()
                ctrl.close(); data.close()
                // Only checkpoint stored data after the existing daily materialization succeeds.
                if (!refreshed && storedAny) {
                    try {
                        val recovered = withTimeoutOrNull(20000L) { store.refreshDays(); commitCheckpoints(); true }
                        TrexDiagnostics.add("Interrupted pass materialized=" + (recovered==true))
                    } catch (e: Exception) { TrexDiagnostics.add("Interrupted pass materialization: " + e.javaClass.simpleName) }
                }
            }
        }
    }
}

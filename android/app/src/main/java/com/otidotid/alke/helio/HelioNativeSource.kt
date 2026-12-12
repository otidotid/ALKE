package com.otidotid.alke.helio

import android.content.Context
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.ai.CloudActivityScheduler
import com.otidotid.alke.ai.CloudSleepSettings
import com.otidotid.alke.ble.LiveHrSource
import com.otidotid.alke.ble.StandardHeartRate
import com.otidotid.alke.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.openstrap.app.ble.GattClient
import org.openstrap.app.ble.GattStrapLink
import org.openstrap.app.ble.StrapUuids
import org.openstrap.protocol.ChannelSession
import org.openstrap.protocol.history.*
import org.openstrap.protocol.services.BatteryInfo
import org.openstrap.protocol.services.DeviceFeatures
import org.openstrap.protocol.services.Endpoints
import org.openstrap.protocol.services.LiveHeartRate
import org.openstrap.protocol.services.ConnectCodec
import org.openstrap.protocol.u8
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.UUID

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
    private val alke get() = context.applicationContext as? AlkeApplication
    private val request = Channel<Unit>(Channel.CONFLATED)
    private var runner: Job? = null
    @Volatile private var address: String? = null
    @Volatile private var connecting = false
    @Volatile private var runningLiveOnly = true
    @Volatile private var runningKeyRevision = -1L
    private val zone = ZoneId.systemDefault()
    private val controlUuid = UUID.fromString("00000004-0000-3512-2118-0009af100700")
    private val dataUuid = UUID.fromString("00000005-0000-3512-2118-0009af100700")
    private val batteryService = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val batteryChar = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    private fun say(s: String) { HelioLab.status.value = s; log( "T-Rex: " + s) }
    override fun scan() { say("Select the T-Rex Ultra 2 in Add Device") }
    @Synchronized override fun connect(address: String) {
        // SourceCoordinator and foreground-service entry points may both start the same source.
        // Do not cancel a GATT handshake already running for the selected address.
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
                try { TrexDiagnostics.add("Connection attempt " + HelioLab.attemptCount.value); connectedClassic(address, liveOnly); attempt = 0 }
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

    /** A role change waits for old GATT teardown before a new driver can publish state. */
    suspend fun stopAndAwait() {
        val old = synchronized(this) { runner.also { stop() } }
        old?.join()
    }

    /** R3 deliberately gates health sync until Classic authentication and battery are proven on-device. */
    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun connectedClassic(addr: String, diagnosticOnly: Boolean) = coroutineScope {
        HelioLab.authStatus.value = "Not attempted"
        HelioLab.hrStatus.value = "R4 · live HR not enabled"
        HelioLab.batteryStatus.value = "Not read"
        HelioLab.historyStatus.value = "R4 · health history not enabled"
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
            transport.ended.await()
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) throw e
            if (stage == "Zepp authentication") HelioLab.authStatus.value = "Failed: " + e.javaClass.simpleName
            HelioLab.linkFailure.value = stage + ": " + e.javaClass.simpleName
            // Do not include protocol exception payloads in diagnostics.
            val detail = if (stage.endsWith("· connecting")) TrexDiagnostics.socketError(e) else e.javaClass.simpleName
            throw IllegalStateException(stage + " failed: " + detail)
        } finally {
            session?.stop()
            transport.close()
            connecting = false
            HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false,historyReady=false,backfilling=false,batteryPct=null) }
        }
    }

    private suspend fun connected(addr: String, liveOnly: Boolean) = coroutineScope {
        val gatt = GattClient(context, addr) { message ->
            if(message.startsWith("GATT callback") || message.startsWith("GATT link") || message.startsWith("GATT discovery")) say(message)
        }
        var session: ChannelSession? = null
        val jobs = mutableListOf<Job>()
        val hrLock = kotlinx.coroutines.sync.Mutex()
        var lastHrTs = 0L
        var lastHrArrival = 0L
        var lastChannelHr = 0L
        var received = 0L
        suspend fun acceptHr(bpm: Int, rr: List<Int> = emptyList(), channel: Boolean = false) = hrLock.withLock {
            if (bpm !in 30..220) return@withLock
            val arrival = android.os.SystemClock.elapsedRealtime()
            if (!channel && lastChannelHr > 0 && arrival-lastChannelHr < 5000) return@withLock
            if (channel) lastChannelHr=arrival
            lastHrArrival=arrival
            received++
            HelioLab.markContact(context, addr)
            HelioLab.hrStatus.value = (if(channel) "Zepp channel" else "Standard BLE") + " · $received readings"
            HelioLab.liveState.update { state ->
                val next = if (rr.isNotEmpty()) state.withRRIntervals(rr) else state
                next.copy(heartRate=bpm, connected=true, streamingLiveHR=true)
            }
            live(bpm,rr)
            val now=System.currentTimeMillis()/1000
            if(now!=lastHrTs) {
                lastHrTs=now
                repo.insert(StreamBatch(hr=listOf(HrRow(now,bpm)),rr=rr.map { RrRow(now,it) }),id)
            } else if(rr.isNotEmpty()) repo.insert(StreamBatch(rr=rr.map { RrRow(now,it) }),id)
        }
        suspend fun publishBattery(pct: Int) {
            if (pct in 0..100) {
                HelioLab.markContact(context, addr)
                HelioLab.liveState.update { it.copy(batteryPct=pct.toDouble()) }
                battery(pct)
                HelioLab.batteryStatus.value="$pct% received"
                repo.insert(StreamBatch(battery=listOf(BatteryRow(System.currentTimeMillis()/1000,pct.toDouble(),null))),id)
            }
        }
        // Do not leave an unauthenticated full-sync link parked forever. A standard
        // HR broadcast may still work; give it a bounded grace period before retrying.
        suspend fun awaitFallback(reason: String) {
            say(reason)
            val disconnected = withTimeoutOrNull(60_000L) { gatt.connected.first { !it } }
            if (disconnected == null) throw IllegalStateException("Full sync unavailable; retry authentication")
        }
        try {
            HelioLab.authStatus.value="Not attempted"
            HelioLab.hrStatus.value="Waiting for samples"
            HelioLab.batteryStatus.value="Not read"
            HelioLab.historyStatus.value="Waiting for authentication"
            connecting=true
            say("Connecting · attempt " + HelioLab.attemptCount.value)
            if(android.os.Build.VERSION.SDK_INT>=31 && androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.BLUETOOTH_CONNECT)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Nearby devices permission is required")
            }
            say("Connecting using original Unstrap GATT · " + addr.takeLast(5))
            withTimeout(30_000L) { gatt.connect() }
            connecting=false
            HelioLab.linkFailure.value="None"
            say("BLE connected · services discovered")
            HelioLab.liveState.update { it.copy(connected=true) }
            repo.upsertDevice(id,addr,"Amazfit T-Rex Ultra 2")
            jobs += launch { while(isActive) {
                delay(2000)
                hrLock.withLock {
                    if(lastHrArrival>0 && android.os.SystemClock.elapsedRealtime()-lastHrArrival>12000) {
                        lastHrArrival=0
                        HelioLab.hrStatus.value="No recent HR samples"
                        HelioLab.liveState.update { it.clearedBiometrics() }
                    }
                }
            } }
            // The broadcast route that worked in Phase 1 stays available without a vendor key.
            jobs += launch(start=CoroutineStart.UNDISPATCHED) {
                gatt.notifications.filter { it.characteristic==StrapUuids.HR_MEASUREMENT }.collect { n ->
                    if(LiveHeartRate.measurementOffBody(n.value)) return@collect
                    val hr=StandardHeartRate.parse(n.value) ?: return@collect
                    acceptHr(hr.hr,hr.rr.filter { it in 250..2000 })
                }
            }
            if(gatt.hasCharacteristic(StrapUuids.HEART_RATE_SERVICE,StrapUuids.HR_MEASUREMENT)) {
                runCatching { gatt.enableNotifications(StrapUuids.HEART_RATE_SERVICE,StrapUuids.HR_MEASUREMENT) }
                    .onSuccess { HelioLab.hrStatus.value="Standard HR subscribed · awaiting samples" }
                    .onFailure { HelioLab.hrStatus.value="Standard HR subscription failed" }
            } else HelioLab.hrStatus.value="Standard HR service absent"
            if(gatt.hasCharacteristic(batteryService,batteryChar)) {
                runCatching { gatt.read(batteryService,batteryChar).firstOrNull()?.toInt()?.and(255) }
                    .getOrNull()?.let { publishBattery(it) }
            }
            if (liveOnly) {
                HelioLab.authStatus.value="Live HR mode · no Zepp authentication"
                HelioLab.historyStatus.value="Full sync not selected"
                say("Standard BLE mode · waiting for heart-rate samples")
                gatt.connected.first { !it }
                return@coroutineScope
            }
            val auth=try { HelioLab.key(context, addr) } catch(e:Exception) {
                if (!currentCoroutineContext().isActive) throw e
                HelioLab.authStatus.value="Secure key unavailable · live HR only"
                HelioLab.historyStatus.value="Authentication key storage unavailable"
                awaitFallback("Secure key unavailable · standard HR fallback")
                return@coroutineScope
            }
            if(auth==null) {
                HelioLab.authStatus.value="Key missing · live HR only"
                HelioLab.historyStatus.value="Authentication required"
                awaitFallback("Key missing · standard HR fallback")
                return@coroutineScope
            }
            // Match the pinned reference: negotiate channel at its default payload size.
            val link=GattStrapLink(gatt)
            val s=ChannelSession(link) { message ->
                if(message.startsWith("channel v")) HelioLab.authStatus.value="Channel negotiated"
                if(message.startsWith("services:")) HelioLab.authStatus.value="Services discovered · authenticating"
            }
            HelioLab.authStatus.value="Opening Zepp channel"
            try {
                link.enableChannelNotifications()
                session=s
                s.start(this)
                delay(150)
                withTimeout(30_000L) { s.handshake(auth) }
            } catch(e:Exception) {
                if(!currentCoroutineContext().isActive) throw e
                HelioLab.authStatus.value="Failed: "+e.javaClass.simpleName
                HelioLab.historyStatus.value="Blocked by authentication"
                s.stop(); session=null
                awaitFallback("Zepp auth failed · standard HR fallback")
                return@coroutineScope
            } finally { auth.fill(0) }
            HelioLab.authStatus.value="Authenticated"
            HelioLab.markContact(context, addr)
            say("Authenticated · ready for history")
            publishHistoryState(ready=true,syncing=false)
            if(s.services.has(Endpoints.CONNECT)) {
                runCatching { s.request(Endpoints.CONNECT,ConnectCodec.MTU_QUERY,5000) { it.size>=3 && it.u8(0)==2 } }
                    .getOrNull()?.let { p -> val n=p.u8(1) or (p.u8(2) shl 8); if(n+3 in 23..247) link.payloadMtu=n }
            }
            // The Zepp channel is authoritative for battery; version query and retry mirror reference.
            if(s.services.has(Endpoints.BATTERY)) {
                runCatching { s.request(Endpoints.BATTERY,BatteryInfo.VERSION,5000) { it.isNotEmpty() && it.u8(0)==BatteryInfo.VERSION_REPLY } }
                jobs += launch { s.messagesFor(Endpoints.BATTERY).collect { p -> BatteryInfo.parseChannel(p)?.let { publishBattery(it.level) } } }
            }
            suspend fun readBattery(): BatteryInfo? = runCatching {
                if(s.services.has(Endpoints.BATTERY)) BatteryInfo.parseChannel(s.request(Endpoints.BATTERY,BatteryInfo.GET,5000) { it.isNotEmpty() && it.u8(0)==4 })
                else if(gatt.hasCharacteristic(StrapUuids.MAIN_SERVICE,StrapUuids.BATTERY)) BatteryInfo.parse(gatt.read(StrapUuids.MAIN_SERVICE,StrapUuids.BATTERY))
                else null
            }.getOrNull()
            val batt=readBattery() ?: run { delay(2000); readBattery() }
            if(batt!=null) publishBattery(batt.level)
            else if(HelioLab.batteryStatus.value=="Not read") HelioLab.batteryStatus.value="No valid battery response"
            // Start the authenticated live stream, not merely a GATT notification subscription.
            if(s.services.has(Endpoints.HEART_RATE) && s.services.has(Endpoints.OPEN_APP)) {
                jobs += launch(start=CoroutineStart.UNDISPATCHED) {
                    s.messagesFor(Endpoints.HEART_RATE).collect { p -> LiveHeartRate.parsePush(p)?.let { acceptHr(it,channel=true) } }
                }
                jobs += launch {
                    while(isActive && gatt.connected.value) {
                        try {
                            val opened=s.request(Endpoints.OPEN_APP,LiveHeartRate.OPEN,15000) { it.isNotEmpty() && it.u8(0)==5 }
                            check(opened.size>=2 && opened.u8(1)==0) { "HR open refused" }
                            s.request(Endpoints.HEART_RATE,LiveHeartRate.SUBSCRIBE,5000) { it.isNotEmpty() && it.u8(0)==4 }
                            if(received==0L) HelioLab.hrStatus.value="Zepp HR subscribed · awaiting samples"
                            while(isActive && gatt.connected.value) { delay(LiveHeartRate.KEEP_ALIVE_MS); s.send(Endpoints.OPEN_APP,LiveHeartRate.KEEP_ALIVE) }
                        } catch(e:Exception) {
                            if(!currentCoroutineContext().isActive) throw e
                            HelioLab.hrStatus.value="Zepp HR start/keep-alive failed: "+e.javaClass.simpleName
                            delay(15000)
                        }
                    }
                }
            } else if(gatt.hasCharacteristic(StrapUuids.HEART_RATE_SERVICE,StrapUuids.HR_CONTROL)) {
                jobs += launch {
                    while(isActive && gatt.connected.value) {
                        try {
                            gatt.write(StrapUuids.HEART_RATE_SERVICE,StrapUuids.HR_CONTROL,LiveHeartRate.LEGACY_START,withResponse=true)
                            while(isActive && gatt.connected.value) { delay(LiveHeartRate.KEEP_ALIVE_MS); gatt.write(StrapUuids.HEART_RATE_SERVICE,StrapUuids.HR_CONTROL,LiveHeartRate.LEGACY_KEEP_ALIVE,withResponse=true) }
                        } catch(e:Exception) {
                            if(!currentCoroutineContext().isActive) throw e
                            HelioLab.hrStatus.value="Legacy HR start failed: "+e.javaClass.simpleName
                            delay(15000)
                        }
                    }
                }
            }
            else if (received == 0L) HelioLab.hrStatus.value="No supported active HR endpoint · waiting for broadcast"
            if(s.services.has(DeviceFeatures.ENDPOINT)) {
                s.features=runCatching { DeviceFeatures.parseMessage(s.request(DeviceFeatures.ENDPOINT,DeviceFeatures.request,5000) { it.isNotEmpty() && it.u8(0)==DeviceFeatures.REPLY }) }.getOrNull()
            }
            while(isActive && gatt.connected.value) {
                try {
                    HelioLab.historyStatus.value="Syncing"
                    publishHistoryState(ready=true,syncing=true)
                    history(gatt,s,addr)
                } catch(e:Exception) {
                    if(!currentCoroutineContext().isActive) throw e
                    HelioLab.historyStatus.value="Incomplete: "+e.javaClass.simpleName
                    publishHistoryState(ready=true,syncing=false,error="T-Rex history incomplete")
                }
                if(!gatt.connected.value) break
                withTimeoutOrNull(300_000L) { request.receive() }
            }
        } finally {
            jobs.forEach { it.cancel() }
            session?.stop()
            withContext(NonCancellable + Dispatchers.Main.immediate) { gatt.close() }
            connecting=false
            HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false, historyReady=false, backfilling=false, batteryPct=null) }
            if (HelioLab.hrStatus.value.contains("readings")) HelioLab.hrStatus.value="Disconnected · no live HR"
        }
    }

    private suspend fun history(gatt: GattClient, s: ChannelSession, addr: String) = coroutineScope {
        val channel = s.services.has(Endpoints.HISTORY)
        val ctrl = Channel<GdspMessage>(Channel.UNLIMITED)
        val data = Channel<ByteArray>(Channel.UNLIMITED)
        val listeners = launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                gatt.notifications.filter { it.characteristic == dataUuid }.collect { data.send(it.value) }
            }
            if (channel) launch(start = CoroutineStart.UNDISPATCHED) {
                s.messagesFor(Endpoints.HISTORY).collect { ctrl.send(FetchCodec.parse(it)) }
            } else launch(start = CoroutineStart.UNDISPATCHED) {
                gatt.notifications.filter { it.characteristic == controlUuid }.collect { ctrl.send(FetchCodec.parse(it.value)) }
            }
        }
        try {
            gatt.enableNotifications(StrapUuids.MAIN_SERVICE, dataUuid)
            if (!channel) gatt.enableNotifications(StrapUuids.MAIN_SERVICE, controlUuid)
            val client = GdspClient({ msg ->
                if (channel) s.send(Endpoints.HISTORY, msg) else gatt.write(StrapUuids.MAIN_SERVICE, controlUuid, msg, withResponse = true)
            }, ctrl, data)
            val version = client.queryVersion()
            val advertised = version?.supportedTypes()
            val specs = if (advertised == null) emptyList() else HistoryTypeSpecs.plan(advertised, s.features).filter { it.parser != null && it.code in setOf(1,2,5,18,19,37,38,46,56,58,72,73,76,78,86,87) }
            val store = HelioHistoryStore(repo, id, zone)
            val prefs = context.getSharedPreferences("helio-history-cursors", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis() / 1000
            var failures = 0
            var count = 0
            for ((index, spec) in specs.withIndex()) {
                if (!gatt.connected.value) break
                say("Sync ${index+1}/${specs.size} · ${spec.type}")
                val key = "cursor_" + spec.code
                var cursor = prefs.getLong(key, now - 7L * 86400).coerceIn(now-30L*86400, now)
                var previous: PreviousChunk? = null
                var rounds = 0
                while (rounds++ < 48 && gatt.connected.value) {
                    when (val chunk = client.fetch(spec.code, cursor, zone, previous)) {
                        GdspFetch.Empty -> break
                        is GdspFetch.Failed -> { failures++; log("T-Rex history type ${spec.code}: refused/incomplete"); break }
                        is GdspFetch.Chunk -> {
                            val parser = spec.parser ?: break
                            val parseContext = ParseContext(chunk.headerTime,
                                activityRecordSize = if (spec.code == 1) ActivityLayout.recordSize(chunk.payload, chunk.sizeField, s.features) else 4)
                            when (val parsed = parser.parse(chunk.payload, parseContext)) {
                                is ParseResult.Failure -> { failures++; log("T-Rex history type ${spec.code}: decode failed"); break }
                                is ParseResult.Success -> {
                                    store.accept(parsed.records)
                                    if (parsed.records.isNotEmpty()) HelioLab.markContact(context, addr)
                                    count += parsed.records.size
                                    if (spec.followedBy != null) {
                                        val detail = client.fetch(spec.followedBy.code, cursor, zone)
                                        if (detail is GdspFetch.Chunk) {
                                            val decoded = HistoryTypeSpecs.forCode(spec.followedBy.code)?.parser?.parse(detail.payload, ParseContext(detail.headerTime))
                                            if (decoded is ParseResult.Success) store.accept(decoded.records)
                                        } else if (detail is GdspFetch.Failed) failures++
                                    }
                                    // Each cursor advances only after records were written; repeat a revised sleep day on next sync.
                                    val next = parsed.nextCursor
                                    if (next == null || next <= cursor || next > now+86400) break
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
            val complete = specs.isNotEmpty() && failures == 0 && gatt.connected.value
            publishHistoryState(ready=true, syncing=false, completed=complete,
                error=if (complete) null else "T-Rex history incomplete")
            if (count > 0) {
                // Honor existing per-installation consent/token gates. Never copy credentials from production.
                CloudSleepSettings.schedule(context, immediate = true)
                CloudActivityScheduler.afterOffload(context)
            }
            HelioLab.historyStatus.value=if (specs.isEmpty()) "No supported history types" else "$count records · $failures incomplete types"
            say("Authenticated · history pass finished")
        } finally {
            listeners.cancel()
            ctrl.close(); data.close()
        }
    }
}

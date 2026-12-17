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
    private fun say(s: String) { HelioLab.status.value = s; log("Helio: " + s) }
    override fun scan() { say("Select the Helio Strap in Add Device") }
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
            var attempt = 0
            while (isActive) {
                HelioLab.attemptCount.value++
                try { connected(address, liveOnly); attempt = 0 }
                catch (e: Exception) {
                    if (!currentCoroutineContext().isActive) throw e
                    val message = e.message.orEmpty().replace(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"),"[address]").take(160)
                    HelioLab.linkFailure.value = e.javaClass.simpleName + if(message.isBlank()) "" else ": $message"
                    say("Link failed · retrying")
                } finally { connecting=false }
                val backoff = longArrayOf(5, 15, 30, 60, 120, 300)
                delay(backoff[minOf(attempt++, backoff.lastIndex)] * 1000L)
            }
        }
    }
    fun syncNow() { request.trySend(Unit); if (runner?.isActive != true) reconnect() }
    @Synchronized fun reconnect() {
        if(runner?.isActive==true) return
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
            if (!channel && lastChannelHr > 0 && arrival-lastChannelHr < 5000) {
                // Suppress duplicate bpm, not actual measured standard BLE beat intervals.
                // The authenticated push currently contains bpm only.
                if (rr.isNotEmpty()) {
                    HelioLab.liveState.update { it.withRRIntervals(rr) }
                    repo.insert(StreamBatch(rr=rr.map { RrRow(System.currentTimeMillis()/1000,it) }),id)
                }
                return@withLock
            }
            if (channel) lastChannelHr=arrival
            lastHrArrival=arrival
            received++
            HelioLab.hrStatus.value = (if(channel) "Zepp channel" else "Standard BLE") + " · $received readings"
            HelioLab.liveState.update { state ->
                val next = if (rr.isNotEmpty()) state.withRRIntervals(rr) else state
                next.copy(heartRate=bpm, heartRateAtElapsedMs=arrival, connected=true, streamingLiveHR=true)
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
                HelioLab.liveState.update { it.copy(batteryPct=pct.toDouble()) }
                battery(pct)
                HelioLab.batteryStatus.value="$pct% received"
                repo.insert(StreamBatch(battery=listOf(BatteryRow(System.currentTimeMillis()/1000,pct.toDouble(),null))),id)
            }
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
            gatt.connect()
            StrapHaptics.contact(false)
            connecting=false
            HelioLab.linkFailure.value="None"
            say("BLE connected · services discovered")
            HelioLab.liveState.update { it.copy(connected=true) }
            repo.upsertDevice(id,addr,"Helio Strap")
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
                    if (LiveHeartRate.measurementOffBody(n.value)) {
                        StrapHaptics.contact(true)
                        return@collect
                    }
                    val hr=StandardHeartRate.parse(n.value) ?: return@collect
                    StrapHaptics.contact(false)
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
                say("Secure key unavailable · standard HR fallback")
                gatt.connected.first { !it }
                return@coroutineScope
            }
            if(auth==null) {
                HelioLab.authStatus.value="Key missing · live HR only"
                HelioLab.historyStatus.value="Authentication required"
                gatt.connected.first { !it }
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
                s.handshake(auth)
            } catch(e:Exception) {
                if(!currentCoroutineContext().isActive) throw e
                HelioLab.authStatus.value="Failed: "+e.javaClass.simpleName
                HelioLab.historyStatus.value="Blocked by authentication"
                say("Zepp auth failed · standard HR fallback")
                s.stop(); session=null
                gatt.connected.first { !it }
                return@coroutineScope
            } finally { auth.fill(0) }
            HelioLab.authStatus.value="Authenticated"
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
            if(s.services.has(Endpoints.HEART_RATE)) {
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
            if(s.services.has(DeviceFeatures.ENDPOINT)) {
                s.features=runCatching { DeviceFeatures.parseMessage(s.request(DeviceFeatures.ENDPOINT,DeviceFeatures.request,5000) { it.isNotEmpty() && it.u8(0)==DeviceFeatures.REPLY }) }.getOrNull()
            }
            StrapHaptics.attach(s, this)
            while(isActive && gatt.connected.value) {
                try {
                    HelioLab.historyStatus.value="Syncing"
                    publishHistoryState(ready=true,syncing=true)
                    history(gatt,s)
                } catch(e:Exception) {
                    if(!currentCoroutineContext().isActive) throw e
                    HelioLab.historyStatus.value="Incomplete: "+e.javaClass.simpleName
                    publishHistoryState(ready=true,syncing=false,error="Helio history incomplete")
                }
                if(!gatt.connected.value) break
                withTimeoutOrNull(300_000L) { request.receive() }
            }
        } finally {
            StrapHaptics.detach(session)
            jobs.forEach { it.cancel() }
            session?.stop()
            withContext(NonCancellable + Dispatchers.Main.immediate) { gatt.close() }
            connecting=false
            HelioLab.liveState.update { it.clearedBiometrics().copy(connected=false, historyReady=false, backfilling=false, batteryPct=null) }
            HelioLab.hrStatus.value="Disconnected · no live HR"
            HelioLab.batteryStatus.value="Disconnected"
        }
    }

    private suspend fun history(gatt: GattClient, s: ChannelSession) = coroutineScope {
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
            // Optional breathing evidence: only request explicitly advertised types
            // that also pass the pinned upstream feature gates.
            val optionalEvidence = setOf(13,39,43,57,59,61,66,70,74,88)
            val specs = HistoryTypeSpecs.plan(advertised, s.features).filter {
                it.parser != null && (it.code in setOf(1,2,5,18,19,37,38,46,56,58,72,73,76,78,86,87) ||
                    (it.code in optionalEvidence && advertised?.contains(it.code) == true))
            }
            val store = HelioHistoryStore(repo, id, zone)
            val prefs = context.getSharedPreferences("helio-history-cursors", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis() / 1000
            var failures = 0
            var optionalFailures = 0
            var count = 0
            for ((index, spec) in specs.withIndex()) {
                if (!gatt.connected.value) break
                say("Sync ${index+1}/${specs.size} · ${spec.type}")
                val key = "cursor_" + spec.code
                val optional = spec.code in optionalEvidence
                // Evidence capture is limited to recent sleep data; never trigger a historical bulk fetch.
                val earliest = now - (if (optional) 2L else 30L) * 86400
                var cursor = prefs.getLong(key, now - (if (optional) 2L else 7L) * 86400).coerceIn(earliest, now)
                var previous: PreviousChunk? = null
                var rounds = 0
                while (rounds++ < 48 && gatt.connected.value) {
                    when (val chunk = client.fetch(spec.code, cursor, zone, previous)) {
                        GdspFetch.Empty -> break
                        is GdspFetch.Failed -> { if (optional) optionalFailures++ else failures++; log("Helio history type ${spec.code}: refused/incomplete"); break }
                        is GdspFetch.Chunk -> {
                            val parser = spec.parser ?: break
                            val context = ParseContext(chunk.headerTime,
                                activityRecordSize = if (spec.code == 1) ActivityLayout.recordSize(chunk.payload, chunk.sizeField, s.features) else 4)
                            when (val parsed = parser.parse(chunk.payload, context)) {
                                is ParseResult.Failure -> { if (optional) optionalFailures++ else failures++; log("Helio history type ${spec.code}: decode failed"); break }
                                is ParseResult.Success -> {
                                    store.accept(parsed.records, spec.code)
                                    if (!optional) count += parsed.records.size
                                    if (spec.followedBy != null) {
                                        val detail = client.fetch(spec.followedBy.code, cursor, zone)
                                        if (detail is GdspFetch.Chunk) {
                                            val decoded = HistoryTypeSpecs.forCode(spec.followedBy.code)?.parser?.parse(detail.payload, ParseContext(detail.headerTime))
                                            if (decoded is ParseResult.Success) store.accept(decoded.records, spec.followedBy.code)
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
                if (rounds > 48) { if (optional) optionalFailures++ else failures++ }
            }
            store.refreshDays()
            val complete = specs.any { it.code !in optionalEvidence } && failures == 0 && gatt.connected.value
            publishHistoryState(ready=true, syncing=false, completed=complete,
                error=if (complete) null else "Helio history incomplete")
            if (count > 0) {
                // Honor existing per-installation consent/token gates. Never copy credentials from production.
                CloudSleepSettings.schedule(context, immediate = true)
                CloudActivityScheduler.afterOffload(context)
            }
            HelioLab.historyStatus.value=if (specs.isEmpty()) "No supported history types" else "$count records · $failures incomplete types" + (if (optionalFailures > 0) " · $optionalFailures optional evidence types unavailable" else "")
            say("Authenticated · history pass finished")
        } finally {
            listeners.cancel()
            ctrl.close(); data.close()
        }
    }
}

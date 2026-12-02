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
    private var address: String? = null
    private val zone = ZoneId.systemDefault()
    private val controlUuid = UUID.fromString("00000004-0000-3512-2118-0009af100700")
    private val dataUuid = UUID.fromString("00000005-0000-3512-2118-0009af100700")
    private val batteryService = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val batteryChar = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    private fun say(s: String) { HelioLab.status.value = s; log("Helio: " + s) }
    override fun scan() { say("Select the Helio Strap in Add Device") }
    @Synchronized override fun connect(address: String) {
        this.address = address
        val old = runner
        old?.cancel()
        runner = scope.launch {
            old?.join()
            while (isActive) {
                try { connected(address) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { say("Link interrupted: " + e.javaClass.simpleName) }
                delay(15_000)
            }
        }
    }
    fun syncNow() { request.trySend(Unit); if (runner?.isActive != true) reconnect() }
    fun reconnect() { address?.let { connect(it) } }
    @Synchronized override fun stop() { runner?.cancel(); say("Disconnected"); alke?.ble?.clearHelioLink() }

    private suspend fun connected(addr: String) = coroutineScope {
        val gatt = GattClient(context, addr) { /* Never log key or raw packet payload. */ }
        var session: ChannelSession? = null
        var lastHrTs = 0L
        var hrCollector: Job? = null
        try {
            say("Connecting")
            gatt.connect()
            say("BLE connected")
            repo.upsertDevice(id, addr, "Helio Strap")
            hrCollector = launch(start = CoroutineStart.UNDISPATCHED) {
                gatt.notifications.filter { it.characteristic == StrapUuids.HR_MEASUREMENT }.collect { n ->
                    val flags = n.value.firstOrNull()?.toInt()?.and(255) ?: return@collect
                    if (flags and 6 == 4) return@collect
                    val hr = StandardHeartRate.parse(n.value) ?: return@collect
                    if (hr.hr !in 30..220) return@collect
                    val now = System.currentTimeMillis() / 1000
                    val rr = hr.rr.filter { it in 250..2000 }
                    live(hr.hr, rr)
                    if (now != lastHrTs) {
                        lastHrTs = now
                        repo.insert(StreamBatch(hr = listOf(HrRow(now, hr.hr)), rr = rr.map { RrRow(now, it) }), id)
                    } else if (rr.isNotEmpty()) repo.insert(StreamBatch(rr = rr.map { RrRow(now, it) }), id)
                }
            }
            if (gatt.hasCharacteristic(StrapUuids.HEART_RATE_SERVICE, StrapUuids.HR_MEASUREMENT)) {
                runCatching { gatt.enableNotifications(StrapUuids.HEART_RATE_SERVICE, StrapUuids.HR_MEASUREMENT) }
                    .onFailure { say("HR subscription failed; check Heart Rate Push") }
            }
            suspend fun publishBattery(pct: Int) {
                if (pct in 0..100) {
                    battery(pct)
                    repo.insert(StreamBatch(battery = listOf(BatteryRow(System.currentTimeMillis()/1000, pct.toDouble(), null))), id)
                }
            }
            if (gatt.hasCharacteristic(batteryService, batteryChar)) {
                runCatching { gatt.read(batteryService, batteryChar).firstOrNull()?.toInt()?.and(255) }
                    .getOrNull()?.let { publishBattery(it) }
            }
            val auth = HelioLab.key(context)
            if (auth == null) {
                say("Live HR only · add Zepp key for sleep/history")
                gatt.connected.first { !it }
                return@coroutineScope
            }
            val link = GattStrapLink(gatt)
            val mtu = runCatching { gatt.requestMtu(247) }.getOrDefault(23)
            link.payloadMtu = (mtu - 3).coerceAtLeast(20)
            link.enableChannelNotifications()
            val s = ChannelSession(link) { /* protocol logging may contain sensitive bytes; omit */ }
            session = s
            s.start(this)
            try { s.handshake(auth) } finally { auth.fill(0) }
            say("Authenticated · ready for history")
            alke?.ble?.publishHelioHistoryState(ready=true, syncing=false)
            if (s.services.has(DeviceFeatures.ENDPOINT)) {
                s.features = runCatching {
                    DeviceFeatures.parseMessage(s.request(DeviceFeatures.ENDPOINT, DeviceFeatures.request, 5000) {
                        it.firstOrNull()?.toInt() == DeviceFeatures.REPLY
                    })
                }.getOrNull()
            }
            if (s.services.has(Endpoints.BATTERY)) {
                runCatching {
                    BatteryInfo.parseChannel(s.request(Endpoints.BATTERY, BatteryInfo.GET) {
                        it.firstOrNull()?.toInt() == 4
                    })
                }.getOrNull()?.let { publishBattery(it.level) }
            } else if (gatt.hasCharacteristic(StrapUuids.MAIN_SERVICE, StrapUuids.BATTERY)) {
                runCatching { BatteryInfo.parse(gatt.read(StrapUuids.MAIN_SERVICE, StrapUuids.BATTERY)) }
                    .getOrNull()?.let { publishBattery(it.level) }
            }
            while (isActive && gatt.connected.value) {
                try {
                    alke?.ble?.publishHelioHistoryState(ready=true, syncing=true)
                    history(gatt, s)
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { say("History incomplete: " + e.javaClass.simpleName); alke?.ble?.publishHelioHistoryState(ready=true, syncing=false, error="Helio history incomplete") }
                if (!gatt.connected.value) break
                withTimeoutOrNull(300_000L) { request.receive() }
            }
        } finally {
            hrCollector?.cancel()
            session?.stop()
            gatt.close()
            alke?.ble?.clearHelioLink()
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
            val specs = HistoryTypeSpecs.plan(advertised, s.features).filter { it.parser != null && it.code in setOf(1,2,5,18,19,37,38,46,56,58,72,73,76,78,86,87) }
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
                        is GdspFetch.Failed -> { failures++; log("Helio history type ${spec.code}: refused/incomplete"); break }
                        is GdspFetch.Chunk -> {
                            val parser = spec.parser ?: break
                            val context = ParseContext(chunk.headerTime,
                                activityRecordSize = if (spec.code == 1) ActivityLayout.recordSize(chunk.payload, chunk.sizeField, s.features) else 4)
                            when (val parsed = parser.parse(chunk.payload, context)) {
                                is ParseResult.Failure -> { failures++; log("Helio history type ${spec.code}: decode failed"); break }
                                is ParseResult.Success -> {
                                    store.accept(parsed.records)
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
            alke?.ble?.publishHelioHistoryState(ready=true, syncing=false, completed=complete,
                error=if (complete) null else "Helio history incomplete")
            if (count > 0) {
                // Honor existing per-installation consent/token gates. Never copy credentials from production.
                CloudSleepSettings.schedule(context, immediate = true)
                CloudActivityScheduler.afterOffload(context)
            }
            say(if (specs.isEmpty()) "History unavailable: no supported type advertised" else "History sync: $count records, $failures incomplete types")
        } finally {
            listeners.cancel()
            ctrl.close(); data.close()
        }
    }
}

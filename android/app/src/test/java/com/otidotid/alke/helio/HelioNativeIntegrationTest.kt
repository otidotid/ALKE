package com.otidotid.alke.helio

import android.app.Application
import androidx.room.Room
import com.otidotid.alke.data.*
import com.otidotid.alke.analytics.AnalyticsEngine
import com.otidotid.alke.ui.HeaderBatteryDisplay
import com.otidotid.alke.ui.LiveConsoleReadout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.openstrap.protocol.history.*
import java.time.LocalDate
import java.time.ZoneOffset

/** Synthetic fixture only: exercises production Helio mapper + actual Room DAO. Never ships data in APK. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class HelioNativeIntegrationTest {
    @Test fun historyAdapterPersistsRealQuantitiesAndReplaysWithoutDuplicateSteps() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WhoopDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repo = WhoopRepository(db)
            val id = HelioLab.ID
            repo.upsertDevice(id, null, "Helio fixture")
            val day = LocalDate.now(ZoneOffset.UTC).minusDays(1)
            val midnight = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
            val start = midnight - 2*3600
            val end = midnight + 6*3600
            val sleep = SleepResult(
                timestamp=end, belongTime=midnight+12*3600, version=1, hasMainSleep=true,
                mainSleepStart=1320, mainSleepEnd=1800, onBedTime=1320, offBedTime=1800,
                isRemSupported=true, isShortSleepSupported=true, hasShortSleep=false,
                averageHeartRate=60, sleepScore=80, shortSleeps=emptyList(),
                mainStages=listOf(SleepStage(1320,1439,4),SleepStage(1440,1559,5),
                    SleepStage(1560,1679,4),SleepStage(1680,1799,8)),
                shortStages=emptyList(), remSleepLength=120,lightSleepLength=240,
                deepSleepLength=120,wakeLength=0
            )
            val records = listOf<HistoryRecord>(
                sleep, ActivitySample(midnight+60,0,0,12,60,null),
                ActivitySample(midnight+120,1,2,30,80,null),
                ActivitySample(midnight+180,3,0,250,255,null),
                SecondHeartRate(midnight+121,81), SecondHeartRate(midnight+122,255),
                HrvRmssd(midnight+3600,0,45), HrvSdnn(midnight+3600,0,5600L),
                RestingHeartRate(midnight+4*3600,0,55),
                SleepSpO2Sample(midnight+3600,97,0,null),
                SleepBreathRate(midnight+3600,0,14,0,0),
                SkinTemperatureSample(midnight+3600,3350,null)
            )
            val mapper=HelioHistoryStore(repo,id,ZoneOffset.UTC)
            repeat(2) { mapper.accept(records); mapper.refreshDays() }
            val row=repo.dailyMetrics(id,day.toString(),day.toString()).single()
            assertEquals(42,row.steps)
            val wear = repo.stepEvidenceEvents(id,"helio_minute_wear",midnight,midnight+300,20)
            assertEquals(3,wear.size)
            assertEquals(listOf(1,1,0),wear.map { org.json.JSONObject(it.payloadJSON).getInt("value") })
            val key = day.toString()
            val partial = repo.resolvedDailySteps("my-whoop",key,key)[key]
            assertEquals(42,partial?.value)
            assertTrue(partial!!.partial)
            repo.upsertDevice("my-whoop-alke",null,"WHOOP estimate fixture")
            repo.upsertMetricSeries(listOf(MetricSeriesRow("my-whoop-alke",key,"steps_est",1000.0)))
            val fallback = repo.resolvedDailySteps("my-whoop",key,key)[key]
            assertEquals(1000,fallback?.value)
            assertTrue(fallback!!.estimated)
            assertFalse(fallback.partial)
            assertEquals(55,row.restingHr)
            assertEquals(45.0,row.avgHrv!!,0.001)
            assertEquals(56.0,row.avgSdnn!!,0.001)
            assertEquals(97.0,row.spo2Pct!!,0.001)
            assertEquals(14.0,row.respRateBpm!!,0.001)
            assertEquals(33.5,row.skinTempC!!,0.001)
            assertEquals(480.0,row.totalSleepMin!!,0.001)
            assertEquals(120.0,row.deepMin!!,0.001)
            assertEquals(120.0,row.remMin!!,0.001)
            val saved=repo.sleepSessionsForDevice(id,start-60,end+60).single()
            assertEquals(start,saved.startTs)
            assertEquals(end,saved.endTs)
            val provided=AnalyticsEngine.sleepSessionFromProvided(saved)
            assertNotNull("Existing ALKE sleep engine must parse stored Helio stages", provided)
            assertEquals(45.0,provided!!.avgHRV!!,0.001)
            val hrs=repo.hrSamplesForDevice(id,midnight,midnight+200)
            assertEquals(listOf(60,80,81),hrs.map { it.bpm })
            assertTrue(repo.rrIntervalsForDevice(id,start,end).isEmpty())
            assertTrue(repo.dailyMetrics("my-whoop",day.toString(),day.toString()).isEmpty())
        } finally { db.close() }
    }

    @Test fun todayLastRecordedReadsNewestValidHelioEvenWithWhoopAnchor() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WhoopDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repo = WhoopRepository(db)
            repo.upsertDevice("my-whoop", null, "WHOOP fixture")
            repo.upsertDevice(HelioLab.ID, null, "Helio fixture")
            // Raw device rows alone are not paired registry entries. Model the actual
            // user's simultaneous registered WHOOP + Helio configuration.
            db.whoopDao().upsertPairedDevice(PairedDeviceRow(
                id = "my-whoop", brand = "WHOOP", model = "4.0", nickname = null,
                sourceKind = SourceKind.liveBLE.name, capabilities = "hr",
                status = DeviceStatus.active.name, addedAt = 100, lastSeenAt = 100,
            ))
            db.whoopDao().upsertPairedDevice(PairedDeviceRow(
                id = HelioLab.ID, brand = "Amazfit", model = "Helio Strap", nickname = null,
                sourceKind = SourceKind.liveBLE.name, capabilities = "hr",
                status = DeviceStatus.paired.name, addedAt = 200, lastSeenAt = 200,
            ))
            val now = 1800000000L
            repo.insertHr(listOf(
                HrSample(deviceId = "my-whoop", ts = now - 7200L, bpm = 65),
                HrSample(deviceId = HelioLab.ID, ts = now - 20L, bpm = 81),
                HrSample(deviceId = HelioLab.ID, ts = now - 10L, bpm = 255),
                HrSample(deviceId = HelioLab.ID, ts = now + 3600L, bpm = 90)
            ))
            val latest = repo.latestValidTodayHr("my-whoop", now)
            assertEquals(HelioLab.ID, latest?.deviceId)
            assertEquals(81, latest?.bpm)
            assertEquals(now - 20L, latest?.ts)
        } finally { db.close() }
    }

    @Test fun hypopneaHelioNightPinsOnlyAfterSyncAndSurvivesAnchorChange() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, WhoopDatabase::class.java)
            .allowMainThreadQueries().build()
        val prefs = context.getSharedPreferences("alke_completed_night_hypopnea_v3", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            val repo = WhoopRepository(db)
            val id = HelioLab.ID
            repo.upsertDevice("my-whoop", null, "WHOOP fixture")
            repo.upsertDevice(id, null, "Helio fixture")
            db.whoopDao().upsertPairedDevice(PairedDeviceRow(
                id = id, brand = "Amazfit", model = "Helio Strap", nickname = null,
                sourceKind = SourceKind.liveBLE.name, capabilities = "hr",
                status = DeviceStatus.paired.name, addedAt = 200, lastSeenAt = 200,
            ))
            val now = System.currentTimeMillis() / 1000L
            val start = (now - 5 * 3600L) / 60L * 60L
            val end = start + 4 * 3600L
            repo.insertHr((start until end step 5L).map { HrSample(deviceId = id, ts = it, bpm = 65) })
            for (ts in start until end step 60L) repo.recordEvent(id, ts, "helio_minute_wear", "{\"value\":1}")
            repo.recordEvent(id, start, "helio_sleep_spo2", "{\"value\":97}")
            repo.recordEvent(id, start, "helio_resp", "{\"value\":14}")
            val store = com.otidotid.alke.ui.SleepHypopneaData
            val waiting = store.forWindow(context, repo, "my-whoop", start, end, now, syncInProgress = true)
            assertFalse(waiting.isReady)
            assertNull(store.cached(context, "my-whoop", end))
            val aborted = store.forWindow(context, repo, "my-whoop", start, end, now, canPin = { false })
            assertFalse(aborted.isReady)
            assertNull(store.cached(context, id, end))
            val result = store.forWindow(context, repo, "my-whoop", start, end, now)
            assertTrue(result.isReady)
            assertEquals("Helio · pulse HR", result.source)
            assertFalse(result.usedRr)
            assertEquals(1, result.spo2Samples)
            assertEquals(1, result.respiratorySamples)
            assertEquals(result, store.cached(context, id, end))
            assertNull(store.cached(context, id, end + 86400L))
        } finally {
            prefs.edit().clear().commit()
            db.close()
        }
    }

    @Test fun breathingEvidencePersistsWithoutCreatingRespiratoryMetrics() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WhoopDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repo = WhoopRepository(db)
            val id = HelioLab.ID
            repo.upsertDevice(id, null, "Helio breathing fixture")
            val ts = System.currentTimeMillis()/1000 - 3600
            val mapper = HelioHistoryStore(repo,id,ZoneOffset.UTC)
            val raw = ByteArray(569) { (it % 251).toByte() }
            val slots = List(240) { OsaDesaturation(if (it == 0) ts else 0L, if (it == 0) 4 else 0, 0) }
            repeat(2) {
                mapper.accept(listOf(SpO2OsaEvent(ts,4,List(240){96},List(240){62})),39)
                mapper.accept(listOf(SpO2OsaEvent(ts,4,null,null)),43)
                mapper.accept(listOf(SleepRespiratoryEvent(ts,0,raw)),57)
                mapper.accept(listOf(OsaResult(ts,18000L,14L,90,1,1,1,slots)),74)
            }
            suspend fun evidence(kind: String) = org.json.JSONObject(
                repo.stepEvidenceEvents(id,kind,ts-1,ts+1,10).single().payloadJSON)
            assertEquals(240,evidence("helio_osa_event_39").getJSONArray("spo2").length())
            assertFalse(evidence("helio_osa_event_43").has("spo2"))
            assertEquals(240,evidence("helio_odi_result").getJSONArray("rawEvents").length())
            assertEquals(14L,evidence("helio_odi_result").getLong("odiRefined"))
            assertArrayEquals(raw,android.util.Base64.decode(
                evidence("helio_respiratory_event_raw").getString("rawBase64"),android.util.Base64.DEFAULT))
            assertTrue(repo.stepEvidenceEvents(id,"helio_resp",ts-1,ts+1,10).isEmpty())
            assertTrue(repo.stepEvidenceEvents(id,"helio_sleep_spo2",ts-1,ts+1,10).isEmpty())
            assertTrue(repo.rrIntervalsForDevice(id,ts-1,ts+1).isEmpty())
        } finally { db.close() }
    }

    @Test fun extendedVendorFieldsArePreservedWithoutReplacingAlkeMetrics() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WhoopDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repo = WhoopRepository(db)
            val id = HelioLab.ID
            repo.upsertDevice(id,null,"Helio extended fixture")
            val ts = System.currentTimeMillis()/1000 - 3600
            val mapper = HelioHistoryStore(repo,id,ZoneOffset.UTC)
            val records = listOf<HistoryRecord>(
                DailyMaxHeartRate(ts,0,178), RecoveryHeartRate(ts,listOf(150,140,130)),
                TodayActivityExtended(ts,1,0,0,5,6,7,8,9,10,11,1200),
                RestHrRealtime(ts,0,55,57,1), SleepBreathRate(ts,0,14,25,1),
                ActivitySample(ts,1,12,8,65,null))
            repeat(2) { mapper.accept(records) }
            suspend fun evidence(kind: String) = org.json.JSONObject(
                repo.stepEvidenceEvents(id,kind,ts-1,ts+1,10).single().payloadJSON)
            assertEquals(178,evidence("helio_daily_max_exercise_hr").getInt("value"))
            assertEquals(3,evidence("helio_recovery_hr_raw").getJSONArray("samples").length())
            assertEquals(1200,evidence("helio_extended_activity_raw").getInt("distanceCm"))
            assertEquals(57,evidence("helio_rhr_baseline_raw").getInt("baseline"))
            assertEquals(25,evidence("helio_resp_quality_raw").getInt("snr"))
            assertEquals(12,evidence("helio_activity_detail").getInt("intensity"))
            assertEquals(8,evidence("helio_minute_steps").getInt("value"))
            assertTrue(repo.rrIntervalsForDevice(id,ts-1,ts+1).isEmpty())
        } finally { db.close() }
    }

    @Test fun helioBatteryUsesOnlyReportedPercentage() {
        assertTrue(HelioLab.enabled)
        assertEquals(HeaderBatteryDisplay.State.Charge(72.0,false),
            HeaderBatteryDisplay.resolve(false,true,72.0,null,activeIsHelio=true))
        assertEquals(HeaderBatteryDisplay.State.Pending,
            HeaderBatteryDisplay.resolve(false,true,null,null,activeIsHelio=true))
        assertEquals(HeaderBatteryDisplay.State.Offline,
            HeaderBatteryDisplay.resolve(false,false,72.0,null,activeIsHelio=true))
        assertEquals(72,LiveConsoleReadout.batteryPercent(false,72.0,null,activeIsHelio=true))
        assertNull(LiveConsoleReadout.batteryPercent(false,null,null,activeIsHelio=true))
        // The separate Oura and generic HR paths must not adopt a Helio/WHOOP percentage.
        assertEquals(HeaderBatteryDisplay.State.NotActiveDevice, HeaderBatteryDisplay.resolve(false,true,72.0,null))
        assertEquals(HeaderBatteryDisplay.State.Charge(61.0,true), HeaderBatteryDisplay.resolve(false,true,72.0,61))
        assertEquals(61, LiveConsoleReadout.batteryPercent(false,72.0,61))
        assertNull(LiveConsoleReadout.batteryPercent(false,72.0,null))
        assertEquals(HeaderBatteryDisplay.State.Charge(72.0,false), HeaderBatteryDisplay.resolve(true,true,72.0,null))
        assertEquals(72, LiveConsoleReadout.batteryPercent(true,72.0,null))
    }
}

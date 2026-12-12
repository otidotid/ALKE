package com.otidotid.alke.trex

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
class TrexNativeIntegrationTest {
    @Test fun historyAdapterPersistsRealQuantitiesAndReplaysWithoutDuplicateSteps() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WhoopDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repo = WhoopRepository(db)
            val id = TrexLab.ID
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
            val mapper=TrexHistoryStore(repo,id,ZoneOffset.UTC)
            repeat(2) { mapper.accept(records); mapper.refreshDays() }
            val row=repo.dailyMetrics(id,day.toString(),day.toString()).single()
            assertEquals(42,row.steps)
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

    @Test fun trexLastContactRequiresConfirmedResponseAndIsAddressScoped() {
        val ctx = RuntimeEnvironment.getApplication()
        val first = "00:11:22:33:44:55"
        val second = "00:11:22:33:44:66"
        ctx.getSharedPreferences("trex_contact", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        TrexLab.loadContact(ctx, first)
        assertEquals(0L, TrexLab.lastContactAt.value)
        TrexLab.markContact(ctx, first)
        assertTrue(TrexLab.lastContactAt.value > 0L)
        TrexLab.loadContact(ctx, second)
        assertEquals(0L, TrexLab.lastContactAt.value)
        TrexLab.loadContact(ctx, first)
        assertTrue(TrexLab.lastContactAt.value > 0L)
    }

}

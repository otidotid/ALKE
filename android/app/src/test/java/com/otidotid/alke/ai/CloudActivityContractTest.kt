package com.otidotid.alke.ai

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import com.otidotid.alke.data.HrSample
import com.otidotid.alke.data.GravitySample
import com.otidotid.alke.data.StepSample
import java.io.File

class CloudActivityContractTest {
    @Test fun retryWindowsAreBoundedAndPersistable() {
        val start=900L
        val now=1800L
        var item=ActivityRetryPolicy.fail(null,start,now)
        assertEquals(2700L,item.nextAt)
        assertNull(ActivityRetryPolicy.due(listOf(item),now,now))
        assertEquals(item,ActivityRetryPolicy.due(listOf(item),2700L,2700L))
        repeat(5) { item=ActivityRetryPolicy.fail(item,start,now) }
        assertEquals(ActivityRetryPolicy.MAX_FAILURES,item.failures)
        assertNull(ActivityRetryPolicy.due(listOf(item),now,now))
        assertEquals(listOf(item),ActivityRetryPolicy.decode(ActivityRetryPolicy.encode(listOf(item)),now))
        assertTrue(ActivityRetryPolicy.decode(ActivityRetryPolicy.encode(listOf(item)),now+7*86400L).isEmpty())
        assertEquals(now,ActivityRetryPolicy.retryParked(listOf(item),now).single().nextAt)
        assertTrue(ActivityRetryPolicy.isWindowFailure(502))
        assertTrue(ActivityRetryPolicy.isWindowFailure(200))
        listOf(400,401,403,429,503).forEach { assertFalse(ActivityRetryPolicy.isWindowFailure(it)) }
    }
    @Test fun sparseWindowsCanReachCloudWithoutWholeWindowCoverage() {
        assertFalse(ActivityRetryPolicy.canSubmit(0))
        assertFalse(ActivityRetryPolicy.canSubmit(1))
        assertTrue(ActivityRetryPolicy.canSubmit(2))
        assertTrue(ActivityRetryPolicy.canSubmit(30))
        assertTrue(ActivityRetryPolicy.awaitLateSensor(8999L,1800L))
        assertTrue(ActivityRetryPolicy.awaitLateSensor(9000L,1800L))
        assertTrue(ActivityRetryPolicy.awaitLateSensor(1800L+86400L-1,1800L))
        assertFalse(ActivityRetryPolicy.awaitLateSensor(1800L+86400L,1800L))
        val waiting = ActivityRetryPolicy.waitForSensor(900L,1800L)
        assertEquals(1,waiting.failures)
        assertEquals(2700L,waiting.nextAt)
        assertNull(ActivityRetryPolicy.due(listOf(waiting),1800L,1800L))
        assertEquals(waiting,ActivityRetryPolicy.due(listOf(waiting),2700L,2700L))
        assertEquals(waiting,ActivityRetryPolicy.decode(ActivityRetryPolicy.encode(listOf(waiting)),2700L).single())
    }
    @Test fun postSyncRearmsOnlySensorRetriesAndIdenticalEvidenceIsNotResubmitted() {
        val hash = CloudActivityProtocol.sha256("observed evidence")
        val waiting = ActivityRetryPolicy.waitForSensor(900L,1800L,hash,21600L)
        val provider = ActivityRetryPolicy.fail(null,0L,1800L)
        val restored = ActivityRetryPolicy.decode(ActivityRetryPolicy.encode(listOf(waiting,provider)),1800L)
        val rearmed = ActivityRetryPolicy.wakeSensor(restored,1800L)
        assertEquals(provider,rearmed.first())
        assertEquals(1800L,rearmed.last().nextAt)
        assertTrue(ActivityRetryPolicy.sameEvidence(rearmed.last(),hash))
        assertFalse(ActivityRetryPolicy.sameEvidence(rearmed.last(),CloudActivityProtocol.sha256("late offload")))
    }
    @Test fun historicalCadenceUsesObservedIntervalsRatherThanSampleCount() {
        val steps = (900L..925L step 5L).map { StepSample("strap",it,((it-900L)*2).toInt(),2) }
        val bins = CloudActivityProtocol.bins(900L,emptyList(),emptyList(),steps,1.0)
        assertEquals(50,bins[0][2])
        val mixed = steps.mapIndexed { index,row -> row.copy(deviceId=if (index%2==0) "strap" else "other") }
        assertNull(CloudActivityProtocol.bins(900L,emptyList(),emptyList(),mixed,1.0)[0][2])
        val classed = (900L until 930L).map { StepSample("strap",it,((it-900L)*2).toInt(),2) }
        val gait = CloudActivityProtocol.gaitEvidence(900L,classed)
        assertEquals(listOf(0,30,30),gait?.get(0))
        assertNull(CloudActivityProtocol.gaitEvidence(900L,classed.map { it.copy(activityClass=null) }))
    }
    @Test fun publicStatusDoesNotExposeTechnicalDetails() {
        assertEquals("AI Detection Available",ActivityRetryPolicy.displayStatus(true,true,"Cloud analysis complete · 0 new activities"))
        assertEquals("AI Detection Unavailable",ActivityRetryPolicy.displayStatus(true,false,"Cloud analysis complete · 0 new activities"))
        assertEquals("AI Detection Unavailable",ActivityRetryPolicy.displayStatus(false,true,"Cloud analysis complete"))
        assertEquals("AI Detection Unavailable",ActivityRetryPolicy.displayStatus(true,true,"Cloud response unavailable"))
        assertEquals("AI Detection Available",ActivityRetryPolicy.displayStatus(true,true,"Waiting for wearable data"))
    }
    @Test fun statusHasOnlyThreeLabelsAndPreservesQuotaFailureDistinction() {
        val limits = listOf("Daily request limit", "Daily token limit", "Provider rate limit", "Request limited", "Cooldown")
        for (reason in limits) {
            assertEquals("AI Detection on Limit", ActivityRetryPolicy.displayStatus(true, true, "Activity hold · $reason · 06:59"))
        }
        assertEquals("AI Detection on Limit", ActivityRetryPolicy.displayStatus(true, true, "Cloud quota reached"))
        for (reason in listOf("Connection failed", "Check access token", "Local processing error", "Service interrupted", "Invalid AI response")) {
            assertEquals("AI Detection Unavailable", ActivityRetryPolicy.displayStatus(true, true, "Activity hold · $reason · 07:01"))
        }
        for (raw in listOf("Waiting for cloud analysis","Waiting for wearable data","Insufficient sensor data",
            "Manual recording in progress · cloud analysis paused", "Helio walking detected · 1 new activities")) {
            assertEquals("AI Detection Available", ActivityRetryPolicy.displayStatus(true, true, raw))
        }
        assertEquals("AI Detection Unavailable", ActivityRetryPolicy.displayStatus(false, true, "Cloud detection off"))
        assertEquals("AI Detection Unavailable", ActivityRetryPolicy.displayStatus(true, false, "Cloud quota reached"))
    }
    @Test fun routeMigrationRechecksOnlyLegacyQuotaHoldOnce() {
        val now = 1000L
        for (reason in listOf("Daily request limit", "Daily token limit", "Provider rate limit", "Request limited")) {
            val raw = "Activity hold · $reason · 07:00"
            assertTrue(ActivityRetryPolicy.shouldRecheckProviderRoute(false,raw,2000L,now))
            assertFalse(ActivityRetryPolicy.shouldRecheckProviderRoute(true,raw,2000L,now))
            assertFalse(ActivityRetryPolicy.shouldRecheckProviderRoute(false,raw,now,now))
            // A migration never claims a provider is available before a new result.
            assertEquals("AI Detection on Limit",ActivityRetryPolicy.displayStatus(true,true,raw))
        }
        assertTrue(ActivityRetryPolicy.shouldRecheckProviderRoute(false,"Cloud quota reached",2000L,now))
        for (reason in listOf("Cooldown","Check access token","Connection failed","Invalid AI response","Service interrupted")) {
            assertFalse(ActivityRetryPolicy.shouldRecheckProviderRoute(false,"Activity hold · $reason · 07:00",2000L,now))
        }
        assertFalse(ActivityRetryPolicy.shouldRecheckProviderRoute(false,"Cloud analysis complete",2000L,now))
    }
    @Test fun sensitivityChangesOnlyDurationPolicy() {
        val modes = ActivitySensitivity.entries
        assertEquals(listOf(6,3,2), modes.map { it.minBins("WALKING") })
        assertEquals(listOf(6,3,2), modes.map { it.minBins("RUNNING") })
        assertEquals(listOf(20,10,6), modes.map { it.minBins("WORKOUT") })
        assertTrue(modes.all { it.minBins("CLIMBING_STAIRS") == 2 })
        assertEquals(ActivitySensitivity.MEDIUM, ActivitySensitivity.fromStored(null))
        assertEquals(ActivitySensitivity.MEDIUM, ActivitySensitivity.fromStored("invalid"))
        assertEquals(ActivitySensitivity.HIGH, ActivitySensitivity.fromStored("HIGH"))
    }
    @Test fun absentSamplesStayUnknown() {
        val bins = CloudActivityProtocol.bins(900L,emptyList(),emptyList(),emptyList(),1.0)
        assertEquals(30,bins.size)
        assertTrue(bins.all { it[0]==null && it[1]==null && it[2]==null && it[3]==null && it[4]==0.0 && it[5]==0.0 })
        assertTrue(bins.none(CloudActivityProtocol::usable))
    }
    @Test fun exclusionsAreHalfOpenAndMerged() {
        assertEquals(listOf(100L to 140L,150L to 160L),
            CloudActivityProtocol.excludes(listOf(90L to 110L,110L to 140L,150L to 170L,70L to 100L),100L,160L))
        assertFalse(CloudActivityProtocol.overlap(100,110,110,120))
    }
    @Test fun sensorBinsDoNotClassifyOrInventElevation() {
        val h=(900L until 930L).map{HrSample("strap",it,110)}
        val g=(900L until 930L).map{GravitySample("strap",it,0.0,0.0,1.0,dynAccel=0.2)}
        val b=CloudActivityProtocol.bins(900L,h,g,emptyList(),1.0)
        assertEquals(110.0,b[0][0])
        assertEquals(0.2,b[0][1])
        assertNull(b[0][2]);assertNull(b[0][3])
        assertTrue(CloudActivityProtocol.usable(b[0]))
    }
    @Test fun hrBadgeTracksFinalSourceNotSport() {
        assertTrue(com.otidotid.alke.ui.isCloudAiHrEvent(CloudActivityProtocol.WORKOUT_SOURCE))
        assertTrue(com.otidotid.alke.ui.isCloudAiHrEvent(CloudActivityProtocol.DAILY_SOURCE))
        listOf("manual", "health-connect", "whoop", "my-whoop", "auto-detected", "my-whoop-alke", "apple-health").forEach {
            assertFalse(com.otidotid.alke.ui.isCloudAiHrEvent(it))
        }
    }
    @Test fun sessionCorrectionPreservesSourceAndInvalidatesMetricsWhenTimeChanges() {
        val row=com.otidotid.alke.data.WorkoutRow("strap",900L,1200L,"Walking","alke-cloud-activity",durationS=300.0,energyKcal=20.0,avgHr=100)
        val correction=com.otidotid.alke.data.SessionCorrection("Running",960L,1260L)
        assertTrue(correction.validFor(row,2000L,java.time.ZoneOffset.UTC))
        val result=correction.applyTo(row)
        assertEquals(row.source,result.source)
        assertEquals("Running",result.sport)
        assertEquals(960L,result.startTs)
        assertNull(result.avgHr); assertNull(result.energyKcal)
        assertEquals(100,row.avgHr)
        assertFalse(com.otidotid.alke.data.SessionCorrection("Walking",960L,3000L).validFor(row,2000L,java.time.ZoneOffset.UTC))
    }
    @Test fun sourceDesignLock() {
        var root=File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(5){if(!File(root,"settings.gradle.kts").exists())root=root.parentFile ?: root}
        val ui=File(root,"app/src/main/java/com/otidotid/alke/ui")
        val today=File(ui,"TodayScreen.kt").readText()
        assertFalse(today.contains("AutoWorkoutNudgeCard("))
        assertTrue(today.contains("cloudDailyActivityRows(correctionFrom,correctionTo)"))
        assertTrue(today.contains("hrEventVisual(workout.sport)"))
        assertTrue(today.contains("detectedWorkoutsUnion(viewModel.activeStrapId"))
        assertTrue(today.contains("applySessionCorrections("))
        val history=File(ui,"WorkoutsScreen.kt").readText()
        assertTrue(history.contains("UnifiedAllSessions("))
        assertTrue(history.contains("Avg. heart rate"))
        assertTrue(history.contains("Calories burned"))
        assertTrue(history.contains("Last analysis · No new activities"))
        assertFalse(File(ui,"AlkeExperience.kt").readText().contains("CloudActivityIntelligencePanel(vm)"))
    }

    @Test fun quotaHoldsRecheckWorkerEveryFifteenMinutesWithoutChangingCooldown() {
        assertEquals(900L,ActivityRetryPolicy.pause(429,"provider_rate",1415,0).seconds)
        assertEquals(9L,ActivityRetryPolicy.pause(429,"cooldown",9,4).seconds)
        assertEquals(900L,ActivityRetryPolicy.pause(429,"daily_tokens",50000,0).seconds)
        assertEquals("Daily request limit",ActivityRetryPolicy.pause(429,"daily_requests",999,0).label)
        assertEquals("Request limited",ActivityRetryPolicy.pause(429,"",null,0).label)
        assertEquals(900L,ActivityRetryPolicy.pause(429,"",10,22).seconds)
        assertEquals(900L,ActivityRetryPolicy.pause(429,"daily_requests",Long.MAX_VALUE,1).seconds)
    }
    @Test fun staleQuotaStatusDoesNotClaimAvailability() {
        val raw = "Activity hold · Daily token limit · 07:00"
        assertEquals("AI Detection on Limit",ActivityRetryPolicy.displayStatus(true,true,raw,true))
        assertEquals("AI Detection Unavailable",ActivityRetryPolicy.displayStatus(true,true,raw,false))
        assertEquals("AI Detection Unavailable",ActivityRetryPolicy.displayStatus(true,true,"Checking cloud availability",false))
        assertEquals("AI Detection Available",ActivityRetryPolicy.displayStatus(true,true,"Cloud analysis complete",false))
        assertEquals(900L,ActivityRetryPolicy.pause(429,"provider_rate",1,0).seconds)
        assertEquals(900L,ActivityRetryPolicy.pause(429,"daily_tokens",null,0).seconds)
    }
    @Test fun transportAndAuthAreSeparate() {
        assertEquals("Connection failed",ActivityRetryPolicy.pause(0,"",null,0).label)
        assertEquals("Check access token",ActivityRetryPolicy.pause(403,"",null,0).label)
        assertEquals("Service interrupted",ActivityRetryPolicy.pause(503,"",null,0).label)
        assertEquals("AI Detection on Limit",ActivityRetryPolicy.displayStatus(true,true,"Activity hold · Daily token limit · 07:00"))
        assertEquals("AI Detection Unavailable",ActivityRetryPolicy.displayStatus(true,false,"Activity hold · Cooldown · 07:01"))
    }

    @Test fun automaticAiUsesElapsedSpacingEvenAfterHighUsageAndUtcRollover() {
        val b=AutomaticAiBudget
        val now=java.time.Instant.parse("2026-12-22T23:59:50Z").epochSecond
        for (m in AutomaticAiBudget.Module.entries) {
            val old=AutomaticAiBudget.Counter(b.utcDay(now),9999,now)
            val first=b.claim(old,m,now)!!
            assertEquals(10000,first.count)
            assertNull(b.claim(first,m,now+m.spacing-1))
            assertEquals(1,b.claim(first,m,now+m.spacing)!!.count)
            assertNotNull(b.claim(first,m,now+60,manual=true))
        }
    }
    @Test fun insightsWaitsOneHourFromTheActualRequest() {
        val b=AutomaticAiBudget
        val m=AutomaticAiBudget.Module.INSIGHTS
        val now=java.time.Instant.parse("2026-12-22T00:00:00Z").epochSecond
        assertEquals(3600L,m.spacing)
        assertEquals(2700L,AutomaticAiBudget.Module.STEPS.spacing)
        assertEquals(now+3600,b.deadline(m,now+1800,false,now))
        assertEquals(now+3600,b.deadline(m,now+1800,false,now+3000))
        assertEquals(now+1800,b.deadline(m,now+1800,true,now))
        assertEquals(now+7200,b.deadline(m,now+7200,false,now))
        var old=AutomaticAiBudget.Counter(b.utcDay(now),6,now)
        for(i in 0 until 24) {
            val ts=now+i*3600L
            old=b.claim(old,m,ts)!!
            assertNull(b.claim(old,m,ts+3599L))
        }
        assertEquals(30,old.count)
    }
    @Test fun workerRequestsAreSerialAndInteractiveCallsCanUseTheGap() = runBlocking {
        var now=0L
        val events=mutableListOf<String>()
        val waiting=CompletableDeferred<Unit>()
        val resume=CompletableDeferred<Unit>()
        val q=CloudRequestQueue(2000,{now}) { ms ->
            waiting.complete(Unit)
            resume.await()
            now+=ms
        }
        val started=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        val first=launch { q.send { events.add("activity"); started.complete(Unit);release.await();events.add("done") } }
        started.await()
        val summary=launch { q.send { events.add("insights");assertTrue(now>=2000) } }
        yield()
        assertEquals(listOf("activity"),events)
        release.complete(Unit)
        waiting.await()
        q.send(false) { events.add("chat") }
        resume.complete(Unit)
        joinAll(first,summary)
        assertEquals(listOf("activity","done","chat","insights"),events)
    }
    @Test fun cancelledOrFailedRequestDoesNotJamOtherModules() = runBlocking {
        val q=CloudRequestQueue(0)
        val ready=CompletableDeferred<Unit>()
        val active=launch { q.send { ready.complete(Unit);awaitCancellation() } }
        ready.await()
        val waiting=launch { q.send { fail("Cancelled request was sent") } }
        yield()
        waiting.cancelAndJoin()
        active.cancelAndJoin()
        assertTrue(runCatching { q.send { error("simulated transport failure") } }.isFailure)
        assertEquals("ready",withTimeout(1000) { q.send { "ready" } })
    }
    @Test fun todayFocusHasNoDailyCapButRetainsThirtyMinuteSpacing() {
        val b=AutomaticAiBudget
        val now=java.time.Instant.parse("2026-12-22T00:00:00Z").epochSecond
        val m=AutomaticAiBudget.Module.FOCUS
        assertEquals(1800L,m.spacing)
        // Old v735 persisted daily count >=12 must not block an eligible request.
        val old=AutomaticAiBudget.Counter(b.utcDay(now),12,now)
        val resumed=b.claim(old,m,now)!!
        assertEquals(13,resumed.count)
        assertNull(b.claim(resumed,m,now+1799))
        assertEquals(14,b.claim(resumed,m,now+1800)!!.count)
        // 48 distinct half-hour slots in a day: none fail on the old daily cap.
        var next=AutomaticAiBudget.Counter("",0,0)
        for (i in 0 until 48) {
            val ts=now+i*m.spacing
            next=b.claim(next,m,ts)!!
            assertEquals(i+1,next.count)
            assertNull(b.claim(next,m,ts+1799))
        }
        assertEquals(1,b.claim(next,m,now+86400)!!.count)
        // A persisted provider/backoff hold still wins, even past 12 requests.
        assertNull(b.claim(old.copy(next=now+3600),m,now+1800))
    }
    @Test fun evidenceHashDoesNotReuseChangedSnapshot() {
        val a=AutomaticAiBudget.fingerprint("day=22: sleep=480")
        assertEquals(a,AutomaticAiBudget.fingerprint("day=22: sleep=480"))
        assertNotEquals(a,AutomaticAiBudget.fingerprint("day=22: sleep=490"))
        assertEquals(64,a.length)
    }
}

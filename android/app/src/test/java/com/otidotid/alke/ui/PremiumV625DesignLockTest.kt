package com.otidotid.alke.ui

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class PremiumV625DesignLockTest {
    private fun root():File {
        var f=File(System.getProperty("user.dir")?:".").canonicalFile
        repeat(7) {
            if(File(f,"settings.gradle.kts").isFile && File(f,"app/src/main/java/com/otidotid/alke/ui/AppRoot.kt").isFile) return f.parentFile
            f=f.parentFile?:f
        }
        error("Repository root not found")
    }
    private fun ui(name:String)=File(root(),"android/app/src/main/java/com/otidotid/alke/ui/$name").readText()
    private fun gitBlob(file:File):String {
        val bytes=file.readBytes()
        val digest=MessageDigest.getInstance("SHA-1")
        digest.update("blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8))
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    @Test fun approvedV733SurfacesRemainByteIdentical() {
        // v679 owner-approved adaptive HR-zone data wiring only: re-bin measured Train HR,
        // label original imports, and use the shared profile Max HR in Today's existing Effort calculation.
        // Reviewed PR #43 diff: no changes to navigation, cards' geometry, actions, or other visual surfaces.
        // v688 reviewed TodayScreen data-only diff: active-cycle calorie duration/source and Effort fallback.
        // No composable layout, style, navigation, geometry, or user-action changes. Keep the exact blob lock.
        // These two blobs were verified identical in the signed v719 source and v720 parent.
        // Preserve the shipped baseline, not pre-Helio design hashes.
        // v734 owner-requested single collapsed section; per-sport disclosure and totals unchanged.
        val expected=mapOf("WorkoutsScreen.kt" to "bfd10e76ff01740af2474b965a1a58ac8ef46a7c",
            "TodayScreen.kt" to "7e3caa5ca660967672930b3c49421b3ce049f49c",
            "HrEventVisuals.kt" to "d0ded42f01dddf9ad342384e7a6b25f908d8ad26")
        expected.forEach { (name,sha) ->
            assertEquals(name,sha,gitBlob(File(root(),"android/app/src/main/java/com/otidotid/alke/ui/$name")))
        }
        // v627: user approved only the daily Rest resolver change in Today and new Sleep Worker route.
        // HrEventVisuals and WorkoutsScreen remain unchanged; TodayScreen is pinned to the reviewed v688 cycle-only revision.
        // v629: owner-approved post-sync cloud activity evidence and classification update.
        // Pin the reviewed Worker blob independently of approved UI revisions.
        // v686 owner-approved Coach-only time/evidence transport; other pinned surfaces unchanged.
        // This source bundle ships v739 training-completion policy. Keep the exact byte lock.
        // ALKE-Worker-v739.txt SHA-256 902e7f151b43e17b2d5bc77b874663a01e138bc6a18092f696c05732ec395f1d
        assertEquals("476bdc45ec891e3d3621ab05b926635b5454c289",gitBlob(File(root(),"cloud-coach/worker.js")))
    }
    @Test fun consolidatedRoutesAndExistingPinIds() {
        val nav=ui("AppRoot.kt")
        assertTrue(nav.contains("onSleep = { nav.navigate(Destination.Sleep.route) }"))
        assertTrue(nav.contains("PremiumTrendsStudio(viewModel, \"Trends\")"))
        assertTrue(nav.contains("PremiumStressBreathe(viewModel, initialMode = \"Stress\")"))
        assertTrue(nav.contains("PremiumHeartRateCenter(viewModel, initialMode = \"Timeline\""))
        val pins=listOf(Destination.Health,Destination.Explore,Destination.Live)
        assertEquals(pins,BottomBarModuleStore.decode(BottomBarModuleStore.encode(pins)))
    }
    @Test fun realDataSummaryAndJournalOrder() {
        val experience=ui("AlkeExperience.kt")
        assertTrue(experience.contains("history = ageHistory.takeLast(12).map { it.fitnessAge }"))
        val insight=ui("InsightsScreen.kt")
        val keys=listOf("InsightSkinTemperatureDetails(vm)","Text(\"Daily Journal\"","PremiumJournalTile(\"Journal\"","PremiumJournalTile(\"Mood\"","PremiumJournalTile(\"Caffeine\"","PremiumJournalTile(\"Calories\"","ConsolidatedInsightAiSummary(aiSummary")
        val indexes=keys.map { insight.indexOf(it) }
        assertTrue(indexes.all { it>=0 } && indexes.zipWithNext().all { it.first<it.second })
        assertFalse(insight.contains("ConsolidatedInsightSignals("))
        assertFalse(insight.contains("Text(\"Personal Analytics\""))
        assertTrue(insight.contains("relationships = relationshipsEvidence"))
        val sleep=ui("SleepScreen.kt")
        assertTrue(sleep.contains("Sleep Details"))
        assertTrue(sleep.contains("TOTAL DAILY SLEEP"))
        assertTrue(sleep.contains("model?.selectedNightEfficiency"))
        assertTrue(sleep.contains("model?.selectedNightDebtMin"))
        assertTrue(ui("SleepModelLogic.kt").contains("localDebtByDay[effectiveDay]"))
        assertTrue(insight.contains("InsightSkinTemperatureDetails(vm)"))
        assertTrue(ui("HealthScreen.kt").contains("if (key == \"recovery\")"))
        assertTrue(ui("HealthScreen.kt").contains("HealthContributorsSection(today)"))
    }
}

package com.otidotid.alke.ui

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class PremiumV625DesignLockTest {
    private fun root():File {
        var f=File(System.getProperty("user.dir")?:".").canonicalFile
        repeat(7) {
            if(File(f,"android/app/src/main/java/com/otidotid/alke/ui/AppRoot.kt").exists()) return f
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
    @Test fun reviewedV724EffortAndUnchangedSurfacesRemainByteIdentical() {
        // v679 owner-approved adaptive HR-zone data wiring only: re-bin measured Train HR,
        // label original imports, and use the shared profile Max HR in Today's existing Effort calculation.
        // Reviewed PR #43 diff: no changes to navigation, cards' geometry, actions, or other visual surfaces.
        // v688 reviewed TodayScreen data-only diff: active-cycle calorie duration/source and Effort fallback.
        // No composable layout, style, navigation, geometry, or user-action changes. Keep the exact blob lock.
        // These two blobs were verified identical in the signed v719 source and v720 parent.
        // Preserve the shipped baseline, not pre-Helio design hashes.
        // v724 adds a single effort detail entry and refreshes HR on workout changes.
        // Lock the new detail separately. Train, HR visuals and the Worker retain their previous pins.
        val expected=mapOf("PersonalEffortLine.kt" to "d9795fe49283b401c823a64fdf1dbb56b57f0f54",
            "WorkoutsScreen.kt" to "a057ef1839780075376b422b58cd30bc2c026b36",
            "TodayScreen.kt" to "32c63a17dc481440469fe8013b6ecbbf74389ba0",
            "HrEventVisuals.kt" to "d0ded42f01dddf9ad342384e7a6b25f908d8ad26")
        expected.forEach { (name,sha) ->
            assertEquals(name,sha,gitBlob(File(root(),"android/app/src/main/java/com/otidotid/alke/ui/$name")))
        }
        // v627: user approved only the daily Rest resolver change in Today and new Sleep Worker route.
        // HrEventVisuals and WorkoutsScreen remain unchanged; TodayScreen now includes v724 effort details.
        // v629: owner-approved post-sync cloud activity evidence and classification update.
        // Pin the reviewed Worker blob independently of approved UI revisions.
        // v686 owner-approved Coach-only time/evidence transport; other pinned surfaces unchanged.
        assertEquals("9d47111d421ff2a2811b8b986980e517b9e6d0cf",gitBlob(File(root(),"cloud-coach/worker.js")))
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
        val keys=listOf("ConsolidatedInsightSignals(insightDay)","Text(\"Daily Journal\"","PremiumJournalTile(\"Journal\"","PremiumJournalTile(\"Mood\"","PremiumJournalTile(\"Caffeine\"","PremiumJournalTile(\"Calories\"","ConsolidatedInsightAiSummary(aiSummary")
        val indexes=keys.map { insight.indexOf(it) }
        assertTrue(indexes.all { it>=0 } && indexes.zipWithNext().all { it.first<it.second })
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

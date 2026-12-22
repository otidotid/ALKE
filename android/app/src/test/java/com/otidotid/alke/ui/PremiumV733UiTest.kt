package com.otidotid.alke.ui

import com.otidotid.alke.analytics.CircadianEngine
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PremiumV733UiTest {
    private fun ui(name: String): String {
        var f = File(System.getProperty("user.dir")).canonicalFile
        repeat(6) {
            val direct = File(f, "src/main/java/com/otidotid/alke/ui/$name")
            val nested = File(f, "android/app/src/main/java/com/otidotid/alke/ui/$name")
            if (direct.isFile) return direct.readText()
            if (nested.isFile) return nested.readText()
            f = f.parentFile ?: f
        }
        error("Could not locate source $name")
    }
    @Test fun durationUsesExistingDirectionAndRounding() {
        val solid = CircadianEngine.PhaseConfidence.SOLID
        assertEquals("5h 08m" to "Earlier than your schedule", bodyClockShiftDisplay(-308.0, solid))
        assertEquals("1h 00m" to "Later than your schedule", bodyClockShiftDisplay(59.7, solid))
        assertEquals("25m" to "Earlier than your schedule", bodyClockShiftDisplay(-25.0, solid))
        assertEquals("In sync", bodyClockShiftDisplay(-20.0, solid).first)
        assertEquals("Calibrating", bodyClockShiftDisplay(-308.0, CircadianEngine.PhaseConfidence.UNREADABLE).first)
        assertEquals("Calibrating", bodyClockShiftDisplay(Double.NaN, solid).first)
    }
    @Test fun todayHasOneOrderedGridAndKeepsExistingRoutes() {
        val source = ui("AlkeExperience.kt")
        val today = source.substringAfter("fun AlkeTodayExperience(").substringBefore("fun AlkeTrainingExperience(")
        val keys = listOf("AlkeSectionTitle(\"Key signals\")", "AlkeMetricTile(\"HRV\"", "AlkeMetricTile(\"RHR\"",
            "AlkeMetricTile(\"Sleep time\"", "AlkeHeartRatePreview(vm, onHeartRateTimeline, compactModifier = Modifier.weight(1f))",
            "AlkeMetricTile(\"Steps\"", "AlkeMetricTile(\"Active time\"", "TODAY'S FOCUS", "RunnaToday(")
        val positions = keys.map { today.indexOf(it) }
        assertTrue(positions.toString(), positions.zipWithNext().all { (a,b) -> a >= 0 && b > a })
        for (key in keys.take(7)) assertEquals(key, 1, today.split(key).size - 1)
        assertFalse(today.contains("Today's Activity"))
        assertTrue(source.contains("if (currentBpm == null && stored != null) \"Last HR\" else \"Live HR\""))
        assertTrue(today.contains("SleepBreathingExpandableCard("))
        assertTrue(today.contains("HeartRhythmCard("))
        assertTrue(today.contains("buildSeriesVitalDetail(vm, \"steps_est\")"))
        assertTrue(today.contains("A.cyan, onSteps"))
        assertTrue(today.contains("A.blue, onTrain"))
    }
    @Test fun sportsAreIndividuallyCollapsedAndRetainExistingTotals() {
        val workouts = ui("WorkoutsScreen.kt")
        val compact = workouts.substringAfter("private fun CompactSportCard(").substringBefore("private fun SportCard(")
        assertTrue(compact.contains("rememberSaveable(g.sport) { mutableStateOf(false) }"))
        assertTrue(compact.contains("if (expanded) {"))
        assertTrue(compact.contains("rememberMeasuredZoneSummary(vm, sportRows)"))
        assertTrue(compact.contains("SportStats(g, zones, compact = true)"))
        val stats = workouts.substringAfter("private fun SportStats(").substringBefore("private fun MiniStat(")
        for (key in listOf("g.count", "g.totalTimeH", "g.totalKcal", "g.avgTimePerSessionMin", "zones.totalMinutes"))
            assertTrue(stats.contains(key))
    }
    @Test fun breakdownStartsAsSingleCollapsedSectionAndRetainsLegacyScreen() {
        val workouts = ui("WorkoutsScreen.kt")
        val section = workouts.substringAfter("private fun BreakdownSection(").substringBefore("private fun CompactSportCard(")
        assertTrue(section.contains("rememberSaveable { mutableStateOf(false) }"))
        assertTrue(section.contains("if (sectionOpen) {"))
        assertTrue(section.indexOf("if (sectionOpen) {") < section.indexOf("CompactSportCard(vm, g, rows)"))
        assertEquals(1,section.split("AlkeCard(").size - 1)
        assertTrue(section.contains("SportCard(g, zones = rememberMeasuredZoneSummary"))
        val row = workouts.substringAfter("private fun CompactSportCard(").substringBefore("private fun SportCard(")
        assertFalse(row.contains("AlkeCard("))
        assertTrue(row.contains("heightIn(min = 48.dp)"))
    }
    @Test fun retiredModuleAndSignalsAreNotDisplayedYetDataContextStays() {
        val experience = ui("AlkeExperience.kt")
        assertFalse(experience.contains("Haptic-guided interval training"))
        val nav = ui("AppRoot.kt")
        val pinnable = nav.substringAfter("internal val configurableBottomBarDestinations").substringBefore("internal object BottomBarModuleStore")
        assertFalse(pinnable.contains("Destination.Intervals"))
        assertFalse(nav.contains("IntervalsScreen(viewModel)"))
        val insight = ui("InsightsScreen.kt")
        assertFalse(insight.contains("ConsolidatedInsightSignals("))
        assertTrue(insight.contains("InsightSkinTemperatureDetails(vm)"))
        assertTrue(insight.contains("hrvMs = insightDay?.avgHrv, restingHrBpm = insightDay?.restingHr"))
        assertTrue(insight.contains("skinAbsoluteC = absoluteSkin, skinDeviationC = deviationSkin"))
    }
    @Test fun detectionStatusHasNoCountdownAndOnlySingleRow() {
        val status = ui("CloudActivityIntelligence.kt").substringAfter("fun CloudActivityStatus(")
            .substringBefore("fun CloudActivitySetupRow(")
        assertFalse(status.contains("Retry after"))
        assertFalse(status.contains("Text(detail"))
        assertFalse(status.contains("Column {"))
        assertTrue(status.contains("Text(label, color = color"))
    }
}

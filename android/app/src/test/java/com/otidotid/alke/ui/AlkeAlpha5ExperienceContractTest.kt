package com.otidotid.alke.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * User smoke-test regression contract carried into ALKE alpha.6.
 * These checks complement compilation and full numerical parity tests; they
 * explicitly guard the intended navigation and no-fabricated-HR behavior.
 */
class AlkeAlpha5ExperienceContractTest {
    private fun source(path: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return listOf(
            File(cwd, path),
            File(cwd, "app/$path"),
            File(cwd, "android/app/$path"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("Missing ALKE source $path")
    }

    @Test fun todayShowsRecordedOrConnectedHeartRateNotAnInvented24HourSubtitle() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        assertTrue(ui.contains("private fun AlkeHeartRatePreview("))
        val preview = ui.substringAfter("private fun AlkeHeartRatePreview(").substringBefore("@Composable")
        assertTrue(preview.contains("vm.repo.latestValidTodayHr(activeId,"))
        assertTrue(preview.contains("TodayHrReadout.liveBpm("))
        assertTrue(preview.contains("nowElapsed = nowElapsed"))
        assertTrue(preview.contains("primaryOffWrist = whoop.autoWearPowerSaving"))
        assertTrue(preview.contains("val shownBpm = currentBpm ?: stored?.bpm"))
        assertTrue(preview.contains("currentBpm != null -> \"Live · wearable connected\""))
        assertTrue(ui.contains("Last recorded"))
        assertTrue(ui.contains("Awaiting heart-rate data"))
        assertTrue(ui.contains("AlkeHeartRatePreview(vm, onHeartRateTimeline, compactModifier = Modifier.weight(1f))"))
        assertFalse(ui.contains("24-hour HR chart with workout markers and sleep periods"))
    }

    @Test fun todayStillNavigatesToOriginalDetailedTimeline() {
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        assertTrue(nav.contains("onHeartRateTimeline = { nav.navigate(Destination.AlkeHeartRateTimeline.route) }"))
        assertTrue(nav.contains("composable(Destination.AlkeHeartRateTimeline.route)"))
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        assertTrue(ui.contains("HeartRateTrendCard("))
        assertTrue(ui.contains("alkeStyle = true"))
    }

    @Test fun trainUnifiesWorkoutActionsBreakdownAndSessionsWithoutHistoryRoute() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val begin = ui.indexOf("fun AlkeTrainingExperience(")
        val end = ui.indexOf("/** ALKE native presentation of the EXISTING", begin)
        assertTrue(begin > 0 && end > begin)
        val train = ui.substring(begin, end)
        assertTrue(train.contains("vm.workouts.collectAsStateWithLifecycle()"))
        assertTrue(train.contains("vm.loadWorkouts()"))
        assertTrue(train.contains("CALORIES"))
        assertTrue(train.contains("MOST ACTIVE SPORTS"))
        assertTrue(train.contains("Text(\"Add Workout\""))
        assertTrue(train.contains("Text(\"Start Workout\""))
        assertTrue(train.contains("AlkeTrainWorkoutActions(vm, onAdd = { showAddDialog = true })"))
        val calendar = train.indexOf("AlkeActiveCaloriesCalendar(vm, days)")
        val sections = train.indexOf("AlkeTrainHistorySections(vm)")
        assertTrue("Activity Breakdown and All Sessions must be placed below Active Calories",
            calendar >= 0 && sections > calendar)
        assertTrue(train.contains("StartWorkoutSheet(vm = vm"))
        assertTrue(train.contains("WorkoutStartSection(vm, onAdd = onAdd)"))
        assertTrue(train.contains("ManualWorkoutDialog(vm, editing = null"))
        assertTrue(train.contains("vm.saveManualWorkout(row, replacing)"))
        assertFalse(train.contains("Text(\"History\""))
        assertFalse(train.contains("onWorkouts: () -> Unit"))
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        assertFalse(nav.contains("Destination.AlkeWorkoutHistory"))
        assertTrue(nav.contains("composable(Destination.Workouts.route)"))
        val original = source("src/main/java/com/otidotid/alke/ui/WorkoutsScreen.kt")
        assertTrue(original.contains("fun AlkeTrainHistorySections("))
        assertTrue(original.contains("BreakdownSection(vm, groups = sportGroups(allRows), rows = allRows, collapsible = true)"))
        // v679: the same inline breakdown now receives the ViewModel to re-bin actual HR.
        assertTrue(original.contains("SportCard(g, zones = rememberMeasuredZoneSummary(vm, rows.filter { it.sport == g.sport }))"))
        assertTrue(original.contains("val zoneSet = zoneModel.zones"))
        assertTrue(original.contains("zoneMinutes = vm.workoutZoneMinutes(row.startTs, row.endTs, row.source, row.deviceId)"))
        assertTrue(original.contains("Original imported zones; measured HR unavailable."))
        assertTrue(original.contains("SessionsSection("))
        assertTrue(original.contains("WorkoutDetailSheet("))
        for (operation in listOf("vm.mergeWorkouts(", "vm.bulkDeleteWorkouts(", "vm.relabelDetected(",
                "vm.dismissDetected(", "vm.deleteWorkout(", "ManualWorkoutDialog(")) {
            assertTrue("Workout action must survive inline move: $operation", original.contains(operation))
        }
    }

    @Test fun todayDailyOutlookConsolidatesChargeEffortRestWithoutRepeatedScores() {
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val today = ui.substring(ui.indexOf("fun AlkeTodayExperience("),
            ui.indexOf("fun AlkeTrainingExperience("))
        assertTrue(today.contains("YOUR DAILY OUTLOOK"))
        assertTrue(today.contains("label = \"Charge\""))
        assertTrue(today.contains("title = \"Effort\""))
        assertTrue(today.contains("title = \"Rest\""))
        assertTrue(today.contains("RestScorer.restFromDaily(it)"))
        assertTrue(today.contains("onMetric(\"recovery\")"))
        assertTrue(today.contains("onMetric(\"strain\")"))
        assertFalse(today.contains("AlkeSectionTitle(\"Today's Activity\")"))
        assertTrue(today.contains("AlkeSectionTitle(\"Key signals\")"))
        val stepsPos = today.indexOf("AlkeMetricTile(\"Steps\"")
        val timePos = today.indexOf("AlkeMetricTile(\"Active time\"")
        assertTrue("Activity counts stay in Today", stepsPos >= 0 && timePos > stepsPos)
        assertFalse("No repeated Charge tile", today.contains("AlkeMetricTile(\"Recovery\""))
        assertFalse("No repeated Effort tile", today.contains("AlkeMetricTile(\"Day Strain\""))
        assertFalse("No duplicated My Day summary", today.contains("AlkeSectionTitle(\"My Day\")"))
        assertTrue(today.contains("buildSeriesVitalDetail(vm, \"steps_est\")"))
        assertTrue(today.contains("it.day == LocalDate.now().toString()"))
        assertTrue(today.contains("A.cyan, onSteps"))
        assertFalse(today.contains("Text(\"Skin Temperature\""))
        val progress = ui.substring(ui.indexOf("fun AlkeProgressExperience("),
            ui.indexOf("fun AlkeInsightExperience("))
        assertTrue(progress.contains("buildSeriesVitalDetail(vm, \"steps_est\")"))
        assertTrue(progress.contains("onClick = onSteps"))
        assertTrue(nav.contains("onSteps = { nav.navigate(\"vital_detail/steps_est\") }"))
        val health = source("src/main/java/com/otidotid/alke/ui/HealthScreen.kt")
        assertTrue(health.contains("mergeStepsReadings(real, imported, est)"))
    }

    @Test fun progressStartsWithFitnessAgeAndContinuousPremiumMotion() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val progress = ui.substring(ui.indexOf("fun AlkeProgressExperience("),
            ui.indexOf("fun AlkeInsightExperience("))
        val fitnessPos = progress.indexOf("AlkeFitnessAgeHero(")
        val vo2Pos = progress.indexOf("onClick = onVo2")
        val bodyAgePos = progress.indexOf("onClick = onBodyAge")
        assertTrue("Fitness Age must be the first Progress metric", fitnessPos >= 0 && vo2Pos > fitnessPos)
        assertTrue("Separate Body Age must not be accessible from Progress", bodyAgePos < 0)
        assertTrue(progress.contains("vm.repo.latestMetricComputedUnion(vm.activeStrapId, \"fitness_age\")"))
        assertTrue(progress.contains("onClick = onFitnessAge"))
        assertTrue(ui.contains("rememberReduceMotion()"))
        assertTrue(ui.contains("animateFloatAsState("))
        assertFalse("Fitness Age should render a bare numeric value", ui.contains("fitnessAgeBoundSymbol(it)"))
        assertTrue(ui.contains("AGE SCALE 20–80"))
        val hero = ui.substring(ui.indexOf("private fun AlkeFitnessAgeHero("),
            ui.indexOf("fun AlkeProgressExperience("))
        assertFalse("Fitness Age hero must not contain a menu chevron", hero.contains("ChevronRight"))
        assertTrue("Fitness Age hero must breathe continuously", hero.contains("rememberInfiniteTransition"))
        assertTrue("Age number must have subtle continuous scale", hero.contains("alke_fitness_age_breathe"))
        assertTrue("Age scale position must stay grounded in recorded data", hero.contains("270f * animatedPosition"))
        assertTrue("All factor cards must glow continuously", hero.contains("alke_factor_\${index}_glow"))
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        assertTrue(nav.contains("onFitnessAge = { nav.navigate(\"vital_detail/fitness_age\") }"))
        val detailed = source("src/main/java/com/otidotid/alke/ui/HealthScreen.kt")
        assertTrue(detailed.contains("FitnessAgeDetailExperience("))
        assertTrue(detailed.contains("metricSeriesComputedUnion(vm.activeStrapId, \"fitness_age\""))
    }

    @Test fun fitnessAgeModuleBeginsAtTrendWithoutDuplicatingProgressCards() {
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        val progressUi = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val health = source("src/main/java/com/otidotid/alke/ui/HealthScreen.kt")
        assertTrue(nav.contains("Destination.Health -> \"Fitness Age\""))
        val progress = progressUi.substring(progressUi.indexOf("fun AlkeProgressExperience("),
            progressUi.indexOf("fun AlkeInsightExperience("))
        // Progress remains the only page with the animated headline and four factors.
        assertTrue(progress.contains("AlkeFitnessAgeHero("))
        assertTrue(progress.contains("AlkeSectionTitle(\"Fitness Factors\")"))
        for (factor in listOf("VO₂ MAX", "RESTING HR", "WEEKLY ACTIVITY", "METABOLIC")) {
            assertTrue("Missing Progress factor $factor", progress.contains("label = \"$factor\""))
        }
        assertTrue(progressUi.contains("alke_age_orbit_sweep"))
        // The *rendered module path* must begin at Trend View; the old unused
        // helpers elsewhere in the file cannot mask a regression in this route.
        val screen = health.substring(health.indexOf("fun HealthScreen("),
            health.indexOf("private fun FitnessAgeSection("))
        assertTrue(screen.contains("item { FitnessAgeSection("))
        val module = health.substring(health.indexOf("private fun FitnessAgeSection("),
            health.indexOf("/** Vitality / Body Age"))
        assertTrue(module.contains("SectionHeader(\"Trend View\""))
        assertTrue(module.contains("FitnessAgeTrendChart("))
        assertTrue(module.contains("metricSeriesComputedUnion("))
        assertFalse(module.contains("FitnessAgeHero("))
        assertFalse(module.contains("FitnessReadinessCard("))
        assertFalse(module.contains("SectionHeader(\"Fitness Factors\""))
        assertFalse(module.contains("SectionHeader(\"Fitness Age\""))
        // Fitness Age's detail route must also start at trend; stored History follows.
        val detail = health.substring(health.indexOf("private fun FitnessAgeDetailExperience("),
            health.indexOf("private fun FitnessAgeDetailFactor("))
        assertTrue(detail.contains("SectionHeader(\"Trend View\""))
        assertTrue(detail.contains("MetricHistoryLink(\"Fitness Age\", ordered"))
        assertTrue(detail.indexOf("SectionHeader(\"Trend View\"") <
            detail.indexOf("MetricHistoryLink(\"Fitness Age\", ordered"))
        assertFalse(detail.contains("FitnessAgeDetailFactor("))
        assertFalse(detail.contains("SectionHeader(\"Fitness Factors\""))
        // Original downstream module data and HR/Today remain reachable.
        assertTrue(screen.contains("SyncStatusSection("))
        assertTrue(screen.contains("VitalsSection("))
        assertTrue(screen.contains("RecordsAndSourcesSection("))
        assertFalse(screen.contains("item { HeartRateSection(vm = vm"))
    }

    @Test fun continuousAgeMotionUsesRealPaceAndHasNoExtraWaistNags() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val module = source("src/main/java/com/otidotid/alke/ui/HealthScreen.kt")
        val ageEngine = source("src/main/java/com/otidotid/alke/analytics/FitnessAgePaceEngine.kt")
        // Visible looping light uses real measurement positions, never invented values.
        assertTrue(ui.contains("alke_age_orbit_sweep"))
        assertTrue(ui.contains("alke_factor_\${index}_traveling_light"))
        assertTrue(module.contains("alke_health_age_orbit_sweep"))
        assertTrue(module.contains("FitnessAgeBarShimmer(index = index)"))
        assertTrue(module.contains("FitnessAgeBarShimmer(index = index + 10)"))
        assertTrue(module.contains("fitness_age_bar_sweep_\${index}"))
        assertTrue(ui.contains("rememberReduceMotion()"))
        assertTrue(module.contains("rememberReduceMotion()"))
        // Both screens use actual weekly readings and unchanged fitness pace engine.
        assertTrue(ui.contains("FitnessAgePaceEngine.calculate("))
        assertTrue(ui.contains("metricSeriesComputedUnion("))
        assertTrue(module.contains("FitnessAgePaceEngine.calculate(history.map"))
        assertTrue(module.contains("Text(paceValue"))
        assertTrue(module.contains("\"AGE DOWN\""))
        assertTrue(module.contains("\"CALIBRATING\""))
        assertTrue(ageEngine.contains("MIN_POINTS = 4"))
        assertFalse(module.contains("Text(\"WEEKLY\", style = AlkeType.number(19f"))
        // Only UI nags removed: underlying metric, metabolic and drill-down preserved.
        assertFalse(module.contains("How this estimate is built"))
        assertFalse(module.contains("l10n_health_screen_add_your_waist_for_a_more_accurate_vo_max_829f5e1e"))
        assertFalse(module.contains("l10n_health_screen_weight_height_and_waist_add_a_fd2699f5"))
        assertTrue(module.contains("currentFitnessAgeMetabolicFactor("))
        assertTrue(module.contains("FitnessAgeDetailExperience("))
        // v733 moves the same live-preview into Key signals; the resolver stays intact.
        val today = ui.substring(ui.indexOf("fun AlkeTodayExperience("),
            ui.indexOf("fun AlkeTrainingExperience("))
        assertTrue(today.contains("AlkeHeartRatePreview(vm, onHeartRateTimeline, compactModifier = Modifier.weight(1f))"))
        // The duplicate live HR card is hidden only within the Fitness Age module.
        val healthPage = module.substring(module.indexOf("fun HealthScreen("),
            module.indexOf("fun FitnessAgeSection("))
        assertFalse(healthPage.contains("item { HeartRateSection(vm = vm"))
        assertTrue(module.contains("private fun HeartRateSection("))
        assertTrue(module.contains("alke_health_age_orbit_sweep"))
        assertTrue(module.contains("ALKE aurora:"))
        assertTrue(ui.contains("Continuous ALKE cyan/gold aurora"))
        assertFalse(module.contains("\"\$boundSymbol\$shown\""))
        assertFalse(module.contains("fitnessAgeBoundSymbol(latest.value) + format(latest.value)"))
        assertFalse(ui.contains("fitnessAgeBoundSymbol(it)"))
    }

    @Test fun skinTemperatureLivesInInsightBelowRestingHrAndKeepsOriginalHistory() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val today = ui.substring(ui.indexOf("fun AlkeTodayExperience("),
            ui.indexOf("fun AlkeTrainingExperience("))
        assertFalse(today.contains("Text(\"Skin Temperature\""))
        assertFalse(today.contains("onMetric(\"skin\")"))
        val insight = ui.substring(ui.indexOf("fun AlkeInsightExperience("),
            ui.indexOf("ALKE-exclusive Heart Rate Timeline"))
        val rest = insight.indexOf("Triple(\"Resting HR\"")
        val skin = insight.indexOf("Text(\"Skin Temperature\"")
        assertTrue(rest >= 0 && skin > rest)
        assertTrue(insight.contains("onClick = onSkinTemp"))
        assertTrue(insight.contains("absoluteSkinC"))
        assertTrue(insight.contains("deviationSkinC"))
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        assertTrue(nav.contains("composable(Destination.Intelligence.route) { InsightsScreen(viewModel,"))
        val consolidated = source("src/main/java/com/otidotid/alke/ui/InsightsScreen.kt")
        assertTrue(consolidated.contains("skinAbsoluteC = absoluteSkin, skinDeviationC = deviationSkin"))
        assertFalse(consolidated.contains("ConsolidatedInsightSignals("))
        val health = source("src/main/java/com/otidotid/alke/ui/HealthScreen.kt")
        assertTrue(health.contains("SkinTempSuiteSection("))
    }

    @Test fun oneInsightModuleRetainsPremiumLogSectionsAndJournalDeepLinks() {
        val nav = source("src/main/java/com/otidotid/alke/ui/AppRoot.kt")
        assertTrue(nav.contains("composable(Destination.Intelligence.route) { InsightsScreen(viewModel,"))
        assertTrue(nav.contains("composable(Destination.InsightsHub.route) { InsightsScreen(viewModel,"))
        assertFalse(nav.contains("Destination.Intelligence, Destination.Insights"))
        val ui = source("src/main/java/com/otidotid/alke/ui/InsightsScreen.kt")
        val sections = listOf(
            """item\s*\{\s*InsightSkinTemperatureDetails\s*\(""",
            """Text\("Daily Journal"""",
            """PremiumJournalTile\("Journal"""",
            """PremiumJournalTile\("Mood"""",
            """PremiumJournalTile\("Caffeine"""",
            """PremiumJournalTile\("Calories"""",
            """item\s*\{\s*ConsolidatedInsightAiSummary\s*\(""",
        )
        val positions = sections.map { pattern ->
            Regex(pattern).find(ui)?.range?.first ?: -1
        }
        assertTrue("Unified Insight sections missing or out of order: $positions",
            positions.zipWithNext().all { (a, b) -> a >= 0 && b > a })
        assertFalse(ui.contains("InsightsHubEmbeddedSection(hubState)"))
        // v680 owner-approved: hide the old analytics surfaces, not their evidence.
        val screen = ui.substringAfter("fun InsightsScreen(").substringBefore("internal fun insightSummaryDisplaySections(")
        assertFalse(screen.contains("Text(\"Personal Analytics\""))
        assertFalse(screen.contains("PremiumLink(\"Metric Relationships\""))
        assertFalse(screen.contains("PremiumLink(\"Personal Experiment\""))
        assertFalse(screen.contains("RelationshipsSection(relationships)"))
        assertFalse(screen.contains("PremiumLink(\"Skin Temperature details\""))
        assertTrue(screen.contains("item { InsightSkinTemperatureDetails(vm) }"))
        assertTrue(screen.contains("val relationships = remember(model) { computeRelationships(model) }"))
        assertTrue(screen.contains("relationships = relationshipsEvidence"))
        assertTrue(screen.contains("moodEvidence = moodInsightsEvidence(days, moodSeries)"))
        assertTrue(screen.contains("dailyCaffeineEvidence(ctx, dailyCaffeineLogs)"))
        assertTrue(screen.contains("caffeineEvidence = caffeineEvidence"))
        assertTrue(screen.contains("experimentEvidence = experimentEvidence"))
        assertTrue(screen.contains("pendingJournalDay"))
        val mood = source("src/main/java/com/otidotid/alke/ui/MindSection.kt")
        val moodCard = mood.substringAfter("fun MindSection(").substringBefore("// MARK: - Pieces")
        assertFalse(moodCard.contains("MindCorrelationRow("))
        assertTrue(moodCard.contains("store.setMood(todayKey, face.value)"))
        assertTrue(mood.contains("fun moodInsightsEvidence("))
        val caffeine = source("src/main/java/com/otidotid/alke/ui/CaffeineLog.kt")
        val caffeineCard = caffeine.substringAfter("fun CaffeineLogCard(").substringBefore("private fun CaffeineActiveHint(")
        assertTrue(caffeineCard.contains("android.app.TimePickerDialog("))
        assertTrue(caffeineCard.contains("saveDailyCaffeineLog("))
        assertFalse(caffeineCard.contains("CaffeineActiveHint("))
        assertFalse(caffeineCard.contains("addCaffeineIntake("))
        assertTrue(caffeine.contains("caffeine dose mg unknown"))
        val ai = source("src/main/java/com/otidotid/alke/ui/AlkeInsightsAi.kt")
        for (signal in listOf("journalEntries", "moodEvidence", "caffeineEvidence",
                "experimentEvidence", "relationships", "patternEvidence")) {
            assertTrue("AI must read $signal only from Insights", ai.contains(signal))
        }
    }

    @Test fun calendarCombinesImportedCaloriesAndOriginalHeatmapCore() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        assertTrue(ui.contains("vm.repo.appleDaily(\"health-connect\", from, today)"))
        assertTrue(ui.contains("vm.repo.appleDaily(\"apple-health\", from, today)"))
        assertTrue(ui.contains("byDay.putAll(imported)"))
        assertTrue(ui.contains("ActivityHeatmap.build(values, today)"))
    }

    @Test fun fullAndDemoStaySeparateWithExistingSyntheticData() {
        val build = source("build.gradle.kts")
        assertTrue(
            "Personal build must retain an explicit ALKE versionName",
            Regex("""versionName\s*=\s*"[^"]+"""").containsMatchIn(build),
        )
        assertTrue(build.contains("applicationIdSuffix = \".demo\""))
        assertTrue(build.contains("buildConfigField(\"boolean\", \"ENABLE_DEMO\", \"false\")"))
        assertTrue(build.contains("buildConfigField(\"boolean\", \"ENABLE_DEMO\", \"true\")"))
        val demo = source("src/main/java/com/otidotid/alke/data/DemoSeeder.kt")
        assertTrue(demo.contains("private const val DAYS = 120"))
        assertTrue(demo.contains("seedRecentHeartRateIfMissing(repo)"))
    }
    @Test fun agingCoachLivesDirectlyBelowProgressFitnessAgeHeroAndBeforeFactors() {
        val ui = source("src/main/java/com/otidotid/alke/ui/AlkeExperience.kt")
        val progress = ui.substringAfter("fun AlkeProgressExperience(").substringBefore("\n@Composable")
        val hero = progress.indexOf("AlkeFitnessAgeHero(")
        val coach = progress.indexOf("FitnessAgeAiCard(")
        val factors = progress.indexOf("AlkeSectionTitle(\"Fitness Factors\")")
        assertTrue("Aging Coach must be on Progress between the hero and factors",
            hero >= 0 && coach > hero && factors > coach)
        assertTrue(Regex("FitnessAgeAiCard\\(").findAll(ui).count() == 1)
        val health = source("src/main/java/com/otidotid/alke/ui/HealthScreen.kt")
        assertFalse("No duplicate on secondary Health route", health.contains("FitnessAgeAiCard("))
    }
    @Test fun insightSummaryPremiumSheetRetainsExistingContentAndCallbacks() {
        val ui = source("src/main/java/com/otidotid/alke/ui/InsightsScreen.kt")
        val card = ui.substringAfter("private fun ConsolidatedInsightAiSummary(")
            .substringBefore("// MARK: - \"What moves you\" deep-link")
        assertTrue(card.contains("ModalBottomSheet("))
        assertTrue(card.contains("insightSummaryDisplaySections(summary.text)"))
        assertTrue(card.contains("Text(body, color = white"))
        assertTrue(card.contains("OutlinedButton(onClick = onRetry)"))
        assertTrue(card.contains("PremiumLink(\"Explore with ALKE AI\", \"Open AI Coach\", onCoach)"))
        val text = "WHAT CHANGED\nOriginal observation.\n\nLIKELY CONTRIBUTOR\nOriginal association.\n\nWHAT TO DO TODAY\nOriginal advice.\n\nCONFIDENCE\nModerate"
        val parts = insightSummaryDisplaySections(text)
        assertTrue(parts.map { it.first } == listOf("WHAT CHANGED", "LIKELY CONTRIBUTOR", "WHAT TO DO TODAY", "CONFIDENCE"))
        assertTrue(parts.map { it.second } == listOf("Original observation.", "Original association.", "Original advice.", "Moderate"))
        assertTrue(insightSummaryDisplaySections("Unstructured original text.") == listOf(null to "Unstructured original text."))
    }
    @Test fun insightDisclosureCardsUseOnlyScaffoldSpacing() {
        val ui = source("src/main/java/com/otidotid/alke/ui/InsightsScreen.kt")
        val disclosures = ui.substringAfter("} // Journal disclosure")
            .substringBefore("item { ConsolidatedInsightAiSummary(")
        assertTrue(disclosures.contains("if (moodExpanded)"))
        assertTrue(disclosures.contains("if (caffeineExpanded)"))
        assertTrue(disclosures.contains("if (caloriesExpanded)"))
        assertFalse("Collapsed disclosures must not leave spacer items",
            disclosures.contains("Spacer("))
        val between = ui.substringAfter("LazyScreenScaffold(")
            .substringBefore("item { ConsolidatedInsightAiSummary(")
        assertFalse("All visible Insight cards use the scaffold arrangement",
            between.contains("item { Spacer("))
    }
}

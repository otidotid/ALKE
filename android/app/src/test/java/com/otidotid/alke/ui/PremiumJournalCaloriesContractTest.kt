package com.otidotid.alke.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PremiumJournalCaloriesContractTest {
    private fun source(name: String): String {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(7) {
            val f = File(dir, "android/app/src/main/java/com/otidotid/alke/ui/$name")
            if (f.isFile) return f.readText()
            dir = dir.parentFile ?: dir
        }
        error("Missing UI source $name")
    }

    @Test fun dailyJournalUsesPremiumCombinedHeroAndExistingFoodStorage() {
        val ui = source("InsightsScreen.kt")
        val block = ui.substringAfter("if (caloriesExpanded) {").substringBefore("// 6. Personal Experiment")
        assertTrue(block.contains("PremiumCaloriesBurnedCard(energy"))
        assertFalse(block.contains("TotalCaloriesTargetCard("))
        assertTrue(block.contains("CaloriesIntakeSection("))
        assertTrue(block.contains("PremiumCaloriesBurnedHistory(activeHistory)"))
        assertTrue(ui.contains("foodRepo.observeAllEntries()"))
        assertTrue(ui.contains("calorieEvidence = calorieEvidence"))
    }

    @Test fun nutritionIsPartOfInsightNotSeparateAiCard() {
        val ui = source("CaloriesIntakeUi.kt")
        val intake = ui.substringAfter("internal fun CaloriesIntakeSection(").substringBefore("private fun NutritionGridTile(")
        assertFalse(intake.contains("AI Suggestion"))
        assertFalse(intake.contains("nutritionSuggestion("))
        assertTrue(intake.contains("NutritionGridTile(NutritionMetric.PROTEIN"))
        assertTrue(intake.contains("NutritionGridTile(NutritionMetric.CARBOHYDRATES"))
        assertTrue(intake.contains("NutritionGridTile(NutritionMetric.FAT"))
        assertTrue(intake.contains("NutritionGridTile(NutritionMetric.FIBER"))
        assertTrue(intake.contains("NutritionDayDialog("))
        assertTrue(intake.contains("FoodEditDialog("))
        assertTrue(intake.contains("onDelete(entry)"))
        assertTrue(source("AlkeInsightsAi.kt").contains("Daily Journal Calories"))
    }
}

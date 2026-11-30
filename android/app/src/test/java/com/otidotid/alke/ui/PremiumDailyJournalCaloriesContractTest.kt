package com.otidotid.alke.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PremiumDailyJournalCaloriesContractTest {
    private fun source(name: String): String {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(7) {
            val f = File(dir, "android/app/src/main/java/com/otidotid/alke/ui/$name")
            if (f.isFile) return f.readText()
            dir = dir.parentFile ?: dir
        }
        error("Missing source: $name")
    }
    @Test fun premiumCaloriesKeepsOriginalDataAndOneInsightAi() {
        val ui = source("InsightsScreen.kt")
        assertTrue(ui.contains("PremiumDailyJournalCalories("))
        assertTrue(ui.contains("foodRepo.observeAllEntries()"))
        assertTrue(ui.contains("calorieEvidence = calorieEvidence"))
        val calories = source("CaloriesIntakeUi.kt")
        assertTrue(calories.contains("AlkePanel(Modifier.fillMaxWidth())"))
        assertTrue(calories.contains("animateFloatAsState("))
        listOf("Calories Burned", "Calories Intake", "Calories Balance", "Nutrition Trend", "Food Log & History", "Calories Burned History").forEach {
            assertTrue(calories.contains(it))
        }
        assertFalse(calories.contains("SectionHeader(\"AI Suggestion\")"))
        assertTrue(calories.contains("FoodEditDialog(entry"))
        assertTrue(calories.contains("NutritionHistoryDialog(it, allEntries)"))
        assertTrue(source("AlkeInsightsAi.kt").contains("integrate a useful nutrition observation"))
    }
}

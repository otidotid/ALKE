package com.otidotid.alke.ui

import com.otidotid.alke.analytics.TotalCaloriesEngine
import com.otidotid.alke.data.FoodIntakeEntry
import org.junit.Assert.*
import org.junit.Test

class DailyJournalCaloriesEvidenceTest {
    private val energy = TotalCaloriesEngine.Breakdown(2000.0, 1500.0, 500.0, true)
    @Test fun confirmedCaloriesReachIsolatedInsightContext() {
        val food = FoodIntakeEntry(localDay = "2026-11-30", consumedAt = 1L, foodName = "Meal",
            servingDescription = null, servingGrams = null, caloriesKcal = 600.0,
            proteinGrams = 20.0, carbohydrateGrams = null, fatGrams = null, fiberGrams = null,
            confidence = null, assumptions = null, referenceSummary = null)
        val calories = dailyJournalCaloriesEvidence("2026-11-30", listOf(food), 500.0, energy, 2200)
        val evidence = AlkeInsightsEvidence(null, null, null, null, null, null, calorieEvidence = calories)
        assertTrue(evidence.hasEvidence())
        assertTrue(evidence.context().contains("Daily Journal Calories"))
        assertTrue(evidence.context().contains("Confirmed intake on 2026-11-30: 600 kcal"))
        assertTrue(evidence.context().contains("not a final daily balance"))
    }
    @Test fun confirmedCoachFoodUpdatesInsightEvidenceWithoutOpeningCalories() {
        val meal = FoodIntakeEntry(localDay = "2026-11-30", consumedAt = 1L, foodName = "Coach meal",
            servingDescription = null, servingGrams = null, caloriesKcal = 500.0,
            proteinGrams = null, carbohydrateGrams = null, fatGrams = null, fiberGrams = null,
            confidence = null, assumptions = null, referenceSummary = null)
        val before = dailyJournalCaloriesEvidence("2026-11-30", emptyList(), 500.0, energy, null)
        val after = dailyJournalCaloriesEvidence("2026-11-30", listOf(meal), 500.0, energy, null)
        assertNotEquals(before, after)
        assertTrue(after.any { it.contains("Confirmed intake on 2026-11-30: 500 kcal") })
        assertEquals(before, dailyJournalCaloriesEvidence("2026-11-30", emptyList(), 500.0, energy, null))
    }

    @Test fun absentFoodAndActivityAreNotAFalseDeficit() {
        val evidence = dailyJournalCaloriesEvidence("2026-11-30", emptyList(), null, energy, null).joinToString()
        assertTrue(evidence.contains("intake unknown, not zero"))
        assertFalse(evidence.contains("Logged intake minus"))
        assertTrue(dailyJournalCaloriesEvidence("2026-11-30", null, null, energy, null).isEmpty())
    }
}

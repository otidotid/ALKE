package com.otidotid.alke.ui

import com.otidotid.alke.analytics.TotalCaloriesEngine
import com.otidotid.alke.data.FoodIntakeEntry
import com.otidotid.alke.data.NutritionTotals
import java.time.LocalDate
import kotlin.math.roundToInt

/** Only confirmed Daily Journal food and the existing engine output; no external module context. */
internal fun dailyJournalCaloriesEvidence(
    today: String,
    entries: List<FoodIntakeEntry>?,
    active: Double?,
    energy: TotalCaloriesEngine.Breakdown,
    target: Int?,
): List<String> = buildList {
    if (entries == null) return@buildList
    val date = LocalDate.parse(today)
    val todays = entries.filter { it.localDay == today }
    val totals = NutritionTotals.from(todays)
    if (todays.isNotEmpty()) {
        add("Confirmed intake on $today: ${totals.caloriesKcal.roundToInt()} kcal from ${todays.size} logged entries; log may be incomplete.")
        add("Logged nutrition totals: protein ${totals.proteinGrams.roundToInt()} g, carbs ${totals.carbohydrateGrams.roundToInt()} g, fat ${totals.fatGrams.roundToInt()} g, fiber ${totals.fiberGrams.roundToInt()} g; missing nutrient values may undercount.")
    } else add("No confirmed food logged on $today; intake unknown, not zero.")
    if (active != null && energy.totalKcal.isFinite() && energy.restingKcal > 0) {
        add("Estimated expenditure so far: ${energy.totalKcal.roundToInt()} kcal (resting ${energy.restingKcal.roundToInt()}, active ${energy.activeKcal.roundToInt()}); today incomplete.")
        if (todays.isNotEmpty()) add("Logged intake minus estimated expenditure so far: ${(totals.caloriesKcal - energy.totalKcal).roundToInt()} kcal; not a final daily balance.")
    } else add("Complete expenditure unavailable; do not infer a calorie deficit or surplus.")
    if (target != null) add("User-set daily total-calories-burned target: $target kcal; not an intake target.")
    (1L..6L).forEach { offset ->
        val key = date.minusDays(offset).toString()
        val logged = entries.filter { it.localDay == key }
        if (logged.isNotEmpty()) add("$key: confirmed intake ${NutritionTotals.from(logged).caloriesKcal.roundToInt()} kcal, ${logged.size} entries; completeness unknown.")
    }
}

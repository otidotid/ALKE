package com.otidotid.alke.ai

import android.content.Context
import com.otidotid.alke.data.SecurePrefs
import java.time.ZonedDateTime

/** Explicitly saved coaching state, independent of the daily chat transcript. */
object PersonalCoachPlan {
    private fun prefs(ctx: Context) = SecurePrefs.of(ctx.applicationContext, "personal_coach_plan")
    const val MAX_PLAN_CHARS = 24000

    fun read(ctx: Context): String = prefs(ctx).getString("plan", "").orEmpty()
    fun updatedAt(ctx: Context): String = prefs(ctx).getString("updated_at", "").orEmpty()
    fun save(ctx: Context, text: String) {
        require(text.length <= MAX_PLAN_CHARS) { "Training plan is too long." }
        val clean = text.trim()
        check(prefs(ctx).edit().putString("plan", clean)
            .putString("updated_at", if (clean.isEmpty()) "" else ZonedDateTime.now().toString())
            .commit()) { "Could not save training plan." }
    }
    fun context(ctx: Context): String = read(ctx).takeIf { it.isNotBlank() }?.let {
        "User-approved training plan (saved " + updatedAt(ctx) + "):\n" + it
    }.orEmpty()
    const val REVIEW_QUESTION = "Review my saved training plan against my recent actual workouts, recovery, sleep, HRV, resting heart rate and training load. Compare planned versus completed sessions, explain uncertainty and recommend any needed adjustment. Do not assume missing data is zero."
}

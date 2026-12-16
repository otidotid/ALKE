package com.otidotid.alke.ai

import android.content.Context
import com.otidotid.alke.data.SecurePrefs
import java.time.ZonedDateTime
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Explicitly saved coaching state, independent of the daily chat transcript. */
object PersonalCoachPlan {
    private fun prefs(ctx: Context) = SecurePrefs.of(ctx.applicationContext, "personal_coach_plan")
    const val MAX_PLAN_CHARS = 24000
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    private fun changed() { _revision.value = _revision.value + 1 }

    fun read(ctx: Context): String = prefs(ctx).getString("plan", "").orEmpty()
    fun updatedAt(ctx: Context): String = prefs(ctx).getString("updated_at", "").orEmpty()
    @Synchronized fun save(ctx: Context, text: String) {
        require(text.length <= MAX_PLAN_CHARS) { "Training plan is too long." }
        val clean = text.trim()
        check(prefs(ctx).edit().putString("plan", clean)
            .putString("updated_at", if (clean.isEmpty()) "" else ZonedDateTime.now().toString())
            .remove("review").remove("review_at").remove("weekly_at")
            .commit()) { "Could not save training plan." }
        changed()
    }
    internal fun privateBackup(ctx:Context)=org.json.JSONObject().put("plan",read(ctx)).put("updated_at",updatedAt(ctx))
    @Synchronized internal fun restorePrivate(ctx:Context,j:org.json.JSONObject):Boolean {
        val text=j.opt("plan") as? String ?: return false
        val at=j.opt("updated_at") as? String ?: return false
        if(text.length>MAX_PLAN_CHARS||at.length>100) return false
        val ok=prefs(ctx).edit().putString("plan",text).putString("updated_at",at)
            .putBoolean("monitoring",false).remove("review").remove("review_at").remove("review_context")
            .remove("last_attempt").remove("weekly_at").commit()
        if(ok) changed()
        return ok
    }
    fun context(ctx: Context): String = read(ctx).takeIf { it.isNotBlank() }?.let {
        "User-approved training plan (saved " + updatedAt(ctx) + "):\n" + it
    }.orEmpty()
    fun monitoring(ctx: Context): Boolean = prefs(ctx).getBoolean("monitoring", false)
    @Synchronized fun setMonitoring(ctx: Context, value: Boolean) {
        check(prefs(ctx).edit().putBoolean("monitoring", value).commit())
        changed()
    }
    fun review(ctx: Context): String = prefs(ctx).getString("review", "").orEmpty()
    fun reviewMatchesContext(ctx: Context): Boolean = prefs(ctx).getString("review_context", "").orEmpty() == PersonalCoachMemory.version(ctx)
    fun reviewAt(ctx: Context): String = prefs(ctx).getString("review_at", "").orEmpty()
    fun monitoringStatus(ctx: Context): String = prefs(ctx).getString("monitor_status", "").orEmpty()
    @Synchronized fun status(ctx: Context, value: String) {
        prefs(ctx).edit().putString("monitor_status", value).apply()
        changed()
    }
    /** Reserve before dispatch: even a failed/aborted request cannot trigger a paid retry loop. */
    @Synchronized fun reserve(ctx: Context, today: LocalDate): Boolean {
        if (!monitoring(ctx) || read(ctx).isBlank() ||
            !PersonalCoachMonitoringPolicy.due(today, prefs(ctx).getString("last_attempt", null))) return false
        return prefs(ctx).edit().putString("last_attempt", today.toString()).commit()
    }
    fun weeklyDue(ctx: Context, today: LocalDate): Boolean =
        PersonalCoachMonitoringPolicy.weeklyDue(today, prefs(ctx).getString("weekly_at", null))
    @Synchronized fun saveReview(ctx: Context, planVersion: String, today: LocalDate, weekly: Boolean, review: String, contextVersion: String) {
        if (!monitoring(ctx) || updatedAt(ctx) != planVersion || PersonalCoachMemory.version(ctx) != contextVersion || !AiKeyStore.readConsent(ctx) ||
            !ChatGptCoachClient.selected(ctx) || !com.otidotid.alke.ui.AlkePrefs.coachEnabled(ctx)) return
        check(prefs(ctx).edit().putString("review", review.take(48000))
            .putString("review_at", ZonedDateTime.now().toString()).putString("review_context", contextVersion)
            .putString("monitor_status", if (weekly) "Daily and weekly review completed" else "Daily review completed")
            .apply { if (weekly) putString("weekly_at", today.toString()) }.commit())
        changed()
    }
    const val REVIEW_QUESTION = "Review my saved training plan against my recent actual workouts, recovery, sleep, HRV, resting heart rate and training load. Compare planned versus completed sessions, explain uncertainty and recommend any needed adjustment. Do not assume missing data is zero."
}

package com.otidotid.alke.ai

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.data.PersonalBackupBootstrap
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.ui.AlkePrefs
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

internal object PersonalCoachMonitoringPolicy {
    fun due(today: LocalDate, last: String?): Boolean =
        last?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { today.isAfter(it) } ?: true
    fun weeklyDue(today: LocalDate, last: String?): Boolean =
        last?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { ChronoUnit.DAYS.between(it, today) >= 7 } ?: true
}

internal object PersonalCoachMonitorScheduler {
    private const val WORK = "alke_personal_chatgpt_review"
    fun setEnabled(ctx: Context, enabled: Boolean) {
        if (enabled) require(ChatGptCoachClient.selected(ctx) && AiKeyStore.readConsent(ctx) &&
            AlkePrefs.coachEnabled(ctx) && PersonalCoachPlan.read(ctx).isNotBlank()) {
            "Connect ChatGPT, authorize data sharing and save a plan first."
        }
        PersonalCoachPlan.setMonitoring(ctx, enabled)
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (enabled) {
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PersonalCoachReviewWorker>(24, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build())
        } else {
            wm.cancelUniqueWork(WORK)
        }
    }
}

/** Default off; only the wearer can authorize daily background inference. Never changes a saved plan. */
class PersonalCoachReviewWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        fun allowed() = PersonalCoachPlan.monitoring(ctx) && AiKeyStore.readConsent(ctx) &&
            AlkePrefs.coachEnabled(ctx) && ChatGptCoachClient.selected(ctx) && ChatGptCoachClient.connected(ctx)
        if (!allowed() || PersonalBackupBootstrap.needsInitialRestore(ctx)) return Result.success()
        val app = ctx as? AlkeApplication ?: return Result.success()
        val planVersion = PersonalCoachPlan.updatedAt(ctx)
        val memoryVersion = PersonalCoachMemory.version(ctx)
        if (planVersion.isBlank()) return Result.success()
        val today = LocalDate.now()
        if (!PersonalCoachPlan.reserve(ctx, today)) return Result.success()
        val weekly = PersonalCoachPlan.weeklyDue(ctx, today)
        fun stillAllowed() = allowed() && PersonalCoachPlan.updatedAt(ctx) == planVersion && PersonalCoachMemory.version(ctx) == memoryVersion
        if (!stillAllowed()) return Result.success()
        PersonalCoachPlan.status(ctx, "Review in progress")
        try {
            val coach = AiCoach(WhoopRepository.from(ctx), activeStrapId = { app.activeDeviceId })
            val question = PersonalCoachPlan.REVIEW_QUESTION +
                if (weekly) " Include a weekly comparison using the last 7 days. Propose a revised future schedule if needed."
                else " Focus on today and yesterday; flag any change needed to the next planned session."
            val review = coach.chatChatGpt(ctx, listOf(ChatMsg(role = "user", text = question)), ::stillAllowed)
            if (stillAllowed()) PersonalCoachPlan.saveReview(ctx, planVersion, today, weekly, review, memoryVersion)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            if (stillAllowed()) PersonalCoachPlan.status(ctx, "Review unavailable. Check ChatGPT connection and plan usage. No automatic retry today.")
        }
        return Result.success()
    }
}

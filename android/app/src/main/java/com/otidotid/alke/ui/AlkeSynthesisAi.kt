package com.otidotid.alke.ui

import android.content.Context
import com.otidotid.alke.ai.CloudCoachClient
import com.otidotid.alke.ai.CloudCoachHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Shared bridge from the original ALKE Synthesis signals to ALKE's opt-in AI Coach.
 *
 * Does not score or modify health data. The existing Synthesis rule remains the offline
 * fallback. Health signals are sent to the configured provider ONLY with explicit consent,
 * Coach enabled, and signals permission. Same-day identical inputs reuse the stored result.
 */
internal object AlkeSynthesisAi {
    private const val PREFS = "alke_synthesis_ai"
    private const val KEY_SIGNATURE = "alke_signature"
    private const val KEY_TEXT = "alke_last_valid"

    fun clean(text: String): String =
        text.replace(Regex("""[*_#`>]"""), "")
            .replace(Regex("""(?i)this advice is informational[^.]*\."""), "")
            .replace(Regex("""(?i)this is not medical advice[^.]*\."""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

    // Never cut a word or discard a complete recommendation at a display character limit.
    internal fun focusText(text: String): String {
        val s = text.trim()
        if (s.isEmpty()) return ""
        val boundaries = Regex("""[.!?。！？]+["”’)]*(?=\s|$)""").findAll(s).toList()
        val end = boundaries.lastOrNull()?.range?.last ?: return ""
        return s.substring(0, end + 1)
    }

    private const val KEY_NEXT_REQUEST_AT = "next_request_at_v677"
    private const val MIN_REQUEST_INTERVAL_MS = 60_000L
    private const val MAX_ATTEMPTS = 1
    private val requestMutex = Mutex()

    private fun integer(value: Double?): String =
        value?.takeIf(Double::isFinite)?.roundToInt()?.toString() ?: "unavailable"

    private fun decimal(value: Double?): String =
        value?.takeIf(Double::isFinite)?.let { String.format(Locale.US, "%.1f", it) } ?: "unavailable"

    internal fun signature(strap: String, dayKey: String?, charge: Double?, effort: Double?, rest: Double?): String =
        listOf("today-focus-v726", strap, dayKey ?: "-", integer(charge), decimal(effort), integer(rest)).joinToString("|")

    internal fun retryDelay(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return (prefs.getLong(KEY_NEXT_REQUEST_AT, 0L) - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    suspend fun generate(
        context: Context,
        vm: AppViewModel,
        scope: SummaryScope,
        dayKey: String,
        charge: Double?,
        effort: Double?,
        rest: Double?,
        readiness: String = "",
    ): String? = requestMutex.withLock {
        val strap = scope.strap
        fun current() = scope.current(context, vm, focus = true) && dayKey == scope.day
        if (!current() || listOf(charge, effort, rest).none { it?.isFinite() == true }) return@withLock null

        val plan = com.otidotid.alke.ai.RunnaSync.context(context)
        val training = com.otidotid.alke.ai.TrainingEvidence.today(context)
        val planContext = if (plan.isBlank()) "" else " Readiness=" + readiness + ". " + plan
        val signature = signature(strap, dayKey, charge, effort, rest) + "|" + training.hashCode() + "|" + planContext.hashCode()
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SIGNATURE, null) == signature &&
            AiSummarySnapshot.read(prefs.all, scope, true, System.currentTimeMillis()) != null) {
            prefs.getString(KEY_TEXT, null)?.takeIf { it.isNotBlank() }?.let { return@withLock it }
        }

        val readings = "Charge=${integer(charge)}, Effort=${decimal(effort)}, Rest=${integer(rest)}"
        // Preserve the exact legacy router prefix, but send only this module's current data.
        val prompt = "Create a concise ALKE Today's Focus insight from the latest Synthesis health recap. " +
            readings + "." + " Use the current health context available with this request, including recorded workouts, their distance/pace, and the available Runna plan. Never prescribe a locally completed session again. " +
            "Write two complete short sentences, under 45 words total. Give one observation and one practical action. Avoid unsupported physiological explanations. " +
            "Do not diagnose, invent readings, add headings, bullets, or Markdown."
        val cloud = CloudCoachClient()
        if (!cloud.configured) return@withLock null

        for (attempt in 0 until MAX_ATTEMPTS) {
            // Persist cooldown across navigation, changed inputs and process restarts.
            val waitMs = retryDelay(context)
            if (waitMs > 0) return@withLock null
            currentCoroutineContext().ensureActive()
            if (!current()) return@withLock null
            val module = com.otidotid.alke.ai.AutomaticAiBudget.Module.FOCUS
            if (com.otidotid.alke.ai.AutomaticAiBudget.remaining(context,module) > 0) return@withLock null
            try {
                if (plan.isNotEmpty() && com.otidotid.alke.ai.RunnaSync.context(context) != plan) return@withLock null
                val answer = cloud.ask(
                    context = context,
                    conversationId = null,
                    question = prompt,
                    recentMessages = emptyList(),
                    healthContext = readings + "\n" + training + "\n" + planContext,
                    systemPrompt = "ALKE Today's Focus: use only the explicit current readings and recorded workouts/plan evidence; do not repeat a locally completed session or invent values. Give concise plain-text interpretation and one practical action.",
                    isolatedContext = true,
                    beforeDispatch = {
                        current() && (plan.isEmpty() || com.otidotid.alke.ai.RunnaSync.context(context) == plan) &&
                            com.otidotid.alke.ai.AutomaticAiBudget.reserve(context,module)
                    },
                ).answer
                currentCoroutineContext().ensureActive()
                if (!current()) return@withLock null
                val cleaned = focusText(clean(answer)).takeIf { it.isNotBlank() } ?: return@withLock null
                // Old/out-of-date results never overwrite a fresh snapshot after cancellation.
                prefs.edit().putString(KEY_SIGNATURE, signature).putString(KEY_TEXT, cleaned).stampSummary(scope).apply()
                return@withLock cleaned
            } catch (_: com.otidotid.alke.ai.CloudRequestDeferred) {
                return@withLock null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: CloudCoachHttpException) {
                // Retry only transient errors, honor server cooldown instead of flooding Groq.
                val backoff = if (attempt == 0) MIN_REQUEST_INTERVAL_MS else 120_000L
                val retryMs = error.retryAfterSeconds?.coerceIn(1L, 31_536_000L)?.times(1000L) ?: backoff
                if (error.retryable) {
                    val until = System.currentTimeMillis() + maxOf(backoff, retryMs)
                    prefs.edit().putLong(KEY_NEXT_REQUEST_AT, maxOf(until, prefs.getLong(KEY_NEXT_REQUEST_AT, 0L))).apply()
                } else return@withLock null
            } catch (_: IOException) {
                val until = System.currentTimeMillis() + if (attempt == 0) MIN_REQUEST_INTERVAL_MS else 120_000L
                prefs.edit().putLong(KEY_NEXT_REQUEST_AT, maxOf(until, prefs.getLong(KEY_NEXT_REQUEST_AT, 0L))).apply()
            }
        }
        null
    }
}

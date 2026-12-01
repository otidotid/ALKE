package com.otidotid.alke.notif

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.R
import com.otidotid.alke.analytics.HydrationStore
import com.otidotid.alke.data.FoodIntakeRepository
import com.otidotid.alke.data.PersonalBackupBootstrap
import com.otidotid.alke.ui.AlkePrefs
import com.otidotid.alke.ui.JOURNAL_DEVICE_ID
import com.otidotid.alke.ui.MainActivity
import com.otidotid.alke.widget.WidgetNavigation
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** Read-only reminders: no scoring, logging mutations, cloud requests or extra app settings. */
class SmartReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val prefs get() = applicationContext.getSharedPreferences("alke_smart_reminder_state", Context.MODE_PRIVATE)

    override suspend fun doWork(): Result {
        if (PersonalBackupBootstrap.needsInitialRestore(applicationContext)) return Result.success()
        val manager = NotificationManagerCompat.from(applicationContext)
        if (!manager.areNotificationsEnabled()) return Result.success()
        val now = ZonedDateTime.now()
        val day = now.toLocalDate()
        val snoozed = inputData.getString("slot")
        val slots = if (snoozed != null) {
            val slot = SmartReminderPolicy.slots.firstOrNull { it.minute.toString() == snoozed } ?: return Result.success()
            val scheduledDay = inputData.getString("day")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return Result.success()
            if (!SmartReminderPolicy.snoozeValid(slot, scheduledDay, day, now.toLocalTime())) return Result.success()
            listOf(slot)
        } else SmartReminderPolicy.due(now.toLocalTime())
        val app = applicationContext as AlkeApplication
        for (slot in slots) {
            val key = SmartReminderPolicy.key(day, slot)
            if (snoozed == null && prefs.getBoolean("done:$key", false)) continue
            if (snoozed != null && (!prefs.getBoolean("posted:$key", false) || prefs.getBoolean("snoozed:$key", false))) continue
            try {
                val enabled = when (slot.kind) {
                    SmartReminderPolicy.Kind.HYDRATION -> AlkePrefs.hydrationTracking(applicationContext)
                    SmartReminderPolicy.Kind.JOURNAL -> AlkePrefs.journalReminderEnabled(applicationContext)
                    SmartReminderPolicy.Kind.FOOD -> true
                }
                if (!enabled) continue
                var hydrationTotal: Double? = null
                val logged = when (slot.kind) {
                    SmartReminderPolicy.Kind.HYDRATION -> {
                        val total = HydrationStore.total(app.repository, now.toEpochSecond())
                        if (!total.isFinite()) continue
                        hydrationTotal = total
                        // Day totals lack individual timestamps. Compare with the preceding
                        // checkpoint; if it was missed, any existing total suppresses the nudge.
                        val prior = SmartReminderPolicy.slots.firstOrNull {
                            it.kind == slot.kind && it.minute == slot.previousMinute
                        }
                        val previousKey = prior?.let { "water:" + SmartReminderPolicy.key(day, it) }
                        val baseline = if (previousKey != null && prefs.contains(previousKey))
                            Double.fromBits(prefs.getLong(previousKey, 0L)) else null
                        SmartReminderPolicy.hydrationLogged(total, baseline)
                    }
                    SmartReminderPolicy.Kind.FOOD -> {
                        val start = day.atStartOfDay(now.zone).plusMinutes(slot.previousMinute.toLong()).toEpochSecond()
                        val entries = FoodIntakeRepository.get(applicationContext).entriesForDay(day.toString())
                        SmartReminderPolicy.foodLogged(entries.map { it.consumedAt }, start, now.toEpochSecond())
                    }
                    SmartReminderPolicy.Kind.JOURNAL ->
                        app.repository.journal(JOURNAL_DEVICE_ID, day.toString(), day.toString()).isNotEmpty()
                }
                if (!logged) post(slot, day, allowSnooze = snoozed == null)
                // The original checkpoint is retained across snooze; a late drink can suppress the repeat.
                val edit = prefs.edit()
                if (snoozed == null) {
                    hydrationTotal?.let { edit.putLong("water:$key", it.toBits()) }
                    edit.putBoolean("done:$key", true).putBoolean("posted:$key", !logged)
                } else {
                    hydrationTotal?.let { edit.putLong("water:$key", it.toBits()) }
                    edit.putBoolean("snoozed:$key", true)
                }
                edit.apply()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A failed read is not proof of missing data; suppress and retry next periodic wake.
            }
        }
        // Bound private bookkeeping; the original health and food stores are never touched.
        val prefix = day.minusDays(1).toString()
        val cleanup = prefs.edit()
        prefs.all.keys.filter { k -> k.substringAfter(':').take(10) < prefix }.forEach { cleanup.remove(it) }
        cleanup.apply()
        return Result.success()
    }

    @SuppressLint("MissingPermission")
    private fun post(slot: SmartReminderPolicy.Slot, day: LocalDate, allowSnooze: Boolean) {
        val context = applicationContext
        val (title, action, label) = when (slot.kind) {
            SmartReminderPolicy.Kind.HYDRATION -> Triple("Have you logged your hydration?", WidgetNavigation.ACTION_HYDRATION, "Log Water")
            SmartReminderPolicy.Kind.FOOD -> Triple("Have you logged your food intake?", WidgetNavigation.ACTION_FOOD, "Log Food")
            SmartReminderPolicy.Kind.JOURNAL -> Triple("Have you logged today's journal?", WidgetNavigation.ACTION_JOURNAL, "Open Journal")
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Logging reminders", NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val id = notificationId(slot)
        val open = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(title)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, label, open)
        if (allowSnooze) {
            val snooze = PendingIntent.getBroadcast(context, id, Intent(context, SmartReminderSnoozeReceiver::class.java).apply {
                putExtra("slot", slot.minute.toString())
                putExtra("day", day.toString())
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(0, "Snooze 30 min", snooze)
        }
        NotificationManagerCompat.from(context).notify(id, builder.build())
    }

    companion object {
        private const val CHANNEL = "alke_logging_reminders"
        private const val WORK = "alke.loggingReminders"
        internal fun notificationId(slot: SmartReminderPolicy.Slot) = 4700 + slot.minute
        fun ensureScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<SmartReminderWorker>(15L, TimeUnit.MINUTES).build()
            runCatching { WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request) }
        }
        internal fun snooze(context: Context, slot: SmartReminderPolicy.Slot, day: LocalDate) {
            val request = OneTimeWorkRequestBuilder<SmartReminderWorker>()
                .setInitialDelay(30L, TimeUnit.MINUTES)
                .setInputData(workDataOf("slot" to slot.minute.toString(), "day" to day.toString()))
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "$WORK.snooze.${SmartReminderPolicy.key(day, slot)}", ExistingWorkPolicy.KEEP, request)
            NotificationManagerCompat.from(context).cancel(notificationId(slot))
        }
    }
}

class SmartReminderSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val slot = SmartReminderPolicy.slots.firstOrNull { it.minute.toString() == intent.getStringExtra("slot") } ?: return
        val day = intent.getStringExtra("day")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return
        val now = ZonedDateTime.now()
        if (!SmartReminderPolicy.snoozeValid(slot, day, now.toLocalDate(), now.toLocalTime())) return
        SmartReminderWorker.snooze(context, slot, day)
    }
}

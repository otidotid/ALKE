package com.otidotid.alke.ai

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.otidotid.alke.R
import com.otidotid.alke.ui.AlkePrefs
import com.otidotid.alke.ui.MainActivity
import java.time.ZonedDateTime
import java.time.LocalTime
import java.util.Locale

/** One independent daily local reminder, never a wake alarm or a background AI request. */
internal object TrainingBlockReminder {
    private const val CHANNEL = "alke_training_block_reminder"
    private const val ID = 71841
    private const val ACTION = "com.otidotid.alke.TRAINING_BLOCK_REMINDER"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("training_block_reminder", Context.MODE_PRIVATE)
    fun minute(c: Context): Int = prefs(c).getInt("minute", -1)
    fun label(minute: Int): String = String.format(Locale.US, "%02d:%02d", minute / 60, minute % 60)
    fun next(now: ZonedDateTime, minute: Int): ZonedDateTime {
        require(minute in 0..1439)
        var slot = now.toLocalDate().atTime(LocalTime.of(minute/60, minute%60)).atZone(now.zone)
        if (!slot.isAfter(now)) slot = now.toLocalDate().plusDays(1).atTime(LocalTime.of(minute/60, minute%60)).atZone(now.zone)
        return slot
    }
    private fun alarms(c: Context) = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun pending(c: Context) = PendingIntent.getBroadcast(c, ID,
        Intent(c, TrainingBlockReminderReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun channel(c: Context) {
        manager(c).createNotificationChannel(NotificationChannel(CHANNEL, "Training block reminder", NotificationManager.IMPORTANCE_DEFAULT))
    }
    fun notificationsAllowed(c: Context): Boolean {
        channel(c)
        return NotificationManagerCompat.from(c).areNotificationsEnabled() &&
            manager(c).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    fun exactAllowed(c: Context): Boolean = Build.VERSION.SDK_INT < 31 || alarms(c).canScheduleExactAlarms()
    @Synchronized fun set(c: Context, minute: Int): Boolean {
        require(minute in 0..1439)
        if (!prefs(c).edit().putInt("minute", minute).remove("last_day").commit()) return false
        return try { rearm(c); true } catch (_: Exception) {
            prefs(c).edit().remove("minute").commit()
            alarms(c).cancel(pending(c))
            false
        }
    }
    @Synchronized fun stop(c: Context): Boolean {
        if (!prefs(c).edit().remove("minute").remove("last_day").commit()) return false
        alarms(c).cancel(pending(c))
        NotificationManagerCompat.from(c).cancel(ID)
        return true
    }
    @SuppressLint("ScheduleExactAlarm")
    @Synchronized fun rearm(c: Context) {
        val m = minute(c)
        val alarm = alarms(c)
        val pi = pending(c)
        alarm.cancel(pi)
        if (m !in 0..1439 || !AlkePrefs.coachEnabled(c)) return
        val whenMs = next(ZonedDateTime.now(), m).toInstant().toEpochMilli()
        if (exactAllowed(c)) {
            try { alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pi); return }
            catch (_: SecurityException) { /* inexact fallback */ }
        }
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pi)
    }
    @SuppressLint("MissingPermission")
    @Synchronized fun deliver(c: Context) {
        val m = minute(c)
        if (m !in 0..1439 || !AlkePrefs.coachEnabled(c)) return
        try {
            val now = ZonedDateTime.now()
            val day = now.toLocalDate().toString()
            if (prefs(c).getString("last_day","") == day || now.hour * 60 + now.minute < m ||
                now.hour * 60 + now.minute - m > 180 || !notificationsAllowed(c)) return
            val hasBlock = PersonalCoachMemory.block(c).isNotBlank()
            val body = if (hasBlock) "Review your active training block and readiness before today's training."
                else "Open Coach to prepare or save your training block."
            val open = PendingIntent.getActivity(c, ID, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_heart)
                .setContentTitle("ALKE · Training Block")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(open).setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setCategory(NotificationCompat.CATEGORY_REMINDER).build()
            NotificationManagerCompat.from(c).notify(ID,notification)
            prefs(c).edit().putString("last_day",day).apply()
        } finally { rearm(c) }
    }
    fun handle(c: Context, action: TrainingReminderCommand.Action): String = when (action) {
        is TrainingReminderCommand.Action.Daily -> {
            if (!set(c, action.minute)) "Reminder belum berhasil dijadwalkan."
            else "Reminder training block dijadwalkan setiap hari pukul " + label(action.minute) + " waktu lokal HP." +
                (if (!notificationsAllowed(c)) " Aktifkan notifikasi ALKE di pengaturan Android agar muncul." else "") +
                (if (!exactAllowed(c)) " Android dapat menunda notifikasi; izin alarm tepat waktu belum aktif." else "")
        }
        TrainingReminderCommand.Action.Stop -> if (stop(c)) "Reminder training block sudah dihentikan." else "Reminder belum berhasil dihentikan."
        TrainingReminderCommand.Action.NeedTime -> "Reminder training block mendukung jadwal harian. Sebutkan waktu yang jelas, misalnya setiap hari jam 04:00 atau jam 4 pagi."
    }
    fun isDelivery(action: String?) = action == ACTION
}
class TrainingBlockReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        runCatching {
            if (TrainingBlockReminder.isDelivery(intent?.action)) TrainingBlockReminder.deliver(context)
            else if (intent?.action in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_MY_PACKAGE_REPLACED,
                "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED")) TrainingBlockReminder.rearm(context)
        }
    }
}

package com.otidotid.alke.ai

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.otidotid.alke.R
import com.otidotid.alke.data.SecurePrefs
import com.otidotid.alke.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Independent local reminders: multiple one-shot and recurring entries; no inference at delivery. */
internal object TrainingBlockReminder {
    private const val CHANNEL = "alke_coach_reminders"
    private const val ACTION = "com.otidotid.alke.TRAINING_BLOCK_REMINDER"
    private const val MAX = 100
    private const val GRACE = 3L*60*60*1000
    private fun prefs(c: Context) = SecurePrefs.of(c.applicationContext,"alke_coach_reminders_v2")
    private data class Item(val id:String,val title:String,val due:Long,val minute:Int,val repeatDay:Int)
    private fun read(c:Context):List<Item> {
        val a=JSONArray(prefs(c).getString("items","[]"))
        return (0 until a.length()).map { i ->
            val x=a.getJSONObject(i)
            Item(x.getString("id"),x.getString("title"),x.getLong("due"),x.getInt("minute"),x.getInt("repeat"))
        }
    }
    private fun write(c:Context, items:List<Item>):Boolean {
        val a=JSONArray()
        items.forEach { x -> a.put(JSONObject().put("id",x.id).put("title",x.title).put("due",x.due)
            .put("minute",x.minute).put("repeat",x.repeatDay)) }
        return prefs(c).edit().putString("items",a.toString()).commit()
    }
    @Synchronized fun privateBackup(c:Context):JSONArray = JSONArray(prefs(c).getString("items","[]"))
    @Synchronized fun restorePrivate(c:Context,a:JSONArray):Boolean {
        if(a.length()>MAX) return false
        val items=runCatching {
            (0 until a.length()).map { i ->
                val j=a.getJSONObject(i)
                val id=j.getString("id")
                require(UUID.fromString(id).toString()==id)
                val title=j.getString("title")
                require(title.length in 1..240)
                val due=j.getLong("due"); val minute=j.getInt("minute"); val repeat=j.getInt("repeat")
                require(due>0L && minute in 0..1439 && repeat in 0..8)
                Item(id,title,due,minute,repeat)
            }.also { list -> require(list.map { it.id }.distinct().size==list.size) }
        }.getOrNull() ?: return false
        val old=read(c)
        val now=System.currentTimeMillis()
        if(!write(c,items.filter { it.repeatDay!=0 || it.due>now })) return false
        old.forEach { alarms(c).cancel(pending(c,it.id)); manager(c).cancel(it.id,0) }
        rearm(c)
        return true
    }
    fun count(c:Context):Int = runCatching { read(c).size }.getOrDefault(0)
    fun next(now:ZonedDateTime,minute:Int,repeatDay:Int=8):ZonedDateTime {
        require(minute in 0..1439 && repeatDay in 1..8)
        var day=now.toLocalDate()
        repeat(8) {
            val slot=day.atTime(LocalTime.of(minute/60,minute%60)).atZone(now.zone)
            if (slot.isAfter(now) && (repeatDay==8 || day.dayOfWeek.value==repeatDay)) return slot
            day=day.plusDays(1)
        }
        error("No next occurrence")
    }
    private fun alarms(c:Context)=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private fun manager(c:Context)=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun pending(c:Context,id:String)=PendingIntent.getBroadcast(c,0,
        Intent(c,TrainingBlockReminderReceiver::class.java).setAction(ACTION)
            .setData(Uri.parse("alke-reminder://local/"+id)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun channel(c:Context) {
        manager(c).createNotificationChannel(NotificationChannel(CHANNEL,"ALKE Reminders",NotificationManager.IMPORTANCE_DEFAULT))
    }
    private fun notificationsAllowed(c:Context):Boolean {
        channel(c)
        return NotificationManagerCompat.from(c).areNotificationsEnabled() &&
            manager(c).getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
    }
    private fun exactAllowed(c:Context)=Build.VERSION.SDK_INT<31 || alarms(c).canScheduleExactAlarms()
    @SuppressLint("ScheduleExactAlarm")
    private fun schedule(c:Context,x:Item):Boolean {
        val a=alarms(c); val pi=pending(c,x.id)
        val whenMs=maxOf(x.due,System.currentTimeMillis()+1000)
        if(exactAllowed(c)) try { a.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,whenMs,pi); return true }
        catch(_:SecurityException) { /* inexact fallback */ }
        a.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,whenMs,pi)
        return false
    }
    private fun time(c:Context,x:Item):String {
        val z=Instant.ofEpochMilli(x.due).atZone(java.time.ZoneId.systemDefault())
        val f=z.format(DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm",Locale("id","ID")))
        return when(x.repeatDay) {
            0 -> f
            8 -> "setiap hari "+z.format(DateTimeFormatter.ofPattern("HH:mm"))
            else -> "setiap "+z.format(DateTimeFormatter.ofPattern("EEEE, HH:mm",Locale("id","ID")))
        }
    }
    @Synchronized private fun create(c:Context,a:TrainingReminderCommand.Action.Create):String {
        val now=ZonedDateTime.now()
        val due=when {
            a.relativeMinutes!=null -> now.plusMinutes(a.relativeMinutes).toInstant().toEpochMilli()
            a.repeatDay!=0 -> next(now,a.minute,a.repeatDay).toInstant().toEpochMilli()
            else -> (a.date ?: now.toLocalDate()).atTime(a.minute/60,a.minute%60).atZone(now.zone).toInstant().toEpochMilli()
        }
        if(due<=now.toInstant().toEpochMilli()) return "Waktu reminder sudah lewat. Tentukan waktu berikutnya."
        val old=read(c)
        val duplicate=old.firstOrNull { it.title.equals(a.title,true) && it.repeatDay==a.repeatDay &&
            (if(a.repeatDay==0) it.due==due else it.minute==a.minute) }
        if(duplicate!=null) return "Reminder sudah ada: "+duplicate.title+" — "+time(c,duplicate)+"."
        if(old.size>=MAX) return "Batas 100 reminder aktif tercapai. Hapus reminder yang tidak diperlukan."
        val item=Item(UUID.randomUUID().toString(),a.title,due,a.minute,a.repeatDay)
        if(!write(c,old+item)) return "Reminder belum tersimpan."
        val exact=try { schedule(c,item) } catch(_:Exception) {
            write(c,old); alarms(c).cancel(pending(c,item.id)); return "Reminder belum berhasil dijadwalkan."
        }
        return "Oke, saya ingatkan "+item.title+" — "+time(c,item)+" (waktu lokal HP)."+
            (if(!notificationsAllowed(c)) " Aktifkan notifikasi ALKE agar pengingat muncul." else "")+
            (if(!exact) " Android dapat menunda pengingat karena izin alarm tepat waktu belum aktif." else "")
    }
    @Synchronized private fun stop(c:Context,title:String?):String {
        val old=read(c)
        val matches=if(title==null) old else old.filter {
            it.title.equals(title,true) || it.id.take(8).equals(title,true)
        }
        if(matches.isEmpty()) return "Reminder tidak ditemukan. Ketik 'list reminder' untuk melihat jadwal aktif."
        if(title!=null && matches.size>1) return "Ada beberapa reminder dengan nama itu. Ketik 'list reminder', lalu batalkan menggunakan ID."
        if(!write(c,old-matches.toSet())) return "Reminder belum dibatalkan."
        matches.forEach { alarms(c).cancel(pending(c,it.id)); manager(c).cancel(it.id,0) }
        return if(title==null) "Semua reminder ALKE dibatalkan." else "Reminder "+matches.single().title+" dibatalkan."
    }
    @Synchronized private fun reschedule(c:Context,a:TrainingReminderCommand.Action.Reschedule):String {
        val old=read(c)
        val matches=old.filter { it.title.equals(a.target,true) || it.id.take(8).equals(a.target,true) }
        val item=matches.singleOrNull() ?: return "Pilih satu reminder melalui nama atau ID dari list reminder."
        val now=ZonedDateTime.now()
        val v=a.replacement
        val repeat=if(a.keepRecurrence) item.repeatDay else if(v.relativeMinutes!=null || v.date!=null) 0 else v.repeatDay
        val due=when {
            v.relativeMinutes!=null -> now.plusMinutes(v.relativeMinutes).toInstant().toEpochMilli()
            repeat!=0 -> next(now,v.minute,repeat).toInstant().toEpochMilli()
            else -> (v.date?:now.toLocalDate()).atTime(v.minute/60,v.minute%60).atZone(now.zone).toInstant().toEpochMilli()
        }
        if(due<=now.toInstant().toEpochMilli()) return "Waktu sudah lewat."
        val updated=item.copy(due=due,minute=v.minute,repeatDay=repeat)
        if(!write(c,old.map { if(it.id==item.id) updated else it })) return "Reminder belum diubah."
        val exact=try { schedule(c,updated) } catch(_:Exception) {
            write(c,old); runCatching { schedule(c,item) }; return "Reminder belum berhasil diubah."
        }
        return "Reminder "+item.title+" diubah ke "+time(c,updated)+"."+
            (if(!notificationsAllowed(c)) " Aktifkan notifikasi ALKE." else "")+
            (if(!exact) " Android dapat menunda pengingat." else "")
    }
    @Synchronized private fun list(c:Context):String {
        val entries=read(c).sortedBy { it.due }
        if(entries.isEmpty()) return "Belum ada reminder aktif."
        return "Reminder aktif:\n"+entries.joinToString("\n") { "- "+it.title+" — "+time(c,it)+" [ID "+it.id.take(8)+"]" }
    }
    /** Re-arm after boot, clock/timezone change or app update. Recurring times follow local wall time;
     * one-shot reminders retain the selected instant. Late one-shots over 3 hours are expired. */
    @Synchronized fun rearm(c:Context) {
        val now=ZonedDateTime.now(); val ms=now.toInstant().toEpochMilli()
        val old=read(c)
        val keep=old.mapNotNull { x ->
            when {
                x.repeatDay==0 && x.due<ms-GRACE -> null
                x.repeatDay==0 -> x
                x.due in (ms-GRACE)..ms -> x // retain due occurrence during a restart
                else -> x.copy(due=next(now,x.minute,x.repeatDay).toInstant().toEpochMilli())
            }
        }
        if(!write(c,keep)) return
        (old.map { it.id }-keep.map { it.id }.toSet()).forEach { alarms(c).cancel(pending(c,it)) }
        keep.forEach { schedule(c,it) }
    }
    @SuppressLint("MissingPermission")
    @Synchronized fun deliver(c:Context,id:String) {
        val old=read(c); val item=old.firstOrNull { it.id==id } ?: return
        val now=ZonedDateTime.now(); val ms=now.toInstant().toEpochMilli()
        if(ms+1000<item.due) { schedule(c,item); return }
        val following=if(item.repeatDay==0) null else item.copy(due=next(now,item.minute,item.repeatDay).toInstant().toEpochMilli())
        val updated=old.filterNot { it.id==id }+listOfNotNull(following)
        if(!write(c,updated)) return
        if(following!=null) schedule(c,following)
        if(ms-item.due>GRACE || !notificationsAllowed(c)) return
        val open=PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java)
            .setData(Uri.parse("alke-reminder://open/"+id))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n=NotificationCompat.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle("ALKE Reminder").setContentText(item.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.title))
            .setContentIntent(open).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_REMINDER).build()
        manager(c).notify(id,0,n)
    }
    fun handle(c:Context,action:TrainingReminderCommand.Action):String = try {
        when(action) {
            is TrainingReminderCommand.Action.Create -> create(c,action)
            is TrainingReminderCommand.Action.Stop -> stop(c,action.title)
            is TrainingReminderCommand.Action.Reschedule -> reschedule(c,action)
            TrainingReminderCommand.Action.ListAll -> list(c)
            is TrainingReminderCommand.Action.NeedTime -> action.message
        }
    } catch(_:Exception) { "Reminder tidak dapat diproses. Coba lagi." }
    fun isDelivery(action:String?)=action==ACTION
}
class TrainingBlockReminderReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent?) {
        runCatching {
            if(TrainingBlockReminder.isDelivery(intent?.action)) {
                intent?.data?.lastPathSegment?.let { TrainingBlockReminder.deliver(context,it) }
            } else if(intent?.action in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_MY_PACKAGE_REPLACED,
                "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED")) TrainingBlockReminder.rearm(context)
            Unit
        }
    }
}

package com.otidotid.alke.ai

import android.app.*
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.R
import com.otidotid.alke.data.SecurePrefs
import com.otidotid.alke.ui.AlkePrefs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.time.*
import java.util.concurrent.TimeUnit

internal object RunnaSync {
    private const val SYNC="runna.calendar.refresh"
    private const val PING="runna.calendar.notify"
    private const val CHANNEL="alke_runna_plan"
    private val lock=Mutex()
    val revision=MutableStateFlow(0L)
    private fun prefs(c:Context)=SecurePrefs.of(c.applicationContext,"alke_runna_private_v1")
    data class State(val entries:List<RunnaCalendar.Entry> = emptyList(),val updated:Long=0,
        val share:Boolean=false,val remind:Boolean=false,val lead:Int=30,val error:String="") {
        val connected get()=updated>0
        val stale get()=System.currentTimeMillis()-updated>86400000L
    }
    fun read(c:Context):State {
        val p=prefs(c)
        val body=p.getString("calendar",null) ?: return State()
        return State(RunnaCalendar.parse(body,ZoneId.systemDefault()),p.getLong("time",0L),
            p.getBoolean("share",false),p.getBoolean("remind",false),p.getInt("lead",30),p.getString("error","").orEmpty())
    }
    fun sharing(c:Context) = prefs(c).getBoolean("share",false)
    fun blocked(c:Context,s:State):String? = when {
        !s.connected -> "Calendar disconnected"
        !s.share -> "Enable Use plan in AI Coach in Data Sources → Runna"
        !AlkePrefs.coachEnabled(c) || !AiKeyStore.readConsent(c) -> "Coach data sharing is off"
        !AlkePrefs.coachSignals(c) -> "Enable Share on-device signals in Coach settings"
        s.stale || s.error.isNotBlank() -> "Calendar out of date · Sync now in Data Sources → Runna"
        else -> null
    }
    suspend fun refreshForQuestion(c:Context,question:String) {
        if(!RunnaCalendar.trainingQuestion(question)) return
        try {
            withContext(Dispatchers.IO) {
                val state=read(c)
                if(state.connected && state.share && AiKeyStore.readConsent(c) && AlkePrefs.coachEnabled(c) &&
                    AlkePrefs.coachSignals(c) && (state.error.isNotBlank() || System.currentTimeMillis()-state.updated>900000L)) sync(c)
            }
        } catch(e:CancellationException){ throw e } catch(_:Exception){ /* use normal calendar checks */ }
    }
    suspend fun context(c:Context, enabled:Boolean=true):String = withContext(Dispatchers.IO) {
        if(!enabled || !AiKeyStore.readConsent(c) || !AlkePrefs.coachEnabled(c) || !AlkePrefs.coachSignals(c)) return@withContext ""
        try {
            val p=prefs(c)
            if(!p.getBoolean("share",false)) return@withContext ""
            val state=read(c)
            if(!state.connected || state.stale || state.error.isNotBlank()) return@withContext ""
            val day=LocalDate.now()
            val matches=try {
                val app=c.applicationContext as AlkeApplication
                val rows=TrainingEvidence.rows(app,day.minusDays(6).atStartOfDay(ZoneId.systemDefault()).toEpochSecond(),
                    System.currentTimeMillis()/1000,500)
                RunnaCalendar.comparison(state.entries,rows)
            } catch(e:CancellationException){throw e} catch(_:Exception){emptyMap()}
            if(!p.getBoolean("share",false) || p.getLong("time",0L)!=state.updated ||
                !p.getString("error","").isNullOrBlank() || blocked(c,state)!=null) return@withContext ""
            RunnaCalendar.facts(state.entries,day,matches)
        } catch(e:CancellationException){throw e} catch(_:Exception){""}
    }

    private fun fetch(address:String):String {
        val url=address.trim().replaceFirst(Regex("^webcal://",RegexOption.IGNORE_CASE),"https://").toHttpUrl()
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port==443 && url.fragment==null)
        val http=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(20,TimeUnit.SECONDS).dns(object: okhttp3.Dns { override fun lookup(hostname:String):List<java.net.InetAddress> {
                return java.net.InetAddress.getAllByName(hostname).toList().also { ips ->
                    require(ips.isNotEmpty() && ips.none { ip -> ip.isLoopbackAddress || ip.isAnyLocalAddress ||
                        ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isMulticastAddress ||
                        (ip.address.size==16 && (ip.address[0].toInt() and 254)==252) })
                }
            }}).build()
        return http.newCall(Request.Builder().url(url).header("Accept","text/calendar, */*").build()).execute().use { r ->
            require(r.isSuccessful)
            val source=requireNotNull(r.body).source()
            require(!source.request(2_097_153L))
            source.readUtf8()
        }
    }
    suspend fun sync(c:Context, address:String?=null):String = withContext(Dispatchers.IO) {
        lock.withLock {
            val p=prefs(c)
            val existing=p.getString("url",null)
            val url=address?.trim() ?: existing ?: return@withLock ""
            val result=try {
                val body=fetch(url)
                RunnaCalendar.parse(body,ZoneId.systemDefault())
                currentCoroutineContext().ensureActive()
                val editor=p.edit()
                if(existing!=url) editor.clear()
                check(editor.putString("url",url).putString("calendar",body)
                    .putLong("time",System.currentTimeMillis()).remove("error").commit())
                schedule(c)
                ""
            } catch(e:CancellationException){throw e}
              catch(_:RunnaCalendar.Recurring){"Recurring rules unsupported. Use the direct Runna calendar."}
              catch(_:Exception){"Sync failed. Check your private Runna calendar link and connection."}
            if(result.isNotBlank() && url==existing) p.edit().putString("error",result).commit()
            revision.value++
            result
        }
    }
    private fun schedule(c:Context) {
        val wm=WorkManager.getInstance(c)
        wm.enqueueUniquePeriodicWork(SYNC,ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RunnaRefreshWorker>(3,TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        if(prefs(c).getBoolean("remind",false)) wm.enqueueUniquePeriodicWork(PING,ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RunnaAlertWorker>(15,TimeUnit.MINUTES).build())
        else wm.cancelUniqueWork(PING)
    }
    suspend fun options(c:Context,share:Boolean,remind:Boolean,lead:Int) = withContext(Dispatchers.IO) {
        lock.withLock {
            val p=prefs(c)
            if(p.contains("url")) {
                check(p.edit().putBoolean("share",share).putBoolean("remind",remind).putInt("lead",lead).commit())
                schedule(c); revision.value++
            }
        }
    }
    suspend fun disconnect(c:Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(prefs(c).edit().clear().commit())
            WorkManager.getInstance(c).apply { cancelUniqueWork(SYNC); cancelUniqueWork(PING) }
            NotificationManagerCompat.from(c).cancel(CHANNEL,727)
            revision.value++
        }
    }
    @android.annotation.SuppressLint("MissingPermission")
    suspend fun alert(c:Context)=lock.withLock {
        val s=read(c)
        if(!s.remind || s.stale || s.error.isNotBlank()) return@withLock
        val nm=NotificationManagerCompat.from(c)
        val manager=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Runna training",NotificationManager.IMPORTANCE_DEFAULT))
        if(!nm.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL)?.importance==0) return@withLock
        val p=prefs(c)
        val now=System.currentTimeMillis()/1000
        val sent=p.getStringSet("sent",emptySet()).orEmpty()
        val app=c.applicationContext as AlkeApplication
        val candidates=s.entries.filter { !it.done && !it.rest && it.id !in sent && now-it.due(s.lead) in 0L..1799L &&
            (it.allDay || now<it.at.toEpochSecond()) }
        if(candidates.isEmpty()) return@withLock
        val rows=TrainingEvidence.rows(app,now-86400,now,100)
        val matches=RunnaCalendar.comparison(candidates,rows)
        val due=candidates.filter { e -> matches[e.id]?.let { RunnaCalendar.completion(e,it)==RunnaCalendar.Completion.COMPLETED_LOCAL } != true }
        if(due.isEmpty()) return@withLock
        val charge=runCatching { app.repository.dayMerged(app.activeDeviceId,LocalDate.now().toString())?.recovery }.getOrNull()
        currentCoroutineContext().ensureActive()
        val message=due.joinToString(" · ") { e -> if(e.id in matches) "Review recorded activity before additional "+RunnaCalendar.summary(e) else e.time+" "+e.title } +
            (charge?.takeIf { it in 0.0..100.0 }?.let { " · Charge "+it.toInt()+"%" } ?: "")
        val open=PendingIntent.getActivity(c,727,android.content.Intent(c,com.otidotid.alke.ui.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(CHANNEL,727,NotificationCompat.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle("ALKE · Runna training").setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message)).setContentIntent(open)
            .setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build())
        p.edit().putStringSet("sent",(sent + due.map { it.id }).intersect(s.entries.map { it.id }.toSet())).commit()
        Unit
    }
}
class RunnaRefreshWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p) {
    override suspend fun doWork():Result = try {
        if(RunnaSync.sync(applicationContext).isBlank()) Result.success() else Result.retry()
    } catch(e:CancellationException){throw e} catch(_:Exception){Result.retry()}
}
class RunnaAlertWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p) {
    override suspend fun doWork():Result = try {
        RunnaSync.alert(applicationContext)
        Result.success()
    } catch(e:CancellationException){throw e} catch(_:Exception){Result.retry()}
}

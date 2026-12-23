package com.otidotid.alke.ai

import android.content.Context
import com.otidotid.alke.data.SecurePrefs
import java.time.Instant
import java.time.ZoneOffset
import java.security.MessageDigest

/** Request scheduling only: never alters sensor evidence, scores or AI interpretations. */
internal object AutomaticAiBudget {
    // Seconds between eligible requests, never a quota or a forced timer.
    enum class Module(val spacing:Long) {
        FOCUS(30*60L), INSIGHTS(60*60L), AGE(6*3600L),
        BREATHING(15*60L), RHYTHM(15*60L), STEPS(45*60L), BRIEF(2*3600L)
    }
    data class Counter(val day:String,val count:Int,val next:Long)
    fun utcDay(now:Long)=Instant.ofEpochSecond(now).atZone(ZoneOffset.UTC).toLocalDate().toString()
    fun claim(old:Counter,module:Module,now:Long,manual:Boolean=false):Counter? {
        val day=utcDay(now)
        val count=if(old.day==day) old.count else 0
        if(!manual && old.next>now && old.next-now<=86400L) return null
        return Counter(day,(count+1).coerceAtMost(10000),now+module.spacing)
    }
    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences("alke_auto_ai_budget_v732",Context.MODE_PRIVATE)
    // Upgrade the previous 30-minute Insights deadline once. A longer server hold wins.
    internal fun deadline(module:Module, until:Long, currentPolicy:Boolean, now:Long):Long =
        if(module==Module.INSIGHTS && !currentPolicy && until in (now-1799L)..(now+1800L)) until+1800L else until

    @Synchronized fun remaining(c:Context,module:Module):Long {
        val p=prefs(c)
        val now=System.currentTimeMillis()/1000L
        val until=deadline(module,p.getLong(module.name+"_at",0),p.getBoolean(module.name+"_737",false),now)
        return (until-now).takeIf { it in 1L..86400L } ?: 0L
    }
    @Synchronized fun reserve(c:Context,module:Module,manual:Boolean=false):Boolean {
        val p=prefs(c)
        val k=module.name
        val now=System.currentTimeMillis()/1000L
        val old=Counter(p.getString(k+"_day","").orEmpty(),p.getInt(k+"_n",0),deadline(module,p.getLong(k+"_at",0),p.getBoolean(k+"_737",false),now))
        val next=claim(old,module,now,manual) ?: return false
        return p.edit().putBoolean(k+"_737",true).putString(k+"_day",next.day).putInt(k+"_n",next.count).putLong(k+"_at",next.next).commit()
    }
    @Synchronized fun hold(c:Context,module:Module,retryAfter:Long?) {
        val now=System.currentTimeMillis()/1000L
        val p=prefs(c); val k=module.name+"_at"
        val until=now+(retryAfter ?: 900L).coerceIn(60L,86400L)
        p.edit().putLong(k,maxOf(until,p.getLong(k,0))).apply()
    }
    // One encrypted result per fixed module, bound to the full evidence and prompt revision.
    private fun cache(c:Context)=SecurePrefs.of(c.applicationContext,"alke_auto_ai_answers_v732")
    fun fingerprint(evidence:String)=MessageDigest.getInstance("SHA-256").digest(evidence.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    fun cached(c:Context,module:Module,key:String):String? = runCatching {
        val p=cache(c)
        val same=p.getString(module.name+"_key",null)==key
        val age=System.currentTimeMillis()/1000L-p.getLong(module.name+"_saved",0L)
        p.getString(module.name+"_answer",null)?.takeIf { same && age in 0..86400L }
    }.getOrNull()
    fun save(c:Context,module:Module,key:String,value:String) {
        if(value.isBlank() || value.length>16000) return
        runCatching { cache(c).edit().putString(module.name+"_key",key).putString(module.name+"_answer",value)
            .putLong(module.name+"_saved",System.currentTimeMillis()/1000L).commit() }
    }
}

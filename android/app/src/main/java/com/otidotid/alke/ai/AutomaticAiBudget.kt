package com.otidotid.alke.ai

import android.content.Context
import com.otidotid.alke.data.SecurePrefs
import java.time.Instant
import java.time.ZoneOffset
import java.security.MessageDigest

/** Request scheduling only: never alters sensor evidence, scores or AI interpretations. */
internal object AutomaticAiBudget {
    enum class Module(val max:Int?,val spacing:Long) {
        // Today's Focus has no local daily cap. Keep its 30-minute spacing.
        FOCUS(null, 30*60L), INSIGHTS(6,30*60L), AGE(2,6*3600L),
        BREATHING(4,15*60L), RHYTHM(4,15*60L), STEPS(8,120L), BRIEF(2,2*3600L)
    }
    data class Counter(val day:String,val count:Int,val next:Long)
    fun utcDay(now:Long)=Instant.ofEpochSecond(now).atZone(ZoneOffset.UTC).toLocalDate().toString()
    fun claim(old:Counter,module:Module,now:Long,manual:Boolean=false):Counter? {
        val day=utcDay(now)
        val count=if(old.day==day) old.count else 0
        val limitReached=module.max?.let { count>=it } ?: false
        if(!manual && ((old.next>now && old.next-now<=86400L) || limitReached)) return null
        return Counter(day,(count+1).coerceAtMost(10000),now+module.spacing)
    }
    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences("alke_auto_ai_budget_v732",Context.MODE_PRIVATE)
    @Synchronized fun reserve(c:Context,module:Module,manual:Boolean=false):Boolean {
        val p=prefs(c)
        val k=module.name
        val now=System.currentTimeMillis()/1000L
        val old=Counter(p.getString(k+"_day","").orEmpty(),p.getInt(k+"_n",0),p.getLong(k+"_at",0))
        val next=claim(old,module,now,manual) ?: return false
        return p.edit().putString(k+"_day",next.day).putInt(k+"_n",next.count).putLong(k+"_at",next.next).commit()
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

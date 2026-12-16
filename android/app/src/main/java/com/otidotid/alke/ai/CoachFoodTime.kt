package com.otidotid.alke.ai

import java.time.ZonedDateTime

/** Deterministic time interpretation; never infer an exact time from a model. */
internal object CoachFoodTime {
    private val clock=Regex("""\b(?:jam|pukul|at)\s*(\d{1,2})(?:[.:](\d{2}))?\s*(pagi|siang|sore|malam|am|pm)?\b""",RegexOption.IGNORE_CASE)
    fun resolve(text:String,now:ZonedDateTime):Long? {
        val matches=clock.findAll(text).toList()
        if(matches.isEmpty()) return now.toEpochSecond()
        if(matches.size!=1) return null
        val m=matches.single()
        var h=m.groupValues[1].toIntOrNull()?:return null
        val min=m.groupValues[2].ifBlank{"0"}.toIntOrNull()?:return null
        val suffix=m.groupValues[3].lowercase(java.util.Locale.ROOT)
        if(h !in 0..23 || min !in 0..59) return null
        if(suffix.isNotBlank()) {
            if(h !in 1..12) return null
            if(suffix in setOf("pm","siang","sore","malam") && h<12) h+=12
            if(h==12 && suffix in setOf("am","pagi","malam")) h=0
        } else if(h in 1..12 && m.groupValues[2].isBlank()) return null
        val slot=now.toLocalDate().atTime(h,min).atZone(now.zone)
        return slot.takeUnless { it.isAfter(now) }?.toEpochSecond()
    }
}

package com.otidotid.alke.ai

import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.otidotid.alke.data.WorkoutRow

/** Read-only calendar. No calendar field is a workout measurement. */
internal object RunnaCalendar {
    data class Entry(val id:String, val at:ZonedDateTime, val allDay:Boolean, val title:String,
                     val detail:String, val done:Boolean, val stageText:String=detail) {
        val day get() = at.toLocalDate()
        val time get() = if(allDay) "All day" else at.format(DateTimeFormatter.ofPattern("HH:mm"))
        val kind get() = if(strengthLabel(this)!=null && kindOf(title)!="Rest day") "Strength" else kindOf(title)
        val rest get() = kind=="Rest day"
        val km get() = distance(title)
        fun due(lead:Int):Long = (if(allDay) day.atTime(6,0).atZone(at.zone)
            else at.minusMinutes(lead.toLong())).toEpochSecond()
    }

    fun kindOf(text:String):String {
        val t=text.lowercase(Locale.ROOT).replace("runna"," ").trim()
        return when {
            (Regex("""\b(rest day|day off|hari istirahat)\b""").containsMatchIn(t) || t=="rest") && !t.contains("interval") -> "Rest day"
            "strength" in t || "gym" in t || "weightlift" in t -> "Strength"
            "mobility" in t || "yoga" in t || "pilates" in t -> "Mobility"
            "interval" in t || "repeat" in t || "speed" in t -> "Intervals"
            "tempo" in t || "threshold" in t -> "Tempo"
            "long run" in t -> "Long run"
            "easy" in t || "recovery run" in t -> "Easy run"
            "race" in t || "marathon" in t -> "Race"
            "run" in t || "treadmill" in t || "lari" in t -> "Run"
            "walk" in t -> "Walk"
            else -> "Session"
        }
    }
    private val distanceRe=Regex("""(?i)(?<![\d.,])(\d{1,3}(?:[.,]\d{1,2})?)\s*(km|mi|miles?|kilomet(?:er|re)s?)\b""")
    fun distance(title:String):Double? {
        val m=distanceRe.findAll(title).singleOrNull() ?: return null
        if(Regex("""(?i)\d\s*[x×]\s*$""").containsMatchIn(title.substring(0,m.range.first))) return null
        if(Regex("""(?i)^\s*(?:[x×]\s*\d|/h\b)""").containsMatchIn(title.substring(m.range.last+1))) return null
        val v=m.groupValues[1].replace(',','.').toDoubleOrNull() ?: return null
        return (if(m.groupValues[2].startsWith("m",true)) v*1.609344 else v).takeIf { it>0 && it<500 }
    }
    private fun plain(s:String)=s.replace(Regex("""\\[nN]""")," ").replace("\\,",",").replace("\\;",";")
        .replace(Regex("""<[^>]{1,256}>""")," ").replace(Regex("""(?i)(https?|webcal)://\S+"""),"")
        .replace(Regex("""[\p{Cc}\s]+""")," ").trim()

    fun parse(raw:String, zone:ZoneId):List<Entry> {
        val lines=raw.trimStart('\uFEFF',' ','\r','\n').replace("\r\n","\n").replace(Regex("\n[ \t]"),"").trim().lines()
        require(lines.first().equals("BEGIN:VCALENDAR",true) && lines.last().equals("END:VCALENDAR",true))
        val entries=linkedMapOf<String,Pair<Int,Entry?>>()
        var event=false
        var nested=0
        var map=mutableMapOf<String,String>()
        var tz:String?=null
        var dayOnly=false
        for(line in lines) {
            val header=line.substringBefore(':')
            val k=header.substringBefore(';').uppercase(Locale.ROOT)
            val value=line.substringAfter(':',"").trim()
            if(line.equals("BEGIN:VEVENT",true)) {
                require(!event); event=true; map=mutableMapOf(); tz=null; dayOnly=false; continue
            }
            if(!event) continue
            if(k=="BEGIN") { nested++; continue }
            if(k=="END" && nested>0) { nested--; continue }
            if(nested>0) continue
            if(k=="RRULE" || k=="RDATE" || k=="EXDATE") throw Recurring()
            if(line.equals("END:VEVENT",true)) {
                event=false
                val key=map["UID"].orEmpty().ifBlank { map["DTSTART"].orEmpty()+"|"+map["SUMMARY"] }+"|"+map["RECURRENCE-ID"].orEmpty()
                val seq=map["SEQUENCE"]?.toIntOrNull() ?: 0
                if((entries[key]?.first ?: -1)>seq) continue
                if(map["STATUS"].equals("CANCELLED",true)) { entries[key]=seq to null; continue }
                val start=map.getValue("DTSTART")
                val all=dayOnly || start.length==8
                val at=if(all) LocalDate.parse(start,DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(zone)
                    else {
                        val str=start.removeSuffix("Z")
                        val clock=LocalDateTime.parse(if(str.length==13) str+"00" else str,
                            DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss").withResolverStyle(java.time.format.ResolverStyle.STRICT))
                        clock.atZone(if(start.endsWith("Z")) ZoneOffset.UTC else tz?.let { ZoneId.of(it) } ?: zone)
                            .withZoneSameInstant(zone)
                    }
                val title=plain(map["SUMMARY"].orEmpty()).ifBlank { "Runna session" }.take(200)
                val done=map["STATUS"].equals("COMPLETED",true) || "COMPLETED" in map ||
                    Regex("""(?i)\bcompleted\b|✅|✔|☑""").containsMatchIn(title)
                val description=map["DESCRIPTION"].orEmpty()
                val separated=description.replace(Regex("""(?i)\\n|<br\s*/?>|</(?:p|li|div)>""")," | ")
                entries[key]=seq to Entry(key,at,all,title,plain(description).take(1500),done,plain(separated).take(1500))
                continue
            }
            if(k=="DTSTART") {
                tz=header.split(';').firstOrNull { it.startsWith("TZID=",true) }?.substringAfter('=')?.trim('"')
                dayOnly=header.contains("VALUE=DATE",true) && !header.contains("DATE-TIME",true)
            }
            if(k in listOf("DTSTART","UID","RECURRENCE-ID","SUMMARY","DESCRIPTION","STATUS","COMPLETED","SEQUENCE")) map[k]=value
        }
        require(!event)
        return entries.values.mapNotNull { it.second }.sortedBy { it.at.toInstant() }
    }
    class Recurring:Exception()

    fun comparison(entries:List<Entry>, workouts:List<WorkoutRow>):Map<String,WorkoutRow> {
        val available=workouts.distinctBy { it.startTs to it.endTs }.toMutableList()
        val result=mutableMapOf<String,WorkoutRow>()
        for(e in entries.sortedBy { it.allDay }) {
            if(e.rest || e.kind=="Session") continue
            val candidates=available.filter { w ->
                val start=Instant.ofEpochSecond(w.startTs).atZone(e.at.zone)
                start.toLocalDate()==e.day && w.endTs>w.startTs &&
                    (if(e.kind in listOf("Strength","Mobility","Walk")) kindOf(w.sport)==e.kind
                    else kindOf(w.sport) in listOf("Run","Long run","Easy run","Race","Intervals","Tempo"))
            }
            val match=if(e.allDay) candidates.singleOrNull() else candidates.minByOrNull {
                kotlin.math.abs(it.startTs-e.at.toEpochSecond())
            }?.takeIf { kotlin.math.abs(it.startTs-e.at.toEpochSecond())<=3*3600L }
            if(match!=null) { available.remove(match); result[e.id]=match }
        }
        return result
    }
    // Extract numbers and fixed labels only. No UID, free text or URL in model input.
    private val reps = Regex("""(?i)\b([1-9]\d?)\s*[x×]\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*(km|m|mi|min|s|sec|minutes?|seconds?|metres?|meters?)\b""")
    private val total = Regex("""(?i)\b(?:total(?:\s+distance)?|distance|jarak(?:\s+total)?)\s*[:=–-]?\s*(\d{1,3}(?:[.,]\d{1,2})?\s*(?:km|mi|miles?|kilomet(?:er|re)s?))\b""")
    private val duration = Regex("""(?i)\b(?:total time|duration|durasi|total duration)\s*[:=–-]?\s*(\d{1,3})\s*(?:mins?|minutes?|menit)\b""")
    private fun label(value:String):String = when {
        Regex("""(?i)\b(hills?|hill reps?|hill sprints?)\b""").containsMatchIn(value) -> "Hills"
        Regex("""(?i)\bfartlek\b""").containsMatchIn(value) -> "Fartlek"
        Regex("""(?i)\b(progressive|progression)\b""").containsMatchIn(value) -> "Progression"
        Regex("""(?i)\b(pyramid|track reps?|reps|sprints?|speedwork|rolling \d+s)\b""").containsMatchIn(value) -> "Intervals"
        else -> kindOf(value)
    }
    private const val amount = """(?:\d{1,4}(?:[.,]\d{1,2})?\s*(?:km|m|miles?|mi|min(?:ute)?s?|s|secs?|seconds?|metres?|meters?)\b)"""
    private const val phase = """(?:warm[ -]?up|cool[ -]?down|recovery(?: jog)?|jog recovery|rest|walking rest|walk|easy jog|easy run|tempo|steady|fast|float|hard|easy)"""
    private const val pace = """(?:\d{1,2}:[0-5]\d(?:\s*(?:-|–|—|to)\s*\d{1,2}:[0-5]\d)?\s*(?:min\s*)?(?:/|per\s+)(?:km|mi|mile|kilometre|kilometer)\b)"""
    // Fixed vocabulary in calendar order. Reps and paces must not become total distance.
    private val stages=Regex("""(?i)\b(?:($phase)\s*[:–-]?\s*($amount)|($amount)\s*(?:of\s+)?($phase)\b|($pace)|([1-9]\d?)\s*[x×]\s*($amount)|($amount)\s*(?:at|@)\s*(?=$pace)|(?:repeat\s+)?([1-9]\d?)\s*(?:times|rounds|reps|x\b|×))""")
    private fun stagesIn(text:String):List<String> = stages.findAll(duration.replace(total.replace(text," | ")," | ")).map { match ->
        val a=match.groupValues.map { it.lowercase(Locale.ROOT).replace(Regex("""\s+""")," ") }
        when {
            a[1].isNotEmpty() -> a[1]+" "+a[2]
            a[3].isNotEmpty() -> a[4]+" "+a[3]
            a[5].isNotEmpty() -> "pace "+a[5]
            a[6].isNotEmpty() -> "set "+a[6]+" × "+a[7]
            a[8].isNotEmpty() -> "segment "+a[8]
            else -> "repeat "+a[9]
        }
    }.take(17).toList()
    // Known labels only. Never pass the calendar's free text or instructions to the model.
    private val strengthNames = listOf("Legs and Core", "Upper Body and Core", "Full Body Strength",
        "Lower Body Strength", "Upper Body Strength", "Legs & Core", "Core Strength")
    private val movements = listOf("Bodyweight Squat", "Travelling Press Up Walk Out", "Side Lunge",
        "Walking Lunge", "Lateral Walk", "Thruster", "Raised Leg Hip Thrust", "Double Leg Skipping",
        "Step Down", "Single Arm Clean", "Front Squat", "Hip Drop", "Straight Leg Deadlift",
        "Plank", "Double Arm Clean", "Diagonal Toe Tap", "Reverse Lunge", "Split Squat", "Goblet Squat",
        "Bulgarian Split Squat", "Single Leg Deadlift", "Calf Raise", "Side Plank", "Glute Bridge",
        "Dead Bug", "Bird Dog", "Mountain Climber", "Push Up", "Press Up", "Hip Thrust", "Squat", "Deadlift")
    private val setGroup=Regex("""(?i)\b([1-9]\d?)\s+sets?\s+of\s*:?""")
    private val exercise=Regex("""(?i)\b("""+movements.sortedByDescending { it.length }.joinToString("|")+""")s?\b""")
    private val strengthMinutes=Regex("""(?i)\b(\d{1,3})\s*m(?:in(?:ute)?s?)?\s*(?:[-–—]|to)\s*(\d{1,3})\s*m(?:in(?:ute)?s?)?\b""")
    private fun strengthLabel(e:Entry):String? {
        val heading=e.title+" "+e.detail.take(100)
        return strengthNames.firstOrNull { heading.contains(it,true) }
            ?: if(setGroup.containsMatchIn(e.detail) && exercise.containsMatchIn(e.detail)) "Strength" else null
    }
    private fun strengthSummary(e:Entry,label:String):String = buildString {
        append("Strength")
        if(label!="Strength") append(" · "+label)
        val heading=e.title+" "+e.detail.take(100)
        val range=strengthMinutes.find(heading)
        if(range!=null) append(" · "+range.groupValues[1]+"–"+range.groupValues[2]+" min")
        else Regex("""(?i)\b(\d{1,3})\s*m(?:in(?:ute)?s?)?\b""").find(heading)?.let {
            append(" · "+it.groupValues[1]+" min")
        }
        val groups=setGroup.findAll(e.detail).toList()
        groups.take(10).forEachIndexed { index,g ->
            val section=e.detail.substring(g.range.last+1,groups.getOrNull(index+1)?.range?.first ?: e.detail.length)
            val items=exercise.findAll(section).take(12).map { m ->
                movements.first { it.equals(m.groupValues[1],true) }
            }.toList()
            append(" · "+g.groupValues[1]+" sets")
            if(items.isNotEmpty()) append(" of "+items.joinToString(", "))
        }
    }
    fun summary(e:Entry):String {
        if(!e.rest) strengthLabel(e)?.let { return strengthSummary(e,it) }
        val rep = reps.find(e.title) ?: reps.find(e.stageText)
        val name = label(e.title)
        val type = when {
            e.rest -> "Rest day"
            name !in listOf("Run","Session") -> name
            rep!=null -> "Intervals"
            else -> label(e.detail.take(90).substringBefore(". ")).takeUnless {
                it=="Session" || it=="Rest day" || it=="Race"
            } ?: name
        }
        if(e.rest) return type
        val totals = total.findAll(e.detail).mapNotNull { distance(it.groupValues[1]) }.distinct().toList()
        val titleKm = if(Regex("""(?i)\b(?:warm[ -]?up|cool[ -]?down|recovery jog)\b""").containsMatchIn(e.title)) null else e.km
        val km = titleKm ?: totals.singleOrNull()
        val minutes = duration.find(e.title+" "+e.detail)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""(?i)^\s*(\d{1,3})\s*(?:mins?|minutes?|menit)\b""").find(e.title)?.groupValues?.get(1)?.toIntOrNull()
        return buildString {
            append(if(type=="Session") "Unclassified workout" else type)
            if(km!=null) append(String.format(Locale.US," %.2f km",km))
            if(minutes!=null && minutes>0) append(" · "+minutes+" min")
            val notes = stagesIn(e.stageText)
            val header = stagesIn(e.title).filter { it.startsWith("set ") || it.startsWith("pace ") }
            val steps = header.filterNot { it in notes } + notes
            for(step in steps.take(16)) append(" · "+step)
            if(steps.size>16) append(" · partial")

        }
    }
    fun trainingQuestion(q:String) = Regex("""(?i)\b(runna|training|workout|schedule|plan|latihan|lari|run|mileage|jadwal|program|rencana|session|sesi|long run|intervals?|tempo|gym)\b""").containsMatchIn(q)
    const val RULES = "Only the current dated Runna calendar below establishes what Runna scheduled. "+
        "Use the calendar silently as context. A mention of Runna alone is not a request for the schedule. "+
        "Only give workout details when the user asks for them, including in a follow-up. Otherwise answer the question without reciting the calendar. "+
        "Movement names within a strength workout are not separate walks or runs. "+
        "Calendar details are extracted and may be partial. Distinguish scheduled work from any advice based on Charge, sleep, effort and goals. "+
        "Saved ALKE plans, memory and earlier chat are background only. If different, identify the conflict; never add both workouts or fill missing Runna fields from memory. "+
        "Do not treat a schedule as measured activity. Respect explicit rest days. Missing dates are unknown. Do not edit Runna or save daily sessions as lasting preferences."
    const val NO_FEED = "No current Runna data in this request. Never attribute memory, a saved plan or chat history to Runna. If relevant, label ALKE advice separately and say Runna is unverified."
    fun facts(entries:List<Entry>, today:LocalDate, matches:Map<String,WorkoutRow> = emptyMap()):String {
        val rows=entries.filter { it.day>=today.minusDays(6) && it.day<=today.plusDays(7) }
            .sortedBy { kotlin.math.abs(it.day.toEpochDay()-today.toEpochDay()) }.take(24)
        if(rows.isEmpty()) return ""
        return RULES+"\nRunna calendar · local today "+today+
            (if(rows.none { it.day==today }) " · no entry today, not confirmed rest" else "")+"\n"+
            rows.joinToString("; ") { e -> (if(e.day==today) "TODAY " else "")+e.day+" "+e.time+" "+summary(e)+
                (if(e.done) " marked completed" else if(e.rest) "" else " planned")+
                (matches[e.id]?.let { " possible recorded match "+((it.endTs-it.startTs)/60)+" min" } ?: "") }+
            "\nEnd Runna calendar."
    }
}

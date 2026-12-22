package com.otidotid.alke.ui

import com.otidotid.alke.ai.RunnaCalendar
import java.time.LocalDate

/** Display only. Keep calendar/history and Coach evidence unchanged. */
internal object RunnaTodayList {
    data class Group(val sets:Int?,val items:List<String>)
    private val setMark=Regex("""(?i)\b([1-9]\d?)\s+sets?\s+of\s*:?""")
    private val footer=Regex("""(?i)(?:➡️?|→)?\s*(?:📲|📱)?\s*(?:view|open)\s+in\s+(?:the\s+)?runna\s+app\s*:?.*$""")
    private val leadingIcon=Regex("""^(?:\s|🏃|🏋|🚶|🧘|🚴|💪|✅|🛌|[\uFE0F\u200D♀♂]|[\x{1F3FB}-\x{1F3FF}])+""")
    fun title(text:String)=text.replace(leadingIcon,"").trim().ifBlank { text }
    fun upcoming(entries:List<RunnaCalendar.Entry>,today:LocalDate)=entries
        .filter { !it.done && it.day>today && it.day<=today.plusDays(3) }
        .sortedBy { it.at.toInstant() }.groupBy { it.day }

    fun groups(entry:RunnaCalendar.Entry):List<Group> {
        val text=entry.stageText.replace(footer,"").trim(' ','|','•')
        val marks=setMark.findAll(text).toList()
        val heading=title(entry.title)
        fun lines(raw:String)=raw.split('•','|','▪','●').map { it.trim().removePrefix("- ").trim() }
            .filter { it.isNotBlank() }
        val prefix=text.take(marks.firstOrNull()?.range?.first ?: text.length)
        val intro=lines(prefix).filterNot { heading.equals(it,true) || heading.split('•','·').any { part->part.trim().equals(it,true) } }
        return buildList {
            if(intro.isNotEmpty()) add(Group(null,intro))
            marks.forEachIndexed { i,m ->
                val items=lines(text.substring(m.range.last+1,marks.getOrNull(i+1)?.range?.first ?: text.length))
                if(items.isNotEmpty()) add(Group(m.groupValues[1].toInt(),items))
            }
        }
    }
}

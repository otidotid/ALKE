package com.otidotid.alke.ai

import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale

/** Local reminder commands: explicit intent only, never inferred from health data or model output. */
internal object TrainingReminderCommand {
    sealed interface Action {
        data class Create(val title: String, val minute: Int, val date: LocalDate?, val repeatDay: Int = 0,
                          val relativeMinutes: Long? = null) : Action
        data class Stop(val title: String?) : Action
        data class Reschedule(val target:String,val replacement:Create,val keepRecurrence:Boolean=false):Action
        data object ListAll : Action
        data class NeedTime(val message: String) : Action
    }
    private val lead = Regex("""^(?:(?:coach|alke|tolong|please|bisa ga|bisa gak|bisa nggak|bisa|boleh|oke|ok|ya)[,:\s]+)*(?:remind(?:\s+me)?|ingatkan(?:\s+saya|\s+aku)?|set\s+(?:a\s+)?reminder|buat(?:kan)?\s+(?:reminder|pengingat))\b\s*""", RegexOption.IGNORE_CASE)
    private val cancel = Regex("""^(?:(?:coach|tolong|please)[,:\s]+)*(?:stop|cancel|hapus|matikan|hentikan|batalkan|disable)\s+(?:reminder|pengingat|notifikasi)\b\s*""",RegexOption.IGNORE_CASE)
    private val list = Regex("""^(?:(?:coach|tolong|please)[,:\s]+)*(?:list(?:\s+all)?\s+reminders?|(?:lihat|tampilkan|cek|apa saja)\s+(?:semua\s+)?(?:reminder|pengingat))(?:\s+saya)?[?.!]*$""",RegexOption.IGNORE_CASE)
    private val clock = Regex("""\b(?:jam|pukul|at)\s*(\d{1,2})(?:[.:](\d{2}))?\s*(pagi|siang|sore|malam|am|pm)?\b""",RegexOption.IGNORE_CASE)
    private val relative = Regex("""\b(?:dalam\s+(\d{1,4})\s*(menit|jam|minutes?|hours?)|(\d{1,4})\s*(menit|jam|minutes?|hours?)\s+(?:lagi|from now))\b""",RegexOption.IGNORE_CASE)
    private val daily = Regex("""\b(?:setiap hari|tiap hari|every day|daily)\b""",RegexOption.IGNORE_CASE)
    private val weekly = Regex("""\b(?:setiap|tiap|every)\s+(senin|selasa|rabu|kamis|jumat|jum'at|sabtu|minggu|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",RegexOption.IGNORE_CASE)
    private val dates = Regex("""\b(?:hari ini|nanti|besok|lusa|today|tomorrow|tonight|\d{4}-\d{2}-\d{2})\b""",RegexOption.IGNORE_CASE)
    private fun need(message: String = "Sebutkan aktivitas dan waktunya, misalnya: remind saya lari besok jam 06:00."): Action = Action.NeedTime(message)
    fun parse(text: String, now: ZonedDateTime = ZonedDateTime.now()): Action? {
        val q = text.trim().replace(Regex("""\s+""")," ")
        if (Regex("""\b(misalnya|contoh|hypothetically|kalau saya|how does|bagaimana cara|apa itu)\b""",RegexOption.IGNORE_CASE).containsMatchIn(q)) return null
        if (list.matches(q)) return Action.ListAll
        val move=Regex("""^(?:ubah|ganti|geser|reschedule|move)\s+(?:reminder|pengingat)\s+(.+?)\s+(?:ke|to)\s+(.+)$""",RegexOption.IGNORE_CASE).matchEntire(q)
        if(move!=null) {
            val target=move.groupValues[1].trim()
            val replacement=parse("remind "+target+" "+move.groupValues[2],now)
            return if(replacement is Action.Create) Action.Reschedule(target,replacement,!dates.containsMatchIn(move.groupValues[2]) && !daily.containsMatchIn(move.groupValues[2]) && !weekly.containsMatchIn(move.groupValues[2]) && replacement.relativeMinutes==null) else replacement ?: need()
        }
        cancel.find(q)?.let {
            val target = q.substring(it.range.last+1).trim().trimEnd('?','!','.')
            return if (target.isBlank()) need("Reminder mana yang ingin dihentikan? Sebutkan nama aktivitas, ID, atau semua reminder.")
                else Action.Stop(if (target.lowercase(Locale.ROOT) in setOf("semua","all","semuanya")) null else target)
        }
        val start = lead.find(q) ?: return null
        val body = q.substring(start.range.last+1).trim()
        if (Regex("""\b(jangan|tidak perlu|do not|don't|never)\b""",RegexOption.IGNORE_CASE).containsMatchIn(body)) return null
        val isDaily = daily.containsMatchIn(body)
        val week = weekly.findAll(body).toList()
        if (week.size > 1 || (isDaily && week.isNotEmpty()) ||
            Regex("""\b(weekdays|weekends|hari kerja|akhir pekan|setiap minggu sekali|setiap bulan|monthly|every month|every other|mingguan)\b""",RegexOption.IGNORE_CASE).containsMatchIn(body))
            return need("Gunakan sekali jalan, setiap hari, atau satu hari tertentu setiap minggu.")
        val dayOfWeek = week.firstOrNull()?.groupValues?.get(1)?.lowercase(Locale.ROOT)?.let {
            when(it) {
                "senin","monday" -> 1; "selasa","tuesday" -> 2; "rabu","wednesday" -> 3
                "kamis","thursday" -> 4; "jumat","jum'at","friday" -> 5; "sabtu","saturday" -> 6
                else -> 7
            }
        } ?: 0
        val dateBody = weekly.replace(body," ")
        val dateMatches = dates.findAll(dateBody).map { it.value.lowercase(Locale.ROOT) }.distinct().toList()
        val dateValues = dateMatches.map {
            when(it) {
                "hari ini","nanti","today","tonight" -> now.toLocalDate()
                "besok","tomorrow" -> now.toLocalDate().plusDays(1)
                "lusa" -> now.toLocalDate().plusDays(2)
                else -> runCatching { LocalDate.parse(it) }.getOrNull() ?: return need("Tanggal tidak valid. Gunakan YYYY-MM-DD.")
            }
        }.distinct()
        if (dateValues.size > 1) return need("Tanggal reminder belum jelas.")
        val rel = relative.findAll(body).toList()
        val clocks = clock.findAll(body).toList()
        if (rel.size > 1 || clocks.size > 1 || (rel.isNotEmpty() && clocks.isNotEmpty())) return need("Satu perintah untuk satu waktu reminder.")
        var title = body
        for (rx in listOf(relative,clock,daily,weekly,dates)) title = rx.replace(title," ")
        title = title.replace(Regex("""^(?:saya|aku|me|untuk|to)\b\s*""",RegexOption.IGNORE_CASE),"")
            .replace(Regex("""\s+(?:ya|dong|please|saja|aja)$""",RegexOption.IGNORE_CASE),"")
            .replace(Regex("""\s+""")," ").trim().trim(',',':','?','!','.',' ')
        if (title.isBlank() || title.length > 240) return need()
        if (rel.isNotEmpty()) {
            if (isDaily || dayOfWeek != 0 || dateValues.isNotEmpty()) return need("Waktu relatif hanya untuk reminder sekali jalan.")
            val m = rel.single()
            val amount = m.groupValues[1].ifBlank { m.groupValues[3] }.toLongOrNull() ?: return need()
            val unit = m.groupValues[2].ifBlank { m.groupValues[4] }.lowercase(Locale.ROOT)
            val mins = amount * if (unit == "jam" || unit.startsWith("hour")) 60 else 1
            if (mins !in 1..10080) return need("Waktu relatif harus antara 1 menit dan 7 hari.")
            return Action.Create(title,0,null,relativeMinutes=mins)
        }
        val m = clocks.singleOrNull() ?: return need()
        var hour = m.groupValues[1].toIntOrNull() ?: return need()
        val minute = m.groupValues[2].ifBlank { "0" }.toIntOrNull() ?: return need()
        val suffix = m.groupValues[3].lowercase(Locale.ROOT)
        if (hour !in 0..23 || minute !in 0..59) return need("Jam tidak valid.")
        if (suffix.isNotBlank()) {
            if (hour !in 1..12) return need("Gunakan format jam 24 jam atau pagi/siang/sore/malam.")
            if (suffix in setOf("pm","sore","malam","siang") && hour < 12) hour += 12
            if (suffix in setOf("am","pagi","malam") && hour == 12) hour = 0
        } else if (hour in 1..12 && m.groupValues[2].isBlank()) return need("Maksudnya jam $hour pagi atau sore? Gunakan format 24 jam agar jelas.")
        val minuteOfDay = hour*60+minute
        if ((isDaily || dayOfWeek != 0) && dateValues.isNotEmpty()) return need("Pilih jadwal berulang atau tanggal tertentu.")
        if (isDaily || dayOfWeek != 0) return Action.Create(title,minuteOfDay,null,if (isDaily) 8 else dayOfWeek)
        val explicitDate = dateValues.singleOrNull()
        val slot = (explicitDate ?: now.toLocalDate()).atStartOfDay(now.zone).toLocalDate()
            .atTime(hour,minute).atZone(now.zone)
        if (explicitDate != null && !slot.isAfter(now)) return need("Waktu itu sudah lewat. Sebutkan waktu atau tanggal berikutnya.")
        return Action.Create(title,minuteOfDay,if (slot.isAfter(now)) slot.toLocalDate() else now.toLocalDate().plusDays(1))
    }
}

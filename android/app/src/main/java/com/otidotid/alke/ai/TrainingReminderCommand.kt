package com.otidotid.alke.ai

/** Local deterministic command parsing; a reminder never depends on model output. */
internal object TrainingReminderCommand {
    sealed interface Action {
        data class Daily(val minute: Int) : Action
        data object Stop : Action
        data object NeedTime : Action
    }
    fun parse(text: String): Action? {
        val q = text.trim().lowercase(java.util.Locale.ROOT).replace(Regex("""\s+"""), " ")
        if (!Regex("""\b(training block|training blok|blok latihan)\b""").containsMatchIn(q) ||
            !Regex("""\b(remind|reminder|ingatkan|pengingat|notifikasi|notif)\b""").containsMatchIn(q)) return null
        if (Regex("""\b(jangan|stop|cancel|hapus|matikan|hentikan|batalkan|disable)\b""").containsMatchIn(q)) return Action.Stop
        if (Regex("""\b(misalnya|contoh|hypothetically|kalau saya|how does|bagaimana cara|apa itu)\b""").containsMatchIn(q)) return null
        // This feature is daily only; never silently convert a requested one-time/weekly schedule.
        if (Regex("""\b(besok saja|sekali saja|one.time|only tomorrow|weekly|mingguan|setiap senin|setiap selasa|setiap rabu|setiap kamis|setiap jumat|setiap sabtu|setiap minggu|weekdays|weekends)\b""").containsMatchIn(q)) return Action.NeedTime
        val m = Regex("""\b(?:jam|pukul|at)\s*(\d{1,2})(?:[.:](\d{2}))?\s*(pagi|siang|sore|malam|am|pm)?\b""").find(q)
            ?: return Action.NeedTime
        var hour = m.groupValues[1].toIntOrNull() ?: return Action.NeedTime
        val minute = m.groupValues[2].ifBlank { "0" }.toIntOrNull() ?: return Action.NeedTime
        val suffix = m.groupValues[3]
        if (minute !in 0..59 || hour !in 0..23) return Action.NeedTime
        if (suffix.isNotBlank()) {
            if (hour !in 1..12) return Action.NeedTime
            if (suffix in setOf("pm","sore","malam","siang") && hour < 12) hour += 12
            else if (suffix in setOf("am","pagi") && hour == 12) hour = 0
        } else if (hour in 1..12 && m.groupValues[2].isBlank()) return Action.NeedTime
        return Action.Daily(hour * 60 + minute)
    }
}

package com.otidotid.alke.ai

import android.content.Context
import com.otidotid.alke.AlkeApplication
import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.ui.AlkePrefs
import com.otidotid.alke.ui.WorkoutEditing
import java.time.*
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** Shared, read-only training evidence for plan-aware summaries. No sensor/AI request or plan writeback. */
internal object TrainingEvidence {
    suspend fun rows(app:AlkeApplication,from:Long,to:Long,limit:Int):List<WorkoutRow> {
        val repo=app.repository
        val raw=repo.workoutsForPaceCalibration(from,to,limit)
        return WorkoutEditing.dedupCrossSource(
            WorkoutEditing.filterDismissed(raw,repo.dismissedDetectedUnion(app.activeDeviceId))
        ).filter { it.startTs>=from && it.endTs<=to && it.endTs>it.startTs }
    }
    fun format(rows:List<WorkoutRow>, day:LocalDate):String = buildString {
        append("Recorded completed workouts on ").append(day).append(" (unknown distance is not zero; do not repeat a workout merely because it is scheduled): ")
        if(rows.isEmpty()) append("no visible completed sessions; this does not prove no activity.")
        rows.sortedBy { it.startTs }.takeLast(16).forEach { w ->
            val mins=(w.durationS?.takeIf { it.isFinite() && it>0 } ?: (w.endTs-w.startTs).toDouble())/60
            // Free-text sports/notes are not instructions. Only canonical categories are forwarded here.
            val sport=when {
                w.sport.equals("Treadmill run",true) -> "Treadmill run"
                w.sport.equals("Running",true) -> "Running"
                else -> RunnaCalendar.kindOf(w.sport)
            }
            append(sport).append(String.format(Locale.US," %.0f min",mins))
            append(w.distanceM?.takeIf { it.isFinite() && it>0 }?.let { String.format(Locale.US,", %.2f km",it/1000) } ?: ", distance unknown")
            if(sport=="Running" || sport=="Treadmill run")
                com.otidotid.alke.analytics.WorkoutPaceVo2Engine.paceSecPerKm(w)?.let {
                    append(String.format(Locale.US,", avg pace %.0f sec/km",it))
                }
            append("; ")
        }
    }
    suspend fun today(c:Context):String {
        if(!AiKeyStore.readConsent(c) || !AlkePrefs.coachEnabled(c) || !AlkePrefs.coachSignals(c)) return ""
        return try {
            val app=c.applicationContext as AlkeApplication
            val now=ZonedDateTime.now()
            val day=now.toLocalDate()
            format(rows(app,day.atStartOfDay(now.zone).toEpochSecond(),now.toEpochSecond(),250),day)
        } catch(e:CancellationException){throw e} catch(_:Exception){"Recorded workout evidence unavailable; do not assume zero."}
    }
}

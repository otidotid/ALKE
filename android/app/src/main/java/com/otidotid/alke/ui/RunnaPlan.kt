package com.otidotid.alke.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.otidotid.alke.ai.RunnaSync
import com.otidotid.alke.ai.RunnaCalendar
import com.otidotid.alke.data.WorkoutRow
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

@Composable
internal fun runnaState():RunnaSync.State {
    val c=LocalContext.current.applicationContext
    val rev by RunnaSync.revision.collectAsStateWithLifecycle()
    val state by produceState(RunnaSync.State(), rev) {
        value=withContext(Dispatchers.IO) { runCatching { RunnaSync.read(c) }.getOrDefault(RunnaSync.State()) }
    }
    return state
}

@Composable
internal fun RunnaSetup() {
    val c=LocalContext.current.applicationContext
    val s=runnaState()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    fun launchAction(block:suspend ()->String) {
        if(busy) return
        busy=true
        scope.launch {
            try { message=block() }
            catch(e:CancellationException){throw e}
            catch(_:Exception){message="Unable to access secure storage. Please try again."}
            finally {busy=false}
        }
    }
    fun options(share:Boolean=s.share,remind:Boolean=s.remind,lead:Int=s.lead) {
        launchAction { RunnaSync.options(c,share,remind,lead); "" }
    }
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it) options(remind=true) else message="Allow ALKE notifications in Android settings."
    }
    if(!s.connected) {
        Text("Runna → Connected Apps & Devices → Calendars → Other Calendar. Copy the private calendar URL. Choose None for completed activities to keep the feed plan-only.",
            color=Palette.textSecondary,style=AlkeType.footnote)
        OutlinedTextField(value=input,onValueChange={input=it},singleLine=true,enabled=!busy,
            visualTransformation=PasswordVisualTransformation(),label={Text("Private iCalendar link")},
            modifier=Modifier.fillMaxWidth())
        Text("Stored encrypted on this phone. ALKE reads the calendar every 3 hours. It never edits Runna.",
            color=Palette.textSecondary,style=AlkeType.footnote)
        Button(onClick={launchAction { val error=RunnaSync.sync(c,input); if(error.isEmpty()) input=""; error }},
            enabled=!busy && input.isNotBlank(),modifier=Modifier.fillMaxWidth()) { Text(if(busy) "Connecting…" else "Connect Runna") }
    } else {
        val last=Instant.ofEpochMilli(s.updated).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm"))
        Text("Last sync · "+last+"   /   Every 3 hours",style=AlkeType.footnote,color=Palette.accent)
        val next=s.entries.filter { it.day>=LocalDate.now() && !it.done }
        if(next.isEmpty()) Text("No upcoming sessions in this feed.",color=Palette.textSecondary)
        next.take(4).forEach { e ->
            Text(e.day.format(DateTimeFormatter.ofPattern("EEE d MMM"))+" · "+e.time+"  "+e.title,
                color=Palette.textPrimary,style=AlkeType.footnote)
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Training reminders",color=Palette.textPrimary,modifier=Modifier.weight(1f))
            Switch(checked=s.remind,enabled=!busy,onCheckedChange={on->
                if(on && !NotificationManagerCompat.from(c).areNotificationsEnabled()) {
                    if(Build.VERSION.SDK_INT>=33) ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else message="Enable notifications in Android settings."
                } else options(remind=on)
            })
        }
        if(s.remind) {
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(30,60,90).forEach { minutes ->
                    FilterChip(selected=s.lead==minutes,onClick={options(lead=minutes)},enabled=!busy,
                        label={Text(minutes.toString()+" min")})
                }
            }
            Text("Approximate lead time. All-day sessions use 06:00 local time. Android may delay delivery.",
                style=AlkeType.footnote,color=Palette.textSecondary)
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Use plan in AI Coach",color=Palette.textPrimary,modifier=Modifier.weight(1f))
            Switch(checked=s.share,enabled=!busy,onCheckedChange={options(share=it)})
        }
        Text(RunnaSync.blocked(c,s) ?: "Plan sharing enabled · Coach uses the calendar alongside your saved goals.",
            style=AlkeType.footnote,color=Palette.accent)
        Text("Share dates, times, workout type, distance, duration, intervals, pace, recovery, exercise names, sets and possible matches with your AI provider. The link and original text stay on this phone.",
            style=AlkeType.footnote,color=Palette.textSecondary)
        Row {
            TextButton(enabled=!busy,onClick={launchAction { RunnaSync.sync(c) }}) { Text(if(busy) "Working…" else "Sync now") }
            TextButton(enabled=!busy,onClick={confirm=true}) { Text("Disconnect") }
        }
        if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Disconnect Runna?")},
            text={Text("Remove this calendar and stop Runna reminders on this phone. Recorded workouts are kept.")},
            confirmButton={TextButton(onClick={confirm=false;launchAction { RunnaSync.disconnect(c); "" }}){Text("Disconnect")}},
            dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
    }
    val status=message.ifBlank { s.error }
    if(status.isNotBlank()) Text(status,color=Palette.textSecondary,style=AlkeType.footnote)
}

@Composable
private fun RunnaRule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.hairline))
}

@Composable
private fun SessionSteps(entry:RunnaCalendar.Entry) {
    val groups=remember(entry) { RunnaTodayList.groups(entry) }
    if(groups.isEmpty()) return
    Column(Modifier.fillMaxWidth().background(Palette.surfaceInset,RoundedCornerShape(Metrics.cornerSm))
        .padding(horizontal=Metrics.space12,vertical=Metrics.space12),
        verticalArrangement=Arrangement.spacedBy(Metrics.space10)) {
        groups.forEachIndexed { index,group ->
            if(index>0) RunnaRule()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(Metrics.space12)) {
                if(group.sets!=null) {
                    Column(Modifier.width(44.dp).background(Palette.accent.copy(alpha=0.10f),
                        RoundedCornerShape(Metrics.cornerBadge)).padding(vertical=Metrics.space6),
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(group.sets.toString(),style=AlkeType.number(17f),color=Palette.accent)
                        Text(if(group.sets==1) "set" else "sets",style=AlkeType.caption,color=Palette.accent)
                    }
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(Metrics.space6)) {
                    group.items.forEach { item ->
                        Row(horizontalArrangement=Arrangement.spacedBy(Metrics.space8)) {
                            if(group.sets==null) Text("•",style=AlkeType.body,color=Palette.accent)
                            Text(item,style=AlkeType.body,color=Palette.textPrimary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpcomingDays(days:Map<LocalDate,List<RunnaCalendar.Entry>>) {
    if(days.isEmpty()) return
    RunnaRule()
    Text("UPCOMING",style=AlkeType.overline,color=Palette.accent)
    days.entries.forEachIndexed { index,(date,entries) ->
        if(index>0) RunnaRule()
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(Metrics.space12)) {
            Column(Modifier.width(48.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Text(date.format(DateTimeFormatter.ofPattern("EEE",Locale.ENGLISH)).uppercase(Locale.ROOT),
                    color=Palette.accent,style=AlkeType.overline)
                Text(date.dayOfMonth.toString(),style=AlkeType.number(20f),color=Palette.textPrimary)
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(Metrics.space10)) {
                entries.forEach { entry ->
                    val label=RunnaTodayList.title(entry.title)
                    val name=label.substringBefore("•").trim().ifBlank { label }
                    val meta=listOfNotNull(entry.time.takeUnless { entry.allDay },
                        label.substringAfter("•","").trim().takeIf { it.isNotEmpty() && !name.contains(it,true) })
                    Text(name,style=AlkeType.body,color=Palette.textPrimary)
                    if(meta.isNotEmpty()) Text(meta.joinToString(" · "),style=AlkeType.caption,color=Palette.textSecondary)
                }
            }
        }
    }
}

@Composable
internal fun RunnaToday(s:RunnaSync.State,workouts:List<WorkoutRow>,charge:Double?,readiness:String,onCoach:()->Unit) {
    if(!s.connected) return
    val today=LocalDate.now()
    var expanded by remember { mutableStateOf(false) }
    val rows=s.entries.filter { it.day==today }
    val upcoming=remember(s.entries,today){RunnaTodayList.upcoming(s.entries,today)}
    val matches=remember(rows,workouts){RunnaCalendar.comparison(rows,workouts)}
    val stale=s.stale || s.error.isNotBlank()
    AlkePanel(Modifier.fillMaxWidth()) {
        Text("RUNNA  ·  TODAY’S TRAINING",color=Palette.accent,style=AlkeType.subhead)
        if(stale) Text("Last saved schedule · Sync needed",color=Palette.textSecondary)
        if(rows.isEmpty()) {
            Text("No session listed today",color=Palette.textPrimary,style=AlkeType.headline)
        }
        for((index,e) in rows.withIndex()) {
            if(index>0) RunnaRule()
            Text(RunnaTodayList.title(e.title),color=Palette.textPrimary,style=AlkeType.headline)
            val actual=matches[e.id]
            Text(e.time+" · "+when {e.done->"Completed in calendar";e.rest->"Planned recovery";else->"Planned"},
                color=Palette.textSecondary,style=AlkeType.footnote)
            if(actual!=null) {
                val km=actual.distanceM?.let { String.format(Locale.US," · %.2f km",it/1000.0) }.orEmpty()
                Text((when(RunnaCalendar.completion(e,actual)) { RunnaCalendar.Completion.COMPLETED_LOCAL -> "Completed in ALKE"; RunnaCalendar.Completion.PARTIAL -> "Partial"; else -> "Recorded match" })+" · "+actual.sport+" · "+((actual.endTs-actual.startTs)/60)+" min"+km,
                    color=Palette.accent,style=AlkeType.footnote)
            }
            if(expanded) SessionSteps(e)
        }
        if(charge!=null) Text("Charge "+charge.toInt()+"% · "+readiness,color=Palette.textPrimary,style=AlkeType.subhead)
        if(!stale && rows.isNotEmpty()) {
            val guidance=when {
                rows.all { it.rest } -> "Keep the planned rest day. Low Effort is expected."
                rows.all { it.done || it.rest || it.id in matches } -> "Review the recorded sessions before adding another workout."
                charge==null -> "Waiting for today’s recovery data."
                readiness=="Strained" || readiness=="Run down" -> "Review your recovery with Coach before a hard session."
                else -> ""
            }
            if(guidance.isNotEmpty()) Text(guidance,color=Palette.textSecondary,style=AlkeType.footnote)
        }
        if(expanded) UpcomingDays(upcoming)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            if(upcoming.isNotEmpty() || rows.any { it.detail.isNotBlank() }) {
                TextButton(onClick={expanded=!expanded}) { Text(if(expanded) "Show less" else "View plan") }
            }
            TextButton(onClick=onCoach) { Text("Open Coach") } }
    }
}

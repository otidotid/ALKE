package com.otidotid.alke.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.otidotid.alke.analytics.*
import com.otidotid.alke.data.WhoopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import kotlin.math.roundToInt

private data class EffortSession(val start: Long, val end: Long, val sport: String,
    val volume: Double? = null, val rating: Double? = null)
private data class EffortView(val baseline: PersonalEffort.Context, val sessions: List<EffortSession>)

@Composable
internal fun PersonalEffortLine(repo: WhoopRepository, device: String, day: LocalDate, score: Double?,
                               refresh: Any?, start: Long) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("alke_session_rpe",0) }
    val zone = ZoneId.systemDefault()
    val profile = remember(context) { ProfileStore.from(context) }
    val maximum = profile.hrMax
    val method = AlkePrefs.effortMethod(context)
    val sex = profile.sex
    // Compare the same scoring method across the whole window. Leave stored scores untouched.
    // Read one day at a time off the UI thread. Cache aggregates only, in a bounded local ring.
    val comparable by produceState<Map<String,Double?>>(emptyMap(),day,maximum,method,device,sex,zone,refresh) {
        withContext(Dispatchers.IO) {
            val cache = context.getSharedPreferences("alke_comparable_cardio_724",0)
            val days = repo.daysMerged(device).associateBy { it.day }
            val from = day.minusDays(90).atStartOfDay(zone).toEpochSecond()
            val until = day.atStartOfDay(zone).toEpochSecond()
            val all = repo.trainingRows(from-28800L,until)
            val result = mutableMapOf<String,Double?>()
            for (ago in 1L..90L) {
                val date = day.minusDays(ago)
                val key = date.toString()
                val rhr = days[key]?.restingHr ?: continue
                val a = date.atStartOfDay(zone).toEpochSecond()
                val b = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
                val spans = PersonalEffort.intervals(all,a,b)
                val stamp = listOf(a,b,maximum,rhr,method.name,sex,spans,repo.hrUnionFingerprint(device,a,b-1)).hashCode()
                val slot = (date.toEpochDay()%91).toString()
                val saved = cache.getString(slot,null)?.split("|")
                result[key] = if (saved?.firstOrNull()==stamp.toString()) saved.getOrNull(1)?.toDoubleOrNull()
                else {
                    val samples = repo.hrSamplesUnion(device,a,b-1,200000)
                    // Sparse partial days must not define a low-load baseline.
                    val enough = samples.asSequence().map { it.ts/3600 }.distinct().take(12).count()>=12
                    val computed = if (!enough) null else StrainScorer.strain(samples,maximum.toDouble(),
                        rhr.toDouble(),method,sex,training=spans)
                    cache.edit().putString(slot,"$stamp|$computed").apply()
                    computed
                }
            }
            value = result
        }
    }
    val data by produceState<EffortView?>(null,day,score,refresh,start,device,comparable) {
        value = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()/1000
            val history = comparable
            val lifts = repo.completedLifts(start,now).mapNotNull { lift ->
                val end = lift.endTs ?: return@mapNotNull null
                if (end <= lift.startTs) return@mapNotNull null
                val sets = repo.completedLiftSets(lift.id).map {
                    LiftMetrics.Row(it.ord,it.exercise,it.isWarmup,it.weightKg,it.reps,it.rpe)
                }
                EffortSession(lift.startTs,end,lift.sport,LiftMetrics.volumeLoadKg(sets),lift.sessionRpe)
            }
            val workouts = repo.trainingRows(start,now).sortedByDescending { TrainingEvidence.strength(it.sport) }
                .map { EffortSession(it.startTs,it.endTs,it.sport) }
            val merged = mutableListOf<EffortSession>()
            for (session in lifts+workouts) {
                if (merged.none { it.start < session.end && session.start < it.end }) merged.add(session)
            }
            EffortView(PersonalEffort.compare(day,score,history),merged.sortedBy { it.start })
        }
    }
    val view = data ?: return
    val baseline = view.baseline
    var open by remember(day) { mutableStateOf(false) }
    val strength = view.sessions.filter { TrainingEvidence.strength(it.sport) }
    val hint = if (strength.isNotEmpty()) " · Strength " + strength.sumOf { (it.end-it.start)/60 } + " min" else ""
    Text("Cardio · " + (baseline.level ?: "Building baseline") + hint + "  ›",
        style=AlkeType.footnote,color=Palette.textSecondary,
        modifier=Modifier.clickable { open=true }.padding(vertical=7.dp,horizontal=2.dp))
    if (open) AlertDialog(onDismissRequest={ open=false },containerColor=Palette.surfaceRaised,
        title={ Text("Your effort",color=Palette.textPrimary) },
        text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            fun number(x: Double) = UnitFormatter.effortDisplay(x,UnitPrefs.effortScale(context))
            Text("Today so far compared with ${baseline.count} comparable calendar days in the last 90. Light and high mark the lower and upper quarters. A lighter day can be planned.",color=Palette.textSecondary)
            if (baseline.acute!=null && baseline.chronic!=null)
                Text("Through yesterday · 7d trend ${number(baseline.acute)} · 42d trend ${number(baseline.chronic)}",color=Palette.textPrimary)
            Text(if (AlkePrefs.effortMethod(context)==StrainScorer.Method.EDWARDS)
                "Cardio counts measured HR once. Recorded exercise uses % of max HR. Background activity uses HR reserve. Training zones keep your usual settings."
                else "Cardio uses your Banister setting.",color=Palette.textSecondary)
            if (view.sessions.isNotEmpty()) Text("Optional · Rate the whole session from 1 (very easy) to 10 (maximal). Minutes × rating measures perceived load separately from cardio. Ratings stay on this device.",color=Palette.textSecondary)
            for (s in view.sessions) key(s.start,s.end) {
                val k = "${s.start}_${s.end}_${s.sport}"
                var r by remember(k) { mutableStateOf(prefs.getInt(k,0)) }
                val sec = (s.end-s.start).toInt()
                val time = Instant.ofEpochSecond(s.start).atZone(zone).toLocalTime().toString().take(5)
                Text("$time · ${s.sport} · ${sec/60} min",color=Palette.textPrimary)
                s.volume?.let { Text("Volume · ${it.roundToInt()} kg lifted",color=Palette.textSecondary) }
                val rating = s.rating ?: r.takeIf { it>0 }?.toDouble()
                LiftMetrics.sessionLoad(rating,sec)?.let { Text("Perceived load · ${it.roundToInt()} AU",color=Palette.textSecondary) }
                if (s.rating==null) {
                    Text(if (r==0) "Unrated" else "Effort $r / 10",color=Palette.textPrimary)
                    Slider(value=r.toFloat(),onValueChange={ r=it.roundToInt()
                        prefs.edit().putInt(k,r).apply() },valueRange=0f..10f,steps=9)
                }
            }
        } },confirmButton={ TextButton(onClick={open=false}) { Text("Done") } })
}

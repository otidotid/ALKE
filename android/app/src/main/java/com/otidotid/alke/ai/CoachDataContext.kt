package com.otidotid.alke.ai

import android.content.Context
import com.otidotid.alke.analytics.DaytimeStress
import com.otidotid.alke.analytics.HrvAnalyzer
import com.otidotid.alke.analytics.HydrationStore
import com.otidotid.alke.analytics.TotalCaloriesEngine
import com.otidotid.alke.analytics.FitnessAgeV4Snapshot
import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.FoodIntakeRepository
import com.otidotid.alke.data.MoodStore
import com.otidotid.alke.data.NutritionTotals
import com.otidotid.alke.data.WhoopRepository
import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.ui.AlkePrefs
import com.otidotid.alke.ui.ProfileStore
import com.otidotid.alke.ui.SleepHypopneaData
import com.otidotid.alke.ui.dailyCaffeineClock
import com.otidotid.alke.ui.loadDailyCaffeineLogs
import com.otidotid.alke.ui.mainSleepSpan
import com.otidotid.alke.ui.selectedDaytimeStressMode
import com.otidotid.alke.ui.stepsForDay
import com.otidotid.alke.ui.buildHostedSleepModel
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Read-only, consent-gated evidence. Never sends raw sensor records or changes a score. */
internal object CoachDataContext {
    internal data class Window(val day: LocalDate, val from: Long, val until: Long, val explicit: Boolean,
        val days: Int = 1, val issue: String? = null)

    private val datePattern = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
    private val range = Regex("""(?i)(?<![\d-])(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|pagi|siang|sore|malam)?\s*(?:-|–|—|to|and|until|sampai|hingga|s/d)\s*(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|pagi|siang|sore|malam)?(?![\d-])""")
    private val point = Regex("""(?i)\b(?:at|jam|pukul|around|sekitar)\s+(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|pagi|siang|sore|malam)?\b""")
    private val daysPattern = Regex("""(?i)\b(?:last|past|previous)\s+(\d{1,2})\s+days?\b|\b(\d{1,2})\s+hari\s+(?:terakhir|lalu)\b""")
    private val clockFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX", Locale.US)

    private fun clock(h: String, m: String, meridiem: String): LocalTime? {
        val hour = h.toIntOrNull() ?: return null
        val minute = m.toIntOrNull() ?: 0
        val suffix = meridiem.lowercase(Locale.ROOT)
        if (minute !in 0..59 || hour !in 0..23) return null
        val h = when (suffix) {
            "" -> hour
            "am","pm" -> if(hour in 1..12) hour%12 + (if(suffix=="pm") 12 else 0) else return null
            "pagi" -> if(hour in 0..11) hour else return null
            "siang","sore","malam" -> when {
                hour>=13 -> hour
                hour==12 && suffix=="malam" -> 0
                hour==12 -> 12
                hour in 1..11 -> hour+12
                else -> return null
            }
            else -> return null
        }
        return LocalTime.of(h,minute)
    }

    internal fun window(question: String, now: ZonedDateTime): Window {
        val q = question.lowercase(Locale.ROOT)
        val today = now.toLocalDate()
        val zone = now.zone
        val epoch = now.toEpochSecond()
        val dates = datePattern.findAll(q).map { it.value }.toList()
        val parsed = dates.firstOrNull()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val day = parsed ?: when {
            Regex("""\b(day before yesterday|dua hari lalu|kemarin lusa)\b""").containsMatchIn(q) -> today.minusDays(2)
            Regex("""\b(yesterday|kemarin)\b""").containsMatchIn(q) -> today.minusDays(1)
            else -> today
        }
        val n = daysPattern.find(q)?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).toIntOrNull() }
            ?: when {
                Regex("""\b(last week|this week|minggu ini|minggu lalu|weekly)\b""").containsMatchIn(q) -> 7
                Regex("""\b(last month|this month|bulan ini|bulan lalu|monthly)\b""").containsMatchIn(q) -> 30
                else -> 1
            }
        // ISO date tokens must not be mistaken for times.
        val timeText = datePattern.replace(q, " ")
        val r = range.findAll(timeText).firstOrNull { match ->
            val g=match.groupValues
            g[2].isNotBlank() || g[3].isNotBlank() || g[5].isNotBlank() || g[6].isNotBlank() ||
                Regex("""\b(jam|pukul|between|around|at|sekitar)\s*$""").containsMatchIn(timeText.substring(0,match.range.first))
        }
        val p = if (r == null) point.find(timeText) else null
        val startDay = day.minusDays((n.coerceIn(1, 90)-1).toLong())
        val start = startDay.atStartOfDay(zone).toEpochSecond()
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toEpochSecond()
        if (dates.size > 1 || (dates.isNotEmpty() && parsed == null))
            return Window(day,start,start,true,issue="Multiple or invalid calendar dates; ask which exact date/window.")
        if (day > today) return Window(day,start,start,true,issue="Requested date is in the future; no observations yet.")
        if (r != null) {
            val g=r.groupValues
            // Do not infer AM/PM when the endpoints conflict or the date is ambiguous.
            if(g[2].isBlank() && g[3].isBlank() && g[5].isBlank() && g[6].isBlank() &&
                (g[1].toIntOrNull() ?: 24)<=12 && (g[4].toIntOrNull() ?: 24)<=12)
                return Window(day,start,start,true,issue="Clock range needs AM/PM or 24-hour time.")
            val a=clock(g[1],g[2],g[3].ifBlank { g[6] })
            val b=clock(g[4],g[5],g[6].ifBlank { g[3] })
            if(a==null || b==null || a==b) return Window(day,start,start,true,issue="Ambiguous or invalid time range.")
            val from=day.atTime(a).atZone(zone).toEpochSecond()
            val end=(if(b<a) day.plusDays(1) else day).atTime(b).atZone(zone).toEpochSecond()
            return Window(day,from,minOf(end,epoch),true,issue=if(from>=epoch) "Requested interval has not occurred yet." else null)
        }
        if (p != null) {
            val g=p.groupValues
            val a=clock(g[1],g[2],g[3]) ?: return Window(day,start,start,true,issue="Invalid clock time.")
            val from=day.atTime(a).atZone(zone).toEpochSecond()
            // A point question returns a small explicitly labelled surrounding window.
            val f=maxOf(start,from-300)
            return Window(day,f,minOf(from+300,epoch),true,issue=if(f>=epoch) "Requested time has not occurred yet." else null)
        }
        if(Regex("""\b(now|right now|currently|sekarang|saat ini|real.time|live)\b""").containsMatchIn(q) &&
            Regex("""\b(hr|heart rate|heart-rate|detak jantung|bpm|hrv|stress|stres)\b""").containsMatchIn(q))
            return Window(today,maxOf(today.atStartOfDay(zone).toEpochSecond(),epoch-900),epoch,true)
        return Window(day,start,minOf(dayEnd,epoch),false,n.coerceIn(1,90))
    }

    internal fun bucketSeconds(seconds: Long): Long = when {
        seconds<=2*3600 -> 60
        seconds<=6*3600 -> 300
        else -> 3600
    }
    private fun stamp(ts: Long, zone: ZoneId) = Instant.ofEpochSecond(ts).atZone(zone).format(clockFormat)
    private fun num(v: Double?) = v?.takeIf { it.isFinite() }?.let { String.format(Locale.US,"%.1f",it) } ?: "unknown"
    private fun safe(s:String) = s.replace(Regex("""[\r\n\t]+""")," ").take(120)
    private suspend fun <T> attempt(read: suspend () -> T): T? = try { read() }
        catch(c:CancellationException){throw c} catch(_:Exception){null}

    suspend fun build(ctx:Context, repo:WhoopRepository, device:String, days:List<DailyMetric>,
        question:String, includeSignals:Boolean, workouts:suspend (Long,Long)->List<WorkoutRow>,
        now:ZonedDateTime=ZonedDateTime.now()):String {
        val w=window(question,now)
        val zone=now.zone
        val q=question.lowercase(Locale.ROOT)
        val sections=mutableListOf<String>()
        sections += "LOCAL CLOCK: ${now.format(clockFormat)}; zone ${zone.id}. Today is incomplete until midnight. Requested scope: ${w.day}, ${w.days} day(s); ${stamp(w.from,zone)} through ${stamp(w.until,zone)} (end exclusive)."
        if(w.issue!=null || w.until<=w.from) return (sections+("REQUEST LIMIT: "+(w.issue ?: "No elapsed interval."))).joinToString("\n")
        val recap=Regex("""\b(recap|summary|review|overview|summari[sz]e|ringkas|rekap|evaluasi|kondisi|how am i|how was my day|how is my day)\b""").containsMatchIn(q)
        fun has(pattern:String)=Regex(pattern,RegexOption.IGNORE_CASE).containsMatchIn(q)
        val hrWanted=recap || has("""\b(hr|heart rate|heart-rate|bpm|detak jantung|pulse|nadi|cardio|stress|stres)\b""")
        val hrvWanted=recap || has("""\b(hrv|rmssd|variability|stress|stres)\b""")
        val stressWanted=recap || has("""\b(stress|stres|tegang|relax|calm)\b""")
        val sleepWanted=recap || has("""\b(sleep|tidur|nap|bedtime|wake|hypopnea|apnea|recovery|readiness|rest)\b""")
        val key=w.day.toString()
        val startKey=w.day.minusDays((w.days-1).toLong()).toString()
        val endDay=now.toLocalDate()
        val dayRows=days.filter { it.day in startKey..key }.sortedByDescending { it.day }.take(90)
        val stepReadings = attempt {
            if (com.otidotid.alke.helio.HelioLab.enabled &&
                repo.pairedDevices().any { it.id == com.otidotid.alke.helio.HelioLab.ID })
                repo.resolvedDailySteps(device,startKey,key) else emptyMap()
        }.orEmpty()
        fun stepText(d: DailyMetric): String = stepReadings[d.day]?.let {
            "${it.value} (${it.source}${if(it.partial) "; incomplete coverage" else ""})"
        } ?: (d.steps?.toString() ?: "unknown")

        sections += if(dayRows.isEmpty()) "DATED DAILY METRICS: no merged daily row for $startKey..$key; this is not proof of absent sensor data."
        else "DATED DAILY METRICS (saved daily rows, not interval or live readings):\n"+dayRows.joinToString("\n"){d->
            "${d.day}: charge ${num(d.recovery)}, effort ${num(d.strain)}, RHR ${d.restingHr ?: "unknown"} bpm, HRV ${num(d.avgHrv)} ms, sleep ${num(d.totalSleepMin)} min, efficiency ${num(d.efficiency)}, deep ${num(d.deepMin)} min, REM ${num(d.remMin)} min, light ${num(d.lightMin)} min, disturbances ${d.disturbances ?: "unknown"}, sleep SpO2 ${num(d.spo2Pct)}%, respiration ${num(d.respRateBpm)}/min, skin temperature absolute ${num(d.skinTempC)} C, stored skin temperature field ${num(d.skinTempDevC)} C (may be absolute or deviation by source), steps ${stepText(d)}"
        }
        if(includeSignals && w.days==1) {
            val helio = attempt { com.otidotid.alke.helio.HelioVendorInputs.coachSummary(repo,w.from,w.until) }
            if(!helio.isNullOrBlank()) sections += "HELIO VENDOR EVIDENCE (bounded requested interval; comparison only):\n"+helio
        }
        if(w.days==1 && (hrWanted || hrvWanted)) {
            val width=bucketSeconds(w.until-w.from)
            if(hrWanted) {
                val buckets=attempt { repo.hrBucketsUnion(device,w.from,w.until-1,width) }
                sections += when {
                    buckets==null -> "HR WINDOW: repository read unavailable; not evidence of no recordings."
                    buckets.isEmpty() -> "HR WINDOW: no readable stored HR buckets in this exact local interval; recording/sync cause unknown."
                    else -> "HR WINDOW: ${width/60}-minute buckets (existing chart resolver; avg/min/max bpm, no full-coverage claim), ${buckets.size} non-empty buckets; missing buckets unknown.\n"+
                        buckets.sortedBy{it.bucket}.take(130).joinToString("\n"){b-> "HR ${stamp(maxOf(b.bucket,w.from),zone)} avg ${num(b.avgBpm)} min ${num(b.minBpm)} max ${num(b.maxBpm)} bpm"}
                }
                if(w.day==endDay && w.until==now.toEpochSecond()) {
                    val latest=attempt { repo.hrSamplesUnion(device,maxOf(w.from,w.until-900),w.until-1,limit=5000).maxByOrNull { it.ts } }
                    sections += latest?.let { "Latest stored HR: ${it.bpm} bpm at ${stamp(it.ts,zone)}; age ${w.until-it.ts}s; not direct live stream." }
                        ?: "Latest stored HR in last 15 minutes unavailable; live stream not inspected."
                }
            }
            if(hrvWanted) {
                val rr=attempt { repo.rrIntervalsUnion(device,w.from,w.until-1,limit=200_000) }
                val rolling=rr?.takeIf{it.size<200_000}?.let { HrvAnalyzer.rollingRmssd(it,windowSec=HrvAnalyzer.DEFAULT_ROLLING_WINDOW_SEC,stepSec=maxOf(60,width.toInt())) }
                sections += if(rolling.isNullOrEmpty()) "HRV WINDOW: clean rolling RMSSD unavailable or input capped; do not infer zero."
                else "HRV WINDOW: existing chart's trailing 5-minute RMSSD (ms), sampled approximately every ${maxOf(60,width.toInt())/60} min; timestamp is window end; gaps not filled.\n"+
                    rolling.take(130).joinToString("\n"){(t,v)-> "HRV ${stamp(t,zone)} ${num(v)} ms"}
            }
        } else if(w.days>1 && (hrWanted||hrvWanted)) sections += "Multi-day scope uses dated daily summaries, not minute-level history. Ask for a specific date to retrieve intraday data."
        if(stressWanted && w.days==1) {
            if(Instant.ofEpochSecond(w.until-1).atZone(zone).toLocalDate()!=w.day)
                sections += "Stress timeline below is for the first local day of this cross-midnight interval only; request the second day separately."
            // Full local day is essential: the real stress lens uses calm hours / personal baseline.
            val start=w.day.atStartOfDay(zone).toEpochSecond()
            val end=minOf(w.day.plusDays(1).atStartOfDay(zone).toEpochSecond(),now.toEpochSecond())
            val result=attempt {
                val hr=repo.hrSamplesUnion(device,start,end-1,200_000)
                val rr=repo.rrIntervalsUnion(device,start,end-1,200_000)
                val gravity=repo.gravitySamplesUnion(device,start,end-1,200_000)
                if(hr.size>=200_000 || rr.size>=200_000 || gravity.size>=200_000) null else {
                    val mode=selectedDaytimeStressMode(repo,device,w.day,zone,AlkePrefs.stressPersonalBaseline(ctx))
                    val offset=zone.rules.getOffset(Instant.ofEpochSecond(start)).totalSeconds.toLong()
                    val vendor = com.otidotid.alke.helio.HelioVendorInputs.ambulatory(
                        com.otidotid.alke.helio.HelioVendorInputs.minutes(repo,start,end))
                    DaytimeStress.analyze(hr,rr,gravity,offset,mode,includeTimeline=true,vendorAmbulatoryMinutes=vendor) to
                        (if(mode is DaytimeStress.ScoringMode.BaselineRelative) "personal baseline" else "day-relative baseline")
                }
            }
            if(result==null) sections += "STRESS: same-screen engine read unavailable or capped; no conclusion."
            else {
                val (s,mode)=result
                val points=s.timeline.filter{it.startTs<w.until && it.startTs+DaytimeStress.bucketSeconds>w.from}
                sections += "STRESS WINDOW (ALKE DaytimeStress, $mode; scale 0-3, 60-min windows sampled every 30 min; overlapping windows are not independent; no psychological diagnosis). Full-day mean ${num(s.dayMean)}; high minutes ${if(s.dayMean==null) "unknown" else s.highStressMinutes}; activity-masked hours ${s.activityMaskedHours}.\n"+
                    if(points.isEmpty()) "No scored or returned windows in requested interval." else points.joinToString("\n"){p->
                        "Stress ${stamp(p.startTs,zone)}–${stamp(p.startTs+3600,zone)}: ${if(p.maskedForActivity) "masked for activity" else num(p.level)}; ${if(p.startTs+3600>end) "partial window; " else ""}HR ${num(p.meanHr)}; RMSSD ${num(p.rmssd)}"
                    }
            }
        }
        if(sleepWanted && w.days==1) {
            val sleep=attempt {
                val start=w.day.minusDays(2).atStartOfDay(zone).toEpochSecond()
                val stop=minOf(w.day.plusDays(1).atStartOfDay(zone).toEpochSecond(),now.toEpochSecond())
                val rows=WhoopRepository.mergeSleepRichness(repo.sleepSessionsUnion(device,start,stop),
                    repo.computedSleepSessionsUnion(device,start,stop)) { Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate().toString() }
                    .filter { it.endTs<=stop && it.endTs>it.effectiveStartTs && Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate()==w.day }
                val habit=repo.habitualMidsleepSec(device)
                val span=mainSleepSpan(rows,habit)
                val model=buildHostedSleepModel(repo,device,days)
                buildString {
                    append("SLEEP WAKE-DATE $key: ")
                    if(span==null) append("main sleep timing unavailable.") else {
                        append("main sleep ${stamp(span.first,zone)} to ${stamp(span.second,zone)}. ")
                        val assessment=SleepHypopneaData.cached(ctx,device,span.second)
                        append("Cached combined breathing screening ${assessment?.risk?.name ?: "unavailable"} (wellness screening, not diagnosis; cannot distinguish apnea/hypopnea).")
                        assessment?.vendorRecordsPerSessionHour?.let { append(" Helio oxygen-drop records $it per selected session hour, not AHI, ODI or hypopnea count.") }
                    }
                    if(habit!=null) append(" Learned habitual midsleep: ${habit/3600}h ${(habit%3600)/60}m local clock (not a fixed bedtime).")
                    val debt=model?.trendDates?.indexOf(key)?.takeIf{it>=0}?.let{model?.trendDebtHours?.getOrNull(it)}
                    if(debt!=null) append(" Sleep model dated debt ${num(debt)} h.")
                    for(r in rows.take(12)) append("\nRecorded sleep block ${stamp(r.effectiveStartTs,zone)} to ${stamp(r.endTs,zone)}; efficiency ${num(r.efficiency)}, HRV ${num(r.avgHrv)} ms.")
                }
            }
            sections += sleep ?: "SLEEP: data read unavailable."
        }
        if(recap || has("""\b(workout|training|exercise|activity|jalan|lari|latihan|aktivitas|steps|langkah|distance|jarak|pace|treadmill)\b""")) {
            val rows=attempt { workouts(w.from,w.until-1) }?.filter{it.endTs>w.from && it.startTs<w.until && it.endTs<=now.toEpochSecond()}
            sections += if(rows==null) "WORKOUT: local query unavailable." else if(rows.isEmpty()) "WORKOUT: no visible completed sessions in requested interval; incidental activity may not be logged."
            else "WORKOUT: ${rows.size} visible sessions overlapping interval (max 20 shown; complete session values, not clipped to query):\n"+
                rows.take(20).joinToString("\n"){r->"${safe(r.sport)} ${stamp(r.startTs,zone)} to ${stamp(r.endTs,zone)}; duration ${num(r.durationS?.div(60))} min; avg HR ${r.avgHr ?: "unknown"}; max HR ${r.maxHr ?: "unknown"}; distance ${num(r.distanceM?.takeIf { it>0 && it.isFinite() })} m; average pace ${num(com.otidotid.alke.analytics.WorkoutPaceVo2Engine.paceSecPerKm(r).takeIf { com.otidotid.alke.analytics.WorkoutSport.isOnFoot(r.sport) })} sec/km; energy ${num(r.energyKcal)} kcal; effort ${num(r.strain)}"}
        }
        if(w.days==1 && (recap || has("""\b(steps|langkah|calories|calorie|kalori|energy|expenditure|burn)\b"""))) {
            val activity=attempt {
                val apple=repo.appleDaily("apple-health",key,key)
                val hc=repo.appleDaily("health-connect",key,key)
                val saved=dayRows.firstOrNull{it.day==key}
                val importedSteps=stepsForDay(apple,hc,key)
                val measured=saved?.steps
                val estimate=repo.metricSeriesComputedUnion(device,"steps_est",key,key).lastOrNull()?.value
                val wearChoice=stepReadings[key]
                val steps=wearChoice?.value ?: measured ?: importedSteps ?: estimate?.roundToInt()
                val stepProvenance=wearChoice?.let { it.source + if(it.partial) "; incomplete coverage" else "" }
                    ?: if(measured!=null||importedSteps!=null) "stored measured/imported" else if(estimate!=null) "estimated" else "unavailable"
                val importedActive=(apple+hc).firstNotNullOfOrNull{it.activeKcal?.takeIf{v->v>0}}
                val localActive=repo.resolvedSeries("active_kcal","my-whoop",key,key,strapDeviceId=device).points.lastOrNull()?.value
                val active=importedActive ?: localActive
                val profile=ProfileStore.from(ctx)
                val energy=TotalCaloriesEngine.breakdown(active,profile.weightKg,profile.heightCm,profile.age,profile.sex,
                    if(w.day==endDay) now.hour*60+now.minute else TotalCaloriesEngine.MINUTES_PER_DAY,true)
                "ACTIVITY DAILY $key (not interval): steps ${steps ?: "unknown"} ($stepProvenance); active energy ${num(active)} kcal; total expenditure ${if(active!=null&&energy.restingKcal>0) num(energy.totalKcal) else "unknown"} kcal (estimated, current day partial; do not add workout calories twice)."
            }
            sections += activity ?: "ACTIVITY DAILY: unavailable."
        }
        if(recap || has("""\b(food|nutrition|calorie|kalori|makan|protein|intake|diet)\b""")) {
            val food=attempt { FoodIntakeRepository.get(ctx.applicationContext).entriesForDay(key) }
            sections += if(food==null) "NUTRITION $key: read unavailable." else if(food.isEmpty()) "NUTRITION $key: no confirmed entries; consumption unknown, not zero."
            else NutritionTotals.from(food).let { "NUTRITION $key: confirmed logged ${num(it.caloriesKcal)} kcal, protein ${num(it.proteinGrams)} g, carbs ${num(it.carbohydrateGrams)} g, fat ${num(it.fatGrams)} g, fiber ${num(it.fiberGrams)} g; ${food.size} entries; log completeness unknown." }
        }
        if(recap || has("""\b(hydration|water|fluid|air|minum|hidrasi)\b""")) {
            val total=attempt { (repo.metricSeries(HydrationStore.SOURCE_ID,HydrationStore.KEY,key,key)+
                repo.metricSeries(HydrationStore.SOURCE_ID,HydrationStore.KEY_IMPORTED,key,key)).takeIf{it.isNotEmpty()}?.sumOf{it.value} }
            sections += "HYDRATION $key: logged manual+imported ${num(total)} ml; no entries means unknown consumption."
        }
        if(includeSignals) {
            if(recap || has("""\b(journal|mood|caffeine|cafe|coffee|tea|kopi|kafein|habit|jurnal)\b""")) {
                val journal=attempt { (repo.journal("my-whoop",key,key)+repo.journal("alke-journal",key,key)).associateBy{it.question}.values.toList() }
                val mood=attempt { MoodStore(repo).mood(key) }
                val caffeine=attempt { loadDailyCaffeineLogs(ctx).firstOrNull{it.day==key} }
                sections += "JOURNAL $key: "+(journal?.takeIf{it.isNotEmpty()}?.take(30)?.joinToString("; "){e->"${safe(e.question)}=${if(e.answeredYes) "yes" else "no"}${e.numericValue?.let{" (recorded numeric ${num(it)}, units not supplied)"} ?: ""}"} ?: "no readable entries; unknown")
                sections += "MOOD $key: ${num(mood)} on 1–5 self-reported scale."
                sections += caffeine?.let{"CAFFEINE $key: ${it.volumeMl} ml logged beverage volume, last ${it.lastMinutes?.let(::dailyCaffeineClock) ?: "not logged"}, type ${it.beverage ?: "unknown"}; caffeine dose mg not inferred."} ?: "CAFFEINE $key: no daily log available."
            }
            if(recap || has("""\b(fitness age|alke age|vo2|vo₂|aging|longevity)\b""")) {
                val age=attempt { repo.latestMetricComputedUnion(device,"fitness_age") }
                val vo2=attempt { repo.latestMetricComputedUnion(device,"vo2max_est") }
                sections += "SAVED FITNESS SNAPSHOTS (not necessarily current day): Fitness Age ${age?.let{"${num(it.value)} on ${it.day}"} ?: "unknown"}; VO2 Max ${vo2?.let{"${num(it.value)} on ${it.day}"} ?: "unknown"}."
                val snap=age?.let { a -> attempt { FitnessAgeV4Snapshot.from(repo.scoreInputDetails(a.deviceId,a.day,"fitness_age"),a.deviceId,a.day) } }
                if(snap!=null) sections += "Fitness Age V4 published input snapshot ${snap.day}: timing nights ${num(snap.timingNights)}, onset shift ${num(snap.onsetShift)} min, wake shift ${num(snap.wakeShift)} min, FFMI ${num(snap.ffmi)}, aerobic days ${num(snap.aerobicDays)}, observed equivalent min/week lower bound ${num(snap.equivalentMinutes)}. Explain only; no recalculation."
            }
        } else sections += "Optional signals not shared; journal/mood/caffeine/fitness and lab details withheld."
        // Bounded complete sections; prioritise the exact intraday request over historical context.
        val ordered=if(w.explicit) sections.take(1)+sections.drop(1).sortedBy{if(it.startsWith("HR ")||it.startsWith("HRV ")||it.startsWith("Latest stored HR")||it.startsWith("STRESS")) 0 else 1} else sections
        val out=StringBuilder()
        for(s in ordered) {
            if(out.length+s.length+2>18_000) {out.append("\nEvidence budget reached; some sections omitted, not absent from app.");break}
            if(out.isNotEmpty())out.append("\n\n")
            out.append(s)
        }
        return out.toString()
    }
    /** Use prior explicit user time only for a clearly linked follow-up; never assistant guesses. */
    internal fun queryForRetrieval(current: String, previousUser: String?, now: ZonedDateTime): String {
        if(previousUser.isNullOrBlank()) return current
        val q=current.lowercase(Locale.ROOT)
        val follow=Regex("""(?i)^(and |what about |how about |bagaimana |kalau |terus |lalu )""").containsMatchIn(q.trim()) ||
            Regex("""(?i)\b(same time|that time|same window|jam itu|waktu itu|periode itu)\b""").containsMatchIn(q)
        if(!follow || window(current,now).explicit || datePattern.containsMatchIn(q) ||
            Regex("""(?i)\b(today|yesterday|tomorrow|hari ini|kemarin|besok|last night|semalam|last week)\b""").containsMatchIn(q)) return current
        val prev=window(previousUser,now)
        if(!prev.explicit || prev.issue!=null || prev.until<=prev.from) return current
        val from=Instant.ofEpochSecond(prev.from).atZone(now.zone)
        val until=Instant.ofEpochSecond(prev.until).atZone(now.zone)
        val format=DateTimeFormatter.ofPattern("HH:mm",Locale.US)
        return current+" (same requested interval: "+from.toLocalDate()+" "+from.format(format)+"–"+until.format(format)+")"
    }
}

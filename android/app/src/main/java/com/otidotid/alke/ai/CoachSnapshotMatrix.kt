package com.otidotid.alke.ai

import android.content.Context
import androidx.room.InvalidationTracker
import com.otidotid.alke.data.DailyMetric
import com.otidotid.alke.data.WorkoutRow
import com.otidotid.alke.data.WhoopDatabase
import com.otidotid.alke.data.SecurePrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** Read-only presentation matrix. The resolved database remains authoritative.
 * Rebuild locally after invalidation; send only compact baseline and changed days.
 * Never acknowledge a failed inference. No dependence on remote conversation storage. */
internal object CoachSnapshotMatrix {
    private val lock = Mutex()
    private val changes = AtomicLong(0)
    private var observed = false
    private var lastGeneration = -1L
    private var lastReadMs = 0L
    private var current: Snapshot? = null
    private val invalidatedAt=mutableMapOf<String,Long>()
    private var cachedInputs: Inputs?=null
    private data class Inputs(val scope:String,val fingerprints:Map<String,String>,val daily:List<DailyMetric>,val workouts:List<WorkoutRow>)
    internal fun dirtyDays(old:Map<String,String>,new:Map<String,String>,today:String):Set<String> =
        (old.keys+new.keys).filterTo(linkedSetOf()) { old[it]!=new[it] }.apply { add(today) }
    private const val MAX_CACHE = 6_000_000
    private const val MAX_DELTA = 24
    private fun prefs(ctx: Context) = SecurePrefs.of(ctx.applicationContext, "personal_coach_snapshot_v1")
    data class Day(val health: String, val train: String, val hash: String)
    data class Snapshot(val scope: String, val at: Long, val days: Map<String, Day>,
        val overview: String, val history: String)
    data class View(val snapshot: Snapshot?, val fresh: Boolean, val text: String,
        val acknowledged: Map<String, String>, val ackScope: String)
    data class Delta(val updated: List<String>, val deleted: List<String>)
    fun diff(previous: Map<String, String>, latest: Map<String, String>): Delta =
        Delta(latest.keys.filter { previous[it] != latest[it] }.sortedDescending(),
            previous.keys.filter { it !in latest }.sortedDescending())
    fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun num(v: Number?): String = v?.toDouble()?.takeIf { it.isFinite() }?.let {
        String.format(Locale.US, "%.1f", it)
    } ?: "?"
    private fun mean(values: List<Number?>): String {
        val valid = values.mapNotNull { it?.toDouble()?.takeIf { n -> n.isFinite() } }
        return if (valid.isEmpty()) "?" else num(valid.average()) + "(n=" + valid.size + ")"
    }
    private fun health(d: DailyMetric): String =
        "charge " + num(d.recovery) + "; effort " + num(d.strain) +
        "; sleep min " + num(d.totalSleepMin) + "; HRV ms " + num(d.avgHrv) +
        "; RHR " + num(d.restingHr) + "; steps " + num(d.steps) +
        "; SpO2 " + num(d.spo2Pct) + "; respiration " + num(d.respRateBpm) +
        "; skin temp stored " + num(d.skinTempDevC)
    private fun workouts(rows: List<WorkoutRow>): String = rows.groupBy { it.sport }.toSortedMap()
        .entries.joinToString("; ") { (sport, sessions) ->
            val d = sessions.mapNotNull { it.distanceM?.takeIf { v -> v.isFinite() && v > 0 } }
            val t = sessions.mapNotNull { it.durationS?.takeIf { v -> v.isFinite() && v >= 0 } }
            sport + " " + sessions.size + "x, " +
                (if (d.isEmpty()) "km ?" else num(d.sum()/1000) + "km (" + d.size + "/" + sessions.size + ")") +
                ", " + (if (t.isEmpty()) "min ?" else num(t.sum()/60) + "min (" + t.size + "/" + sessions.size + ")")
        }
    private fun averages(rows: List<DailyMetric>): String =
        "charge " + mean(rows.map { it.recovery }) + "; effort " + mean(rows.map { it.strain }) +
        "; sleep min " + mean(rows.map { it.totalSleepMin }) + "; HRV ms " + mean(rows.map { it.avgHrv }) +
        "; RHR " + mean(rows.map { it.restingHr })
    fun make(scope: String, now: ZonedDateTime, metrics: List<DailyMetric>, sessions: List<WorkoutRow>): Snapshot {
        val today = now.toLocalDate()
        val daily = metrics.filter { it.day <= today.toString() }.associateBy { it.day }.toSortedMap()
        val done = sessions.filter { it.endTs <= now.toEpochSecond() }
            .sortedWith(compareBy<WorkoutRow> { it.startTs }.thenBy { it.source }.thenBy { it.sport })
        fun date(w: WorkoutRow) = Instant.ofEpochSecond(w.startTs).atZone(now.zone).toLocalDate().toString()
        val byDay = done.groupBy(::date)
        val days = (daily.keys + byDay.keys).sorted().associateWith { day ->
            val rows = byDay[day].orEmpty()
            val exact = daily[day]?.toString().orEmpty() + "|" + rows.joinToString("\n") {
                listOf(it.startTs, it.endTs, it.sport, it.source, it.durationS, it.distanceM,
                    it.avgHr, it.maxHr, it.strain, it.notes, it.zonesJSON).joinToString("|")
            }
            Day(daily[day]?.let(::health).orEmpty(), workouts(rows), hash(exact))
        }
        val overview = buildString {
            append("Local coverage: Health ").append(daily.keys.firstOrNull() ?: "none").append(" to ")
                .append(daily.keys.lastOrNull() ?: "none").append(" (").append(daily.size).append(" days); Train ")
                .append(byDay.keys.minOrNull() ?: "none").append(" to ").append(byDay.keys.maxOrNull() ?: "none")
                .append(" (").append(done.size).append(" completed sessions). Locally readable resolved records only; archived/raw data not included. Unknown is not zero.\n")
            append("30-day observed Health baseline: ").append(averages(daily.filterKeys { it >= today.minusDays(29).toString() }.values.toList())).append("\n")
            for (window in listOf(7L, 30L, 90L, 365L)) {
                append("Last ").append(window).append(" calendar days Train: ")
                    .append(workouts(done.filter { date(it) >= today.minusDays(window-1).toString() }).ifBlank { "no visible completed sessions" }).append("\n")
            }
            append("Last 3 calendar days (today partial):\n")
            for (offset in 0L..2L) {
                val day = today.minusDays(offset).toString()
                val row = days[day]
                append(day).append(": ").append(row?.health?.ifBlank { "health unknown" } ?: "health unknown")
                    .append(" | ").append(row?.train?.ifBlank { "no visible completed sessions" } ?: "no visible completed sessions").append("\n")
            }
            val todaySessions = byDay[today.toString()].orEmpty()
            append("Today's completed sessions: ")
            if (todaySessions.isEmpty()) append("none visible")
            todaySessions.takeLast(20).forEach { w ->
                append(Instant.ofEpochSecond(w.startTs).atZone(now.zone).toLocalTime().toString().take(5))
                    .append(" ").append(w.sport).append(" ").append(num(w.durationS?.div(60))).append("min ")
                    .append(num(w.distanceM?.takeIf { it>0 }?.div(1000))).append("km HR ").append(num(w.avgHr))
                    .append(if(com.otidotid.alke.analytics.WorkoutSport.isOnFoot(w.sport)) " avg pace "+num(com.otidotid.alke.analytics.WorkoutPaceVo2Engine.paceSecPerKm(w))+" sec/km" else "").append("; ")
            }
        }
        val monthKeys = days.keys.map { it.take(7) }.distinct().sortedDescending()
        val healthMonths = daily.values.groupBy { it.day.take(7) }
        val trainMonths = done.groupBy { date(it).take(7) }
        val history = buildString {
            append("Historical summary (calendar months; original sport labels, partial months possible):\n")
            for (month in monthKeys.take(24)) {
                append(month).append(": ").append(averages(healthMonths[month].orEmpty())).append(" | ")
                    .append(workouts(trainMonths[month].orEmpty()).ifBlank { "no visible sessions" }).append("\n")
            }
            if (monthKeys.size > 24) {
                val older = monthKeys.drop(24).toSet()
                append("Earlier ").append(older.size).append(" months combined: ")
                    .append(averages(daily.values.filter { it.day.take(7) in older })).append(" | ")
                    .append(workouts(done.filter { date(it).take(7) in older })).append("\n")
            }
            append("Recent calendar weeks (Monday start):\n")
            for (week in 0L..12L) {
                val start = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).minusWeeks(week)
                val end = start.plusDays(6).toString()
                val first = start.toString()
                append(first).append(": ").append(averages(daily.filterKeys { it in first..end }.values.toList()))
                    .append(" | ").append(workouts(done.filter { date(it) in first..end }).ifBlank { "no visible sessions" }).append("\n")
            }
        }
        return Snapshot(scope, now.toInstant().toEpochMilli(), days, overview, history)
    }
    private fun pack(s: Snapshot): String {
        val rows = JSONObject()
        s.days.forEach { (k,v) -> rows.put(k, JSONObject().put("h",v.health).put("t",v.train).put("f",v.hash)) }
        return JSONObject().put("scope",s.scope).put("at",s.at).put("rows",rows)
            .put("overview",s.overview).put("history",s.history).toString()
    }
    private fun unpack(raw: String): Snapshot? = runCatching {
        require(raw.length <= MAX_CACHE)
        val j = JSONObject(raw)
        val rows = j.getJSONObject("rows")
        Snapshot(j.getString("scope"),j.getLong("at"),rows.keys().asSequence().associateWith {
            val v = rows.getJSONObject(it); Day(v.getString("h"),v.getString("t"),v.getString("f"))
        },j.getString("overview"),j.getString("history"))
    }.getOrNull()
    private fun observe(ctx: Context) {
        if (observed) return
        WhoopDatabase.get(ctx).invalidationTracker.addObserver(object : InvalidationTracker.Observer(
            "dailyMetric", "workout", "dismissedWorkout", "sleepSession", "metricSeries",
            "appleDaily", "pairedDevice", "dayOwnership", "device") {
            override fun onInvalidated(tables: Set<String>) {
                synchronized(invalidatedAt) {
                    val gen=changes.incrementAndGet()
                    tables.forEach { invalidatedAt[it]=gen }
                }
            }
        })
        observed = true
    }
    private fun ack(ctx: Context, scope: String): Map<String,String> = runCatching {
        val p = prefs(ctx)
        if (p.getString("ack_scope","") != scope) return@runCatching emptyMap()
        val j = JSONObject(p.getString("ack","{}").orEmpty())
        j.keys().asSequence().associateWith { j.getString(it) }
    }.getOrDefault(emptyMap())
    suspend fun read(ctx: Context, source: String, now: ZonedDateTime, force: Boolean, deep: Boolean,
        fingerprints: (suspend () -> Map<String,String>)?=null,
        dayReader: (suspend (String)->DailyMetric?)?=null,
        workoutReader: (suspend ()->List<WorkoutRow>)?=null,
        reader: suspend () -> Pair<List<DailyMetric>, List<WorkoutRow>>): View = lock.withLock {
        val scope = hash(source + "|" + now.zone.id)
        val p = prefs(ctx)
        observe(ctx)
        val old = current?.takeIf { it.scope == scope }
            ?: unpack(p.getString("snapshot","").orEmpty())?.takeIf { it.scope == scope }
        val (generation,dirtyTables)=synchronized(invalidatedAt) {
            changes.get() to invalidatedAt.filterValues { it>lastGeneration }.keys.toSet()
        }
        val ms = android.os.SystemClock.elapsedRealtime()
        val sameDay = old?.let { Instant.ofEpochMilli(it.at).atZone(now.zone).toLocalDate() == now.toLocalDate() } == true
        val reuse = !force && current?.scope == scope && sameDay && lastGeneration == generation &&
            ms - lastReadMs in 0L..120_000L
        var nextInputs:Inputs?=null
        val refreshed = if (reuse) old else try {
            withTimeoutOrNull(30_000L) {
                val before=cachedInputs?.takeIf { it.scope==scope }
                // Only a known isolated dailyMetric invalidation permits indexed day merges.
                // Registry, sleep, metric-series and other changes use the authoritative full merge.
                val keys=fingerprints?.invoke()
                val affected=if(!force && sameDay && before!=null && keys!=null &&
                    dayReader!=null && workoutReader!=null && dirtyTables==setOf("dailyMetric"))
                    dirtyDays(before.fingerprints,keys,now.toLocalDate().toString()) else null
                val (daily, workouts)=if(affected!=null && affected.size<=31 && before!=null && dayReader!=null && workoutReader!=null) {
                    val updated=before.daily.associateBy { it.day }.toMutableMap()
                    for(day in affected) {
                        val row=dayReader(day)
                        if(row==null) updated.remove(day) else updated[day]=row
                    }
                    updated.values.sortedBy { it.day } to workoutReader()
                } else reader()
                if(keys!=null) nextInputs=Inputs(scope,keys,daily,workouts)
                make(scope,now,daily,workouts)
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
        if (refreshed != null && !reuse) {
            current = refreshed
            // If an observed write overlapped the read, no incremental base is trusted.
            cachedInputs=nextInputs.takeIf { changes.get()==generation }
            lastGeneration = generation
            lastReadMs = ms
            val packed = pack(refreshed)
            if (packed.length <= MAX_CACHE) p.edit().putString("snapshot",packed).apply()
        }
        val snapshot = refreshed ?: old
        if (snapshot == null) return@withLock View(null,false,
            "ALKE snapshot unavailable. Do not infer missing data or claim to have read history.",emptyMap(),scope)
        val fresh = refreshed != null
        val previous = ack(ctx,scope)
        val hashes = snapshot.days.mapValues { it.value.hash }
        val delta = diff(previous,hashes)
        val first = previous.isEmpty()
        val includeHistory = force || deep || first || delta.updated.any { it < now.toLocalDate().minusDays(7).toString() } ||
            delta.deleted.isNotEmpty()
        val text = buildString {
            append("ALKE OFFLINE SNAPSHOT, generated ").append(Instant.ofEpochMilli(snapshot.at).atZone(now.zone))
            append(if (fresh) "\n" else " (STALE: refresh failed; verify today's status)\n")
            append(snapshot.overview).append("\n")
            if (includeHistory) append(snapshot.history.take(15000)).append("\n")
            if (first || force) append("Initial/relearn: historical summary covers locally readable records, not every raw sample.\n")
            else {
                append("Delta since last successful Coach response: ").append(delta.updated.size)
                    .append(" changed/new dates, ").append(delta.deleted.size).append(" removed dates.\n")
                delta.updated.take(MAX_DELTA).forEach { day ->
                    val row = snapshot.days.getValue(day)
                    append(day).append(": ").append(row.health).append(" | ").append(row.train).append("\n")
                }
                if (delta.updated.size > MAX_DELTA) append("Additional changed dates summarized in current historical aggregates; details require targeted query.\n")
                if (delta.deleted.isNotEmpty()) append("Removed dates: ").append(delta.deleted.take(MAX_DELTA).joinToString(", "))
                    .append(if (delta.deleted.size > MAX_DELTA) " (additional removals reflected in rebuilt summary)\n" else "\n")
            }
        }
        View(snapshot,fresh,text,hashes,scope)
    }
    suspend fun acknowledge(ctx: Context, view: View) = lock.withLock {
        if (view.fresh && current === view.snapshot) {
            val json = JSONObject()
            view.acknowledged.forEach { (k,v) -> json.put(k,v) }
            prefs(ctx).edit().putString("ack_scope",view.ackScope).putString("ack",json.toString()).apply()
        }
    }
    suspend fun clear(ctx: Context) = lock.withLock {
        current = null; cachedInputs=null; lastGeneration = -1; lastReadMs = 0
        prefs(ctx).edit().clear().commit()
    }
}

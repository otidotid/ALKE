package com.otidotid.alke.ui

import com.otidotid.alke.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.otidotid.alke.analytics.CaffeineActiveEstimate
import com.otidotid.alke.analytics.CaffeineDecay
import com.otidotid.alke.analytics.CaffeineIntake
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID
import kotlin.math.roundToInt
import com.otidotid.alke.analytics.ClockFormat

// MARK: - Caffeine window (#526) — pure persistence helpers + the Insights logging card.
//
// Faithful Kotlin twin of Strand/Screens/CaffeineLogCard.swift + the CaffeineLogStore persistence.
// OPT-IN, manual-first: the user logs a caffeine intake (time + OPTIONAL mg) and ALKE shows a rough,
// on-device "still active" hint from a ~5–6 h half-life decay. Nothing leaves the device. The decay math
// + honesty rules live in com.otidotid.alke.analytics.CaffeineDecay (cross-platform parity). Reuses the journal's
// SharedPreferences + showToast (Toast) patterns.

private const val CAFFEINE_PREFS = "alke_prefs"
private const val CAFFEINE_KEY = "alke.caffeineIntakes"
/** Drop intakes older than this many hours on load — well past the decay horizon, so the estimate is
 *  unchanged but the stored blob can't grow without bound. Matches Swift CaffeineLogStore.retentionHours. */
private const val CAFFEINE_RETENTION_HOURS = 48.0

/** Load the user's logged caffeine intakes, pruning anything past the retention horizon. */
internal fun loadCaffeineIntakes(context: Context, nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<CaffeineIntake> {
    val raw = context.getSharedPreferences(CAFFEINE_PREFS, Context.MODE_PRIVATE).getString(CAFFEINE_KEY, "") ?: ""
    if (raw.isBlank()) return emptyList()
    val cutoff = nowEpochSec - (CAFFEINE_RETENTION_HOURS * 3600).toLong()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val at = o.optLong("at", Long.MIN_VALUE)
            if (at == Long.MIN_VALUE || at < cutoff) return@mapNotNull null
            CaffeineIntake(
                id = o.optString("id", UUID.randomUUID().toString()),
                atEpochSec = at,
                mg = if (o.has("mg") && !o.isNull("mg")) o.optDouble("mg") else null,
            )
        }.sortedByDescending { it.atEpochSec }
    }.getOrDefault(emptyList())
}

private fun saveCaffeineIntakes(context: Context, intakes: List<CaffeineIntake>) {
    val arr = JSONArray()
    for (i in intakes) {
        val o = JSONObject()
        o.put("id", i.id)
        o.put("at", i.atEpochSec)
        if (i.mg != null) o.put("mg", i.mg) else o.put("mg", JSONObject.NULL)
        arr.put(o)
    }
    context.getSharedPreferences(CAFFEINE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(CAFFEINE_KEY, arr.toString()).apply()
}

/** Sanitise a user-entered mg into a stored value: blank/invalid/negative → null (unknown, not garbage);
 *  absurdly large → clamped. Honest: unknown amount is better than a wrong amount. Mirrors Swift. */
internal fun sanitiseCaffeineMg(input: String?): Double? {
    val v = input?.trim()?.toDoubleOrNull() ?: return null
    if (!v.isFinite() || v <= 0) return null
    return minOf(v, 2000.0)
}

/** Append a logged intake (newest-first) and persist. Returns the new list. */
internal fun addCaffeineIntake(context: Context, atEpochSec: Long, mgInput: String?): List<CaffeineIntake> {
    val intake = CaffeineIntake(UUID.randomUUID().toString(), atEpochSec, sanitiseCaffeineMg(mgInput))
    val next = (listOf(intake) + loadCaffeineIntakes(context)).sortedByDescending { it.atEpochSec }
    saveCaffeineIntakes(context, next)
    return next
}

internal fun removeCaffeineIntake(context: Context, id: String): List<CaffeineIntake> {
    val next = loadCaffeineIntakes(context).filterNot { it.id == id }
    saveCaffeineIntakes(context, next)
    return next
}

// MARK: - Cutoff window (PR#566, mvanhorn) — local-time helpers over the pure CaffeineDecay math.

/** Minutes since local midnight for an epoch-seconds timestamp — so an intake's clock time can be
 *  compared against the cutoff. Pure given a fixed clock; uses the device timezone. */
internal fun localMinutesOfDay(epochSec: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = epochSec * 1000L }
    return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
}

/** True when [intake] was logged after the caffeine cutoff for [bedtimeMinutes] (so it's likely still
 *  active at bedtime). Delegates the decay math to [CaffeineDecay.isPastCutoff]; only the clock mapping
 *  lives here. */
internal fun isIntakePastCutoff(intake: CaffeineIntake, bedtimeMinutes: Int): Boolean =
    CaffeineDecay.isPastCutoff(localMinutesOfDay(intake.atEpochSec), bedtimeMinutes)

// MARK: - The logging card (hosted in Insights, in the "log today" block)

// Daily beverage volume is not a caffeine dose. Keep legacy mg intakes and their
// decay engine intact; never infer mg from ml or treat the daily total as one dose.
internal data class DailyCaffeineLog(
    val day: String, val volumeMl: Int, val lastMinutes: Int?, val beverage: String?,
)
private const val DAILY_CAFFEINE_KEY = "alke.dailyCaffeineLogs.v1"

internal fun validDailyCaffeineLog(day: String, volumeMl: Int, lastMinutes: Int?): Boolean =
    runCatching { java.time.LocalDate.parse(day) }.isSuccess &&
        volumeMl >= 0 && (if (volumeMl == 0) lastMinutes == null else lastMinutes != null && lastMinutes in 0..1439)

internal fun loadDailyCaffeineLogs(context: Context): List<DailyCaffeineLog> {
    val raw = context.getSharedPreferences(CAFFEINE_PREFS, Context.MODE_PRIVATE)
        .getString(DAILY_CAFFEINE_KEY, "[]") ?: "[]"
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val day = item.optString("day")
            val ml = item.optInt("volumeMl", -1)
            val minutes = if (item.isNull("lastMinutes")) null else item.optInt("lastMinutes", -1)
            if (!validDailyCaffeineLog(day, ml, minutes)) null
            else DailyCaffeineLog(day, ml, minutes, item.optString("beverage").takeIf { it in listOf("Coffee", "Tea", "Other", "Mixed") })
        }.distinctBy { it.day }.sortedByDescending { it.day }
    }.getOrDefault(emptyList())
}

internal fun saveDailyCaffeineLog(context: Context, log: DailyCaffeineLog) {
    require(validDailyCaffeineLog(log.day, log.volumeMl, log.lastMinutes))
    val logs = listOf(log) + loadDailyCaffeineLogs(context).filterNot { it.day == log.day }
    val arr = JSONArray()
    logs.forEach {
        arr.put(JSONObject().put("day", it.day).put("volumeMl", it.volumeMl)
            .put("lastMinutes", it.lastMinutes ?: JSONObject.NULL)
            .put("beverage", it.beverage ?: JSONObject.NULL))
    }
    context.getSharedPreferences(CAFFEINE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(DAILY_CAFFEINE_KEY, arr.toString()).apply()
}

internal fun dailyCaffeineClock(minutes: Int): String =
    String.format(java.util.Locale.US, "%02d:%02d", minutes / 60, minutes % 60)

internal fun dailyCaffeineEvidence(context: Context, logs: List<DailyCaffeineLog>): List<String> {
    val current = logs.take(14).map { log ->
        if (log.volumeMl == 0) "${log.day}: explicitly logged no caffeinated beverages (0 ml)"
        else "${log.day}: ${log.volumeMl} ml total beverage volume; last consumed ${log.lastMinutes?.let(::dailyCaffeineClock)} local time; type ${log.beverage ?: "unknown"}; caffeine dose mg unknown"
    }
    val dates = logs.map { it.day }.toSet()
    val legacy = loadCaffeineIntakes(context).filter { intake ->
        java.time.Instant.ofEpochSecond(intake.atEpochSec).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() !in dates
    }.map { intake ->
        val time = java.time.Instant.ofEpochSecond(intake.atEpochSec).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
        "Legacy dose log ${time}: " + (intake.mg?.let { "${it} mg caffeine" } ?: "dose unknown")
    }
    return (current + legacy).take(14)
}

@Composable
fun CaffeineLogCard(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val today = java.time.LocalDate.now()
    var selectedDay by remember { mutableStateOf(today) }
    var logs by remember { mutableStateOf(loadDailyCaffeineLogs(context)) }
    val saved = logs.firstOrNull { it.day == selectedDay.toString() }
    var volume by remember(selectedDay, saved) { mutableStateOf(saved?.volumeMl?.toString() ?: "") }
    var minutes by remember(selectedDay, saved) { mutableStateOf(saved?.lastMinutes) }
    var beverage by remember(selectedDay, saved) { mutableStateOf(saved?.beverage) }
    val ml = volume.toIntOrNull()
    val now = java.time.LocalTime.now()
    val futureTime = selectedDay == today && (minutes ?: 0) > now.hour * 60 + now.minute
    val canSave = ml != null && ml >= 0 && (ml == 0 || (minutes != null && !futureTime))
    AlkeCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Caffeine Log", style = AlkeType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                CaffeineChip(if (selectedDay == today) "Today" else selectedDay.toString()) {
                    android.app.DatePickerDialog(context, { _, y, m, d ->
                        selectedDay = java.time.LocalDate.of(y, m + 1, d)
                    }, selectedDay.year, selectedDay.monthValue - 1, selectedDay.dayOfMonth)
                        .apply { datePicker.maxDate = System.currentTimeMillis() }.show()
                }
            }
            Text("Total daily consumption", style = AlkeType.caption, color = Palette.textSecondary)
            OutlinedTextField(value = volume,
                onValueChange = { volume = it.filter(Char::isDigit).take(6) },
                placeholder = { Text("Enter volume", style = AlkeType.body, color = Palette.textTertiary) },
                suffix = { Text("ml", style = AlkeType.caption, color = Palette.textSecondary) },
                singleLine = true, textStyle = AlkeType.body,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = caffeineFieldColors(), shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (amount in listOf(100, 150, 200, 250)) {
                    CaffeineChip("+$amount") { volume = ((volume.toIntOrNull() ?: 0) + amount).coerceAtMost(999999).toString() }
                }
            }
            Text("Last consumed at", style = AlkeType.caption, color = Palette.textSecondary)
            Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(Palette.surfaceInset).border(1.dp, Palette.hairline, RoundedCornerShape(10.dp))
                .clickable {
                    val initial = minutes ?: (now.hour * 60 + now.minute)
                    android.app.TimePickerDialog(context, { _, h, m -> minutes = h * 60 + m },
                        initial / 60, initial % 60, false).show()
                }.padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(minutes?.let(::dailyCaffeineClock) ?: "Select time", style = AlkeType.body,
                    color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text("Edit", style = AlkeType.caption, color = Palette.accent)
            }
            if (futureTime && ml != 0) Text("Choose a time that has already passed.", style = AlkeType.caption, color = Palette.statusWarning)
            Text("Beverage type (optional)", style = AlkeType.caption, color = Palette.textSecondary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Coffee", "Tea", "Other", "Mixed").forEach { type ->
                    val shape = RoundedCornerShape(12.dp)
                    Box(modifier = Modifier.weight(1f).clip(shape)
                        .background(Palette.surfaceInset)
                        .border(1.dp, if (beverage == type) Palette.accent else Palette.hairline, shape)
                        .clickable { beverage = if (beverage == type) null else type }
                        .padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                        Text(type, style = AlkeType.caption, color = if (beverage == type) Palette.accent else Palette.textSecondary)
                    }
                }
            }
            androidx.compose.material3.Button(onClick = {
                val amount = ml ?: return@Button
                saveDailyCaffeineLog(context, DailyCaffeineLog(selectedDay.toString(), amount,
                    if (amount == 0) null else minutes, if (amount == 0) null else beverage))
                logs = loadDailyCaffeineLogs(context)
                onChanged()
                Toast.makeText(context, "Caffeine log saved.", Toast.LENGTH_SHORT).show()
            }, enabled = canSave, shape = RoundedCornerShape(12.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Palette.accent, contentColor = Palette.surfaceBase),
                modifier = Modifier.fillMaxWidth()) {
                Text("Save Log", style = AlkeType.body)
            }
            if (saved != null) Text("Saved · ${saved.volumeMl} ml" +
                (saved.lastMinutes?.let { " · ${dailyCaffeineClock(it)}" } ?: ""),
                style = AlkeType.caption, color = Palette.textSecondary)
        }
    }
}

@Composable
private fun CaffeineActiveHint(estimate: CaffeineActiveEstimate, hasAnyLog: Boolean) {
    if (estimate.hasActive) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                estimate.totalRemainingMg?.let { "About ${it.roundToInt()} mg may still be active" }
                    ?: "Caffeine may still be active",
                style = AlkeType.headline,
                color = Palette.textPrimary,
            )
            Text(caffeineActiveDetail(estimate), style = AlkeType.footnote, color = Palette.textTertiary)
        }
    } else {
        Text(
            if (!hasAnyLog) "No caffeine logged. Log an intake to see an estimate."
            else "Estimated mostly cleared. Nothing logged is likely still active.",
            style = AlkeType.footnote,
            color = Palette.textTertiary,
        )
    }
}

private fun caffeineActiveDetail(estimate: CaffeineActiveEstimate): String {
    val parts = ArrayList<String>()
    estimate.hoursSinceMostRecentActive?.let { parts.add("most recent intake about ${caffeineHoursLabel(it)} ago") }
    if (estimate.activeIntakeCount > 1) parts.add("${estimate.activeIntakeCount} intakes still in the estimate")
    val lead = if (parts.isEmpty()) "" else parts.joinToString(" · ") + ". "
    return lead + "Rough guide only, based on what you logged."
}

private fun caffeineHoursLabel(hrs: Double): String {
    if (hrs < 1) return "under an hour"
    val r = hrs.roundToInt()
    return if (r == 1) "1 hour" else "$r hours"
}

private fun caffeineIntakeLabel(intake: CaffeineIntake, context: Context): String {
    // #1821: the reader's chosen clock, not the raw device format.
    val time = java.text.SimpleDateFormat(
        ClockFormat.hourMinutePattern(ClockPrefs.uses24Hour(context)), java.util.Locale.getDefault(),
    ).format(java.util.Date(intake.atEpochSec * 1000L))
    return if (intake.mg != null) "$time · ${intake.mg.roundToInt()} mg" else "$time · amount not logged"
}

/** A minutes-since-midnight value as a wall-clock label (e.g. "2:30 PM" / "14:30"), respecting the
 *  device's 12/24-hour preference — used for the caffeine cutoff + bedtime hints. */
@Composable
private fun clockLabel(minutesOfDay: Int): String {
    val context = LocalContext.current
    val cal = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, (minutesOfDay / 60) % 24)
        set(Calendar.MINUTE, minutesOfDay % 60)
    }
    return android.text.format.DateFormat.getTimeFormat(context).format(cal.time)
}

@Composable
private fun CaffeineDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .height(1.dp)
            .background(Palette.hairline),
    )
}

@Composable
private fun CaffeineChip(label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        label,
        style = AlkeType.caption,
        color = Palette.textSecondary,
        modifier = Modifier
            .clip(shape)
            .background(Palette.surfaceInset)
            .border(1.dp, Palette.hairline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun CaffeineRemoveButton(onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        uiString(R.string.l10n_caffeine_log_remove_e963907d),
        style = AlkeType.caption,
        color = Palette.statusCritical,
        modifier = Modifier
            .clip(shape)
            .background(Palette.surfaceInset)
            .border(1.dp, Palette.statusCritical.copy(alpha = 0.5f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun caffeineFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Palette.textPrimary,
    unfocusedTextColor = Palette.textPrimary,
    disabledTextColor = Palette.textTertiary,
    cursorColor = Palette.accent,
    focusedBorderColor = Palette.accent,
    unfocusedBorderColor = Palette.hairline,
    disabledBorderColor = Palette.hairline,
    focusedContainerColor = Palette.surfaceInset,
    unfocusedContainerColor = Palette.surfaceInset,
    disabledContainerColor = Palette.surfaceInset,
)

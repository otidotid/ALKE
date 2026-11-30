package com.otidotid.alke.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.LocalDining
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Grain
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.otidotid.alke.analytics.TotalCaloriesEngine
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.otidotid.alke.data.FoodIntakeEntry
import com.otidotid.alke.data.NutritionMetric
import com.otidotid.alke.data.NutritionTotals
import kotlin.math.roundToInt
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Composable
internal fun CaloriesIntakeSection(
    todayEntries: List<FoodIntakeEntry>,
    allEntries: List<FoodIntakeEntry>,
    totalBurnedKcal: Double,
    onSave: (FoodIntakeEntry) -> Unit,
    onDelete: (FoodIntakeEntry) -> Unit,
) {
    val totals = remember(todayEntries) { NutritionTotals.from(todayEntries) }
    var selectedMetric by remember { mutableStateOf<NutritionMetric?>(null) }
    var editing by remember { mutableStateOf<FoodIntakeEntry?>(null) }
    var deleting by remember { mutableStateOf<FoodIntakeEntry?>(null) }

    SectionHeader("Calories Intake", overline = "TODAY")
    AlkeCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (todayEntries.isEmpty()) "No food logged today" else "${totals.caloriesKcal.roundToInt()} kcal consumed",
                style = AlkeType.title2,
                color = Palette.textPrimary,
                modifier = Modifier.clickable(enabled = todayEntries.isNotEmpty()) {
                    selectedMetric = NutritionMetric.CALORIES
                },
            )
            if (todayEntries.isNotEmpty()) Text(
                "Total burned ${totalBurnedKcal.roundToInt()} kcal | Difference ${(totals.caloriesKcal - totalBurnedKcal).roundToInt()} kcal",
                style = AlkeType.footnote,
                color = Palette.textSecondary,
            )
        }
    }

    SectionHeader("Today's Nutrition Breakdown")
    AlkeCard {
        Column {
            NutritionMetric.entries.drop(1).forEachIndexed { index, metric ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(enabled = todayEntries.isNotEmpty()) {
                        selectedMetric = metric
                    }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(metric.label, style = AlkeType.body, modifier = Modifier.weight(1f))
                    Text(
                        if (todayEntries.isEmpty()) "No data" else "${metric.value(totals).roundToInt()} ${metric.unit}  >",
                        style = AlkeType.bodyNumber,
                        color = Palette.textSecondary,
                    )
                }
                if (index < 3) HorizontalDivider(color = Palette.hairline)
            }
        }
    }

    SectionHeader("Nutrition Trend", overline = "7D")
    var selectedDay by remember { mutableStateOf<String?>(null) }
    NutritionTrendCard(allEntries) { selectedDay = it }
    selectedDay?.let { day ->
        NutritionDayDialog(
            day = day, entries = allEntries.filter { it.localDay == day },
            onDismiss = { selectedDay = null }, onEdit = { editing = it }, onDelete = { deleting = it },
        )
    }

    selectedMetric?.let { NutritionHistoryDialog(it, allEntries) { selectedMetric = null } }
    editing?.let { entry -> FoodEditDialog(entry, { editing = null }) { editing = null; onSave(it) } }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete food entry?") },
            text = { Text(entry.foodName) },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(entry) }) { Text("DELETE") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("CANCEL") } },
        )
    }
}


// Daily Journal uses the same ALKE panel, spacing and compact typography as Insight.
// All mutations go through the original confirmed Food Log repository callbacks.
@Composable
internal fun PremiumDailyJournalCalories(
    today: String,
    energy: TotalCaloriesEngine.Breakdown,
    activeToday: Double?,
    profile: ProfileStore,
    target: Int?,
    todayEntries: List<FoodIntakeEntry>,
    allEntries: List<FoodIntakeEntry>,
    foodLoaded: Boolean,
    activeHistory: List<Pair<String, Double>>,
    onTargetChanged: () -> Unit,
    onSave: (FoodIntakeEntry) -> Unit,
    onDelete: (FoodIntakeEntry) -> Unit,
) {
    val ctx = LocalContext.current
    val totals = remember(todayEntries) { NutritionTotals.from(todayEntries) }
    val completeBurn = activeToday != null && energy.restingKcal > 0 && energy.totalKcal.isFinite()
    val logged = todayEntries.isNotEmpty()
    val gold = Palette.metricAmber
    val cyan = Palette.accent
    val white = Palette.textPrimary
    val muted = Palette.textSecondary
    var targetEditing by rememberSaveable { mutableStateOf(false) }
    var draft by remember(target, targetEditing) { mutableStateOf(target?.toString().orEmpty()) }
    var selectedMetric by remember { mutableStateOf<NutritionMetric?>(null) }
    var selectedDay by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<FoodIntakeEntry?>(null) }
    var deleting by remember { mutableStateOf<FoodIntakeEntry?>(null) }
    val still = rememberPoseStill()
    val progress by animateFloatAsState(
        targetValue = (DashboardRingProgress.totalCalories(energy.totalKcal, target) ?: 0.0).toFloat().coerceIn(0f, 1f),
        animationSpec = tween(if (still) 0 else 650), label = "caloriesTargetProgress",
    )
    val shortKcal: (Double) -> String = { String.format(Locale.US, "%,.0f", it) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AlkePanel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(Icons.Filled.LocalFireDepartment, null, tint = gold, modifier = Modifier.size(22.dp))
                Text("Calories Burned", color = white, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("Today", color = muted, fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(if (energy.restingKcal > 0 || activeToday != null) "≈" + shortKcal(energy.totalKcal) else "—",
                    color = gold, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(if (target != null) "/ ${shortKcal(target.toDouble())} kcal" else "kcal",
                    color = muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            if (target != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp)),
                    color = gold, trackColor = Palette.hairline)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (target == null) "Set a daily burn target" else if (!completeBurn) "Estimate in progress" else
                    (target - energy.totalKcal).roundToInt().let { if (it <= 0) "Target reached" else "${shortKcal(it.toDouble())} kcal remaining" },
                    color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { targetEditing = true }.padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.Edit, null, tint = cyan, modifier = Modifier.size(13.dp))
                    Text(if (target == null) "Set target" else "Edit target", color = cyan, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = Palette.hairline)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PremiumCaloriesMetric("Resting", if (energy.restingKcal > 0) shortKcal(energy.restingKcal) else "—", "kcal",
                    Icons.Filled.Bedtime, Color(0xFF93B5DE), Modifier.weight(1f))
                PremiumCaloriesMetric("Active", activeToday?.let(shortKcal) ?: "—", "kcal",
                    Icons.Filled.DirectionsRun, gold, Modifier.weight(1f))
            }
        }
        AlkePanel(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().clickable(enabled = allEntries.isNotEmpty()) { selectedMetric = NutritionMetric.CALORIES },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(Icons.Filled.LocalDining, null, tint = cyan, modifier = Modifier.size(22.dp))
                Text("Calories Intake", color = white, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.ChevronRight, "Calories intake history", tint = cyan, modifier = Modifier.size(18.dp))
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(if (logged) shortKcal(totals.caloriesKcal) else "—", color = white, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text("kcal", color = muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            Text(if (!foodLoaded) "Loading food log" else if (!logged) "No food logged today" else "${todayEntries.size} logged entries",
                color = muted, fontSize = 11.sp)
            HorizontalDivider(color = Palette.hairline)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PremiumCaloriesMetric("Protein", if (todayEntries.any { it.proteinGrams != null }) shortKcal(totals.proteinGrams) else "—", "g",
                    Icons.Filled.FitnessCenter, Color(0xFFED9696), Modifier.weight(1f), { selectedMetric = NutritionMetric.PROTEIN })
                PremiumCaloriesMetric("Carbs", if (todayEntries.any { it.carbohydrateGrams != null }) shortKcal(totals.carbohydrateGrams) else "—", "g",
                    Icons.Filled.Grain, gold, Modifier.weight(1f), { selectedMetric = NutritionMetric.CARBOHYDRATES })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PremiumCaloriesMetric("Fat", if (todayEntries.any { it.fatGrams != null }) shortKcal(totals.fatGrams) else "—", "g",
                    Icons.Filled.Opacity, Color(0xFFB69CFF), Modifier.weight(1f), { selectedMetric = NutritionMetric.FAT })
                PremiumCaloriesMetric("Fiber", if (todayEntries.any { it.fiberGrams != null }) shortKcal(totals.fiberGrams) else "—", "g",
                    Icons.Filled.Eco, Color(0xFF58D6A3), Modifier.weight(1f), { selectedMetric = NutritionMetric.FIBER })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(Icons.Filled.MonitorHeart, null, tint = cyan, modifier = Modifier.size(17.dp))
                Text("Calories Balance", color = white, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(if (logged && completeBurn) String.format(Locale.US, "%+,.0f kcal", totals.caloriesKcal - energy.totalKcal) else "No data",
                    color = muted, fontSize = 12.sp)
            }
            if (logged && completeBurn) Text("Logged intake minus estimated burn so far", color = muted, fontSize = 12.sp)
        }
        AlkePanel(Modifier.fillMaxWidth()) {
            PremiumCaloriesDisclosure("Nutrition Trend", Icons.Filled.ShowChart) {
                val date = LocalDate.parse(today)
                val week = (6L downTo 0L).map { date.minusDays(it) }
                val values = week.map { d -> allEntries.filter { it.localDay == d.toString() }.takeIf { it.isNotEmpty() }?.sumOf { it.caloriesKcal } }
                val max = values.filterNotNull().maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
                Text("Last 7 days · Tap a date", color = muted, fontSize = 11.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                    week.forEachIndexed { index, d ->
                        val kcal = values[index]
                        Column(Modifier.weight(1f).clickable { selectedDay = d.toString() },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Box(Modifier.height(68.dp).width(16.dp).clip(RoundedCornerShape(5.dp)).background(Palette.surfaceInset), contentAlignment = Alignment.BottomCenter) {
                                if (kcal != null) Box(Modifier.fillMaxWidth().height((68 * (kcal / max).coerceIn(0.0, 1.0)).dp)
                                    .clip(RoundedCornerShape(5.dp)).background(gold))
                            }
                            Text(d.dayOfMonth.toString(), color = muted, fontSize = 12.sp)
                            Text(kcal?.roundToInt()?.toString() ?: "—", color = white, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
            HorizontalDivider(color = Palette.hairline)
            PremiumCaloriesDisclosure("Food Log & History", Icons.Filled.MenuBook) {
                val dates = remember(today, allEntries) { (listOf(today) + allEntries.map { it.localDay }).distinct().sortedDescending() }
                var limit by rememberSaveable { mutableStateOf(7) }
                dates.take(limit).forEach { d ->
                    val entries = allEntries.filter { it.localDay == d }
                    Row(Modifier.fillMaxWidth().clickable { selectedDay = d }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(if (d == today) "Today" else d, fontSize = 12.sp, color = white, modifier = Modifier.weight(1f))
                        Text(if (entries.isEmpty()) "No log" else "${shortKcal(entries.sumOf { it.caloriesKcal })} kcal", fontSize = 11.sp, color = muted)
                        Icon(Icons.Filled.ChevronRight, null, tint = cyan, modifier = Modifier.size(15.dp))
                    }
                }
                if (limit < dates.size) Text("Show more", color = cyan, fontSize = 12.sp, modifier = Modifier.clickable { limit += 30 }.padding(vertical = 5.dp))
                Text("Add meals through ALKE Coach", color = muted, fontSize = 11.sp)
            }
            HorizontalDivider(color = Palette.hairline)
            PremiumCaloriesDisclosure("Calories Burned History", Icons.Filled.History) {
                val history = remember(activeHistory) { activeHistory.filter { it.second.isFinite() && it.second >= 0 }.sortedByDescending { it.first } }
                var limit by rememberSaveable { mutableStateOf(7) }
                if (history.isEmpty()) Text("No recorded energy history yet", color = muted, fontSize = 11.sp)
                else {
                    Text("Recorded active calories · Estimated total using current profile", color = muted, fontSize = 12.sp)
                    history.take(limit).forEach { (d, active) ->
                        val total = if (d == today) energy.totalKcal else TotalCaloriesEngine.breakdown(active, profile.weightKg, profile.heightCm,
                            profile.age, profile.sex, TotalCaloriesEngine.MINUTES_PER_DAY, true).totalKcal
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (d == today) "Today" else d, fontSize = 12.sp, color = white)
                                Text("${shortKcal(active)} kcal active", fontSize = 12.sp, color = muted)
                            }
                            Text("≈${shortKcal(total)} kcal", fontSize = 12.sp, color = gold)
                        }
                    }
                    if (limit < history.size) Text("Show more", color = cyan, fontSize = 12.sp, modifier = Modifier.clickable { limit += 30 }.padding(vertical = 5.dp))
                }
            }
        }
    }
    if (targetEditing) AlertDialog(
        onDismissRequest = { targetEditing = false }, title = { Text("Daily burn target") },
        text = { OutlinedTextField(value = draft, onValueChange = { draft = it.filter(Char::isDigit).take(5) },
            label = { Text("kcal per day") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true) },
        confirmButton = { TextButton(onClick = {
            draft.toIntOrNull()?.takeIf { it in CaloriesTargetPrefs.MIN..CaloriesTargetPrefs.MAX }?.let {
                CaloriesTargetPrefs.set(ctx, it); targetEditing = false; onTargetChanged()
            }
        }) { Text("SAVE") } },
        dismissButton = { Row {
            if (target != null) TextButton(onClick = { CaloriesTargetPrefs.set(ctx, null); targetEditing = false; onTargetChanged() }) { Text("REMOVE") }
            TextButton(onClick = { targetEditing = false }) { Text("CANCEL") }
        } },
    )
    selectedDay?.let { d -> NutritionDayDialog(d, allEntries.filter { it.localDay == d }, { selectedDay = null }, { editing = it }, { deleting = it }) }
    selectedMetric?.let { NutritionHistoryDialog(it, allEntries) { selectedMetric = null } }
    editing?.let { entry -> FoodEditDialog(entry, { editing = null }) { editing = null; onSave(it) } }
    deleting?.let { entry -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete food entry?") },
        text = { Text(entry.foodName) }, confirmButton = { TextButton(onClick = { deleting = null; onDelete(entry) }) { Text("DELETE") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("CANCEL") } }) }
}

@Composable
private fun PremiumCaloriesMetric(label: String, value: String, unit: String, icon: ImageVector, tint: Color,
    modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Palette.surfaceInset)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
            Text(label, color = Palette.textSecondary, fontSize = 11.sp, maxLines = 1)
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(value, color = Palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(unit, color = Palette.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 2.dp))
        }
    }
}

@Composable
private fun PremiumCaloriesDisclosure(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { expanded = !expanded }.padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = Palette.accent, modifier = Modifier.size(20.dp))
        Text(title, color = Palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Icon(Icons.Filled.ChevronRight, if (expanded) "Collapse $title" else "Expand $title", tint = Palette.textSecondary,
            modifier = Modifier.size(18.dp).rotate(if (expanded) 90f else 0f))
    }
    if (expanded) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) { content() }
}

@Composable
private fun NutritionTrendCard(entries: List<FoodIntakeEntry>, onSelectDay: (String) -> Unit) {
    val days = remember(entries) {
        val today = LocalDate.now()
        (6 downTo 0).map { today.minusDays(it.toLong()) }.map { day ->
            day to entries.filter { it.localDay == day.toString() }.sumOf { it.caloriesKcal }
        }
    }
    val max = days.maxOfOrNull { it.second }?.coerceAtLeast(1.0) ?: 1.0
    AlkeCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                "Tap a date to view its Food Log. Editing is available for today and the previous 6 days.",
                style = AlkeType.footnote,
                color = Palette.textSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Bottom,
            ) {
                days.forEach { (day, kcal) ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onSelectDay(day.toString()) }
                            .padding(top = 4.dp, bottom = 2.dp),
                    ) {
                        Canvas(Modifier.width(22.dp).height(104.dp)) {
                            val h = ((kcal / max) * size.height).toFloat()
                            drawRect(
                                Color(0xFFFFB547),
                                topLeft = Offset(0f, size.height - h),
                                size = androidx.compose.ui.geometry.Size(size.width, h),
                            )
                        }
                        Text(
                            day.format(DateTimeFormatter.ofPattern("d MMM")),
                            style = AlkeType.footnote,
                            color = Palette.textSecondary,
                            maxLines = 1,
                        )
                        Text(
                            kcal.roundToInt().toString(),
                            style = AlkeType.footnote,
                            color = Palette.textTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NutritionDayDialog(
    day: String,
    entries: List<FoodIntakeEntry>,
    onDismiss: () -> Unit,
    onEdit: (FoodIntakeEntry) -> Unit,
    onDelete: (FoodIntakeEntry) -> Unit,
) {
    val editable = com.otidotid.alke.data.FoodLogEditWindow.isEditable(day)
    val totals = remember(entries) { NutritionTotals.from(entries) }
    val selectedDate = remember(day) { runCatching { LocalDate.parse(day) }.getOrNull() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scrollState = rememberScrollState()
    val dateTitle = selectedDate?.format(DateTimeFormatter.ofPattern("d MMMM yyyy")) ?: day
    val dateSubtitle = selectedDate
        ?.dayOfWeek
        ?.getDisplayName(TextStyle.FULL, Locale.getDefault())
        .orEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(dateTitle, style = AlkeType.title2, color = Palette.textPrimary)
                    if (dateSubtitle.isNotBlank()) {
                        Text(dateSubtitle, style = AlkeType.footnote, color = Palette.textSecondary)
                    }
                    Text(
                        if (editable) "Food Log" else "Historical Food Log - read only",
                        style = AlkeType.footnote,
                        color = if (editable) Palette.accent else Palette.textTertiary,
                    )
                }
                TextButton(onClick = onDismiss) { Text("CLOSE") }
            }

            AlkeCard {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("TOTAL INTAKE", style = AlkeType.footnote, color = Palette.textSecondary)
                    Text(
                        "${totals.caloriesKcal.roundToInt()} kcal",
                        style = AlkeType.title2,
                        color = Palette.metricAmber,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        NutritionSummaryItem("Protein", totals.proteinGrams, "g", Modifier.weight(1f))
                        NutritionSummaryItem("Carbs", totals.carbohydrateGrams, "g", Modifier.weight(1f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        NutritionSummaryItem("Fat", totals.fatGrams, "g", Modifier.weight(1f))
                        NutritionSummaryItem("Fiber", totals.fiberGrams, "g", Modifier.weight(1f))
                    }
                }
            }

            if (entries.isEmpty()) {
                AlkeCard {
                    Text(
                        "No food logged for this date.",
                        style = AlkeType.body,
                        color = Palette.textSecondary,
                        modifier = Modifier.padding(vertical = 14.dp),
                    )
                }
            } else {
                entries.groupBy { it.mealType }.forEach { (mealType, rows) ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            mealType.replace('_', ' ').uppercase(),
                            style = AlkeType.footnote,
                            color = Palette.textSecondary,
                        )
                        AlkeCard {
                            Column {
                                rows.forEachIndexed { index, entry ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                entry.foodName,
                                                style = AlkeType.body,
                                                color = Palette.textPrimary,
                                                maxLines = 2,
                                            )
                                            entry.servingDescription
                                                ?.takeIf { it.isNotBlank() }
                                                ?.let { serving ->
                                                    Text(
                                                        serving,
                                                        style = AlkeType.footnote,
                                                        color = Palette.textTertiary,
                                                        maxLines = 1,
                                                    )
                                                }
                                            if (editable) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                                    Text(
                                                        "EDIT",
                                                        modifier = Modifier.clickable { onEdit(entry) },
                                                        style = AlkeType.footnote,
                                                        color = Palette.accent,
                                                    )
                                                    Text(
                                                        "DELETE",
                                                        modifier = Modifier.clickable { onDelete(entry) },
                                                        style = AlkeType.footnote,
                                                        color = Palette.metricRose,
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Text(
                                            "~${entry.caloriesKcal.roundToInt()} kcal",
                                            style = AlkeType.bodyNumber,
                                            color = Palette.metricAmber,
                                        )
                                    }
                                    if (index < rows.lastIndex) HorizontalDivider(color = Palette.hairline)
                                }
                            }
                        }
                    }
                }
            }

            if (!editable) {
                Text(
                    "Food Log editing is available only for today and the previous 6 days.",
                    style = AlkeType.footnote,
                    color = Palette.textSecondary,
                )
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun NutritionSummaryItem(
    label: String,
    value: Double,
    unit: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = AlkeType.footnote, color = Palette.textSecondary)
        Text("${value.roundToInt()} $unit", style = AlkeType.headline, color = Palette.textPrimary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NutritionHistoryDialog(
    metric: NutritionMetric,
    entries: List<FoodIntakeEntry>,
    onDismiss: () -> Unit,
) {
    val today = LocalDate.now()
    val historyDays = remember(entries, metric) {
        (0L..13L).map { today.minusDays(it) }
    }
    var selectedDay by remember(metric) { mutableStateOf(today) }
    val selectedEntries = remember(entries, selectedDay) {
        entries.filter { it.localDay == selectedDay.toString() }
    }
    val selectedTotals = remember(selectedEntries) { NutritionTotals.from(selectedEntries) }
    val todayTotals = remember(entries, today) {
        NutritionTotals.from(entries.filter { it.localDay == today.toString() })
    }
    val chartDays = remember(entries, metric, today) {
        (6L downTo 0L).map { offset ->
            val day = today.minusDays(offset)
            val totals = NutritionTotals.from(entries.filter { it.localDay == day.toString() })
            day to metric.value(totals)
        }
    }
    val sevenDayAverage = remember(chartDays) {
        chartDays.map { it.second }.average().takeIf { !it.isNaN() } ?: 0.0
    }
    val accent = when (metric) {
        NutritionMetric.CALORIES -> Palette.metricAmber
        NutritionMetric.PROTEIN -> Palette.metricRose
        NutritionMetric.CARBOHYDRATES -> Palette.accent
        NutritionMetric.FAT -> Color(0xFFB69CFF)
        NutritionMetric.FIBER -> Color(0xFF58D6A3)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scrollState = rememberScrollState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(metric.label, style = AlkeType.title2, color = Palette.textPrimary)
                    Text(
                        "${metric.value(todayTotals).roundToInt()} ${metric.unit} today",
                        style = AlkeType.headline,
                        color = accent,
                    )
                    Text(
                        "7-day average ${sevenDayAverage.roundToInt()} ${metric.unit}",
                        style = AlkeType.footnote,
                        color = Palette.textSecondary,
                    )
                }
                TextButton(onClick = onDismiss) { Text("CLOSE") }
            }

            AlkeCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("LAST 7 DAYS", style = AlkeType.footnote, color = Palette.textSecondary)
                    val chartMax = chartDays.maxOfOrNull { it.second }?.coerceAtLeast(1.0) ?: 1.0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        chartDays.forEach { (day, value) ->
                            val selected = day == selectedDay
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selectedDay = day }
                                    .padding(horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(26.dp)
                                        .height(104.dp),
                                    contentAlignment = Alignment.BottomCenter,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(104.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .padding(top = 2.dp),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .width(if (selected) 22.dp else 18.dp)
                                            .height(((value / chartMax) * 96.0).coerceAtLeast(if (value > 0) 6.0 else 2.0).dp)
                                            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                                            .clickable { selectedDay = day },
                                    )
                                    Canvas(Modifier.width(if (selected) 22.dp else 18.dp).height(((value / chartMax) * 96.0).coerceAtLeast(if (value > 0) 6.0 else 2.0).dp)) {
                                        drawRoundRect(
                                            color = if (selected) accent else accent.copy(alpha = 0.40f),
                                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f),
                                        )
                                    }
                                }
                                Text(
                                    day.dayOfMonth.toString(),
                                    style = AlkeType.footnote,
                                    color = if (selected) accent else Palette.textSecondary,
                                )
                                Text(
                                    value.roundToInt().toString(),
                                    style = AlkeType.footnote,
                                    color = Palette.textTertiary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            nutritionHistoryDayLabel(selectedDay, today),
                            style = AlkeType.headline,
                            color = Palette.textPrimary,
                        )
                        Text(
                            if (selectedEntries.isEmpty()) "No food entries" else "${selectedEntries.size} food entries",
                            style = AlkeType.footnote,
                            color = Palette.textSecondary,
                        )
                    }
                    Text(
                        "${metric.value(selectedTotals).roundToInt()} ${metric.unit}",
                        style = AlkeType.title2,
                        color = accent,
                    )
                }

                AlkeCard {
                    Column {
                        if (selectedEntries.isEmpty()) {
                            Text(
                                "No ${metric.label.lowercase()} data for this date.",
                                style = AlkeType.body,
                                color = Palette.textSecondary,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        } else {
                            selectedEntries.forEachIndexed { index, entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            entry.foodName,
                                            style = AlkeType.body,
                                            color = Palette.textPrimary,
                                            maxLines = 2,
                                        )
                                        Text(
                                            entry.mealType.replace('_', ' ').replaceFirstChar { it.uppercase() },
                                            style = AlkeType.footnote,
                                            color = Palette.textTertiary,
                                            maxLines = 1,
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        "${metric.value(entry).roundToInt()} ${metric.unit}",
                                        style = AlkeType.bodyNumber,
                                        color = accent,
                                    )
                                }
                                if (index < selectedEntries.lastIndex) {
                                    HorizontalDivider(color = Palette.hairline)
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        val older = selectedDay.minusDays(1)
                        if (older in historyDays) selectedDay = older
                    },
                    enabled = selectedDay > historyDays.last(),
                ) { Text("< PREVIOUS") }
                TextButton(
                    onClick = {
                        val newer = selectedDay.plusDays(1)
                        if (newer <= today) selectedDay = newer
                    },
                    enabled = selectedDay < today,
                ) { Text("NEXT >") }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

private fun nutritionHistoryDayLabel(day: LocalDate, today: LocalDate): String {
    val prefix = when (day) {
        today -> "TODAY"
        today.minusDays(1) -> "YESTERDAY"
        else -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase()
    }
    return "$prefix, ${day.format(DateTimeFormatter.ofPattern("d MMM"))}"
}

@Composable
private fun FoodEditDialog(entry: FoodIntakeEntry, onDismiss: () -> Unit, onSave: (FoodIntakeEntry) -> Unit) {
    var name by remember(entry.id) { mutableStateOf(entry.foodName) }
    var calories by remember(entry.id) { mutableStateOf(entry.caloriesKcal.toString()) }
    var protein by remember(entry.id) { mutableStateOf(entry.proteinGrams?.toString().orEmpty()) }
    var carbs by remember(entry.id) { mutableStateOf(entry.carbohydrateGrams?.toString().orEmpty()) }
    var fat by remember(entry.id) { mutableStateOf(entry.fatGrams?.toString().orEmpty()) }
    var fiber by remember(entry.id) { mutableStateOf(entry.fiberGrams?.toString().orEmpty()) }
    val numeric = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    fun clean(value: String) = value.filter { it.isDigit() || it == '.' }.take(8)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit food entry") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(name, { name = it.take(120) }, label = { Text("Food") }, singleLine = true)
            OutlinedTextField(calories, { calories = clean(it) }, label = { Text("Calories kcal") }, keyboardOptions = numeric, singleLine = true)
            OutlinedTextField(protein, { protein = clean(it) }, label = { Text("Protein g") }, keyboardOptions = numeric, singleLine = true)
            OutlinedTextField(carbs, { carbs = clean(it) }, label = { Text("Carbohydrates g") }, keyboardOptions = numeric, singleLine = true)
            OutlinedTextField(fat, { fat = clean(it) }, label = { Text("Fat g") }, keyboardOptions = numeric, singleLine = true)
            OutlinedTextField(fiber, { fiber = clean(it) }, label = { Text("Fiber g") }, keyboardOptions = numeric, singleLine = true)
        } },
        confirmButton = { TextButton(onClick = {
            val kcal = calories.toDoubleOrNull()
            if (name.isNotBlank() && kcal != null && kcal >= 0.0) onSave(entry.copy(
                foodName = name.trim(), caloriesKcal = kcal,
                proteinGrams = protein.toDoubleOrNull(), carbohydrateGrams = carbs.toDoubleOrNull(),
                fatGrams = fat.toDoubleOrNull(), fiberGrams = fiber.toDoubleOrNull(),
                source = if (entry.source.endsWith("-edited")) entry.source else "${entry.source}-edited",
                updatedAt = System.currentTimeMillis() / 1000L,
            ))
        }) { Text("SAVE") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL") } },
    )
}

internal fun nutritionSuggestion(
    entries: List<FoodIntakeEntry>, totals: NutritionTotals, totalBurnedKcal: Double,
): String {
    if (entries.isEmpty()) return "Log food through Coach to receive a daily nutrition suggestion."
    val parts = mutableListOf<String>()
    if (totals.fiberGrams < 10.0 && totals.caloriesKcal >= 500.0) parts +=
        "Fiber appears relatively low across the foods logged today. Consider adding vegetables, fruit, beans, or another fiber-rich food."
    if (totals.carbohydrateGrams > 0.0 && totals.fiberGrams < totals.carbohydrateGrams / 20.0) parts +=
        "Today's logged foods are weighted toward carbohydrates compared with fiber."
    if (totalBurnedKcal > 0.0 && totals.caloriesKcal > totalBurnedKcal) parts +=
        "Consumed calories currently exceed ALKE Total Calories for today; both values can still change before the day ends."
    return parts.joinToString(" ").ifBlank {
        "No obvious imbalance is visible from the available entries. Add more foods through Coach for a more complete suggestion."
    }
}

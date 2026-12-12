package com.otidotid.alke.ui

import com.otidotid.alke.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PhonelinkErase
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.otidotid.alke.ble.StandardHrSource
import com.otidotid.alke.ble.WhoopBleClient
import com.otidotid.alke.ble.WhoopModel
import com.otidotid.alke.data.DeviceStatus
import com.otidotid.alke.data.PairedDeviceRow
import com.otidotid.alke.data.SourceKind
import com.otidotid.alke.data.WhoopLiveCapabilities
import kotlinx.coroutines.launch


// Add supported devices only. Legacy registry and imported history remain readable.
private enum class DeviceType {
    Whoop5MG, Whoop4, HrStrap, GymEquipment;

    val isWhoop: Boolean get() = this == Whoop4 || this == Whoop5MG
    val whoopModel: WhoopModel?
        get() = when (this) {
            Whoop4 -> WhoopModel.WHOOP4
            Whoop5MG -> WhoopModel.WHOOP5_MG
            else -> null
        }
    val title: String
        get() = when (this) {
            Whoop5MG -> "WHOOP 5.0 / MG"
            Whoop4 -> "WHOOP 4.0"
            HrStrap -> "Heart-rate strap"
            GymEquipment -> "Gym equipment"
        }
}

private enum class WizardStep { Type, Prep, Pick, Confirm }


@Composable
fun AddDeviceWizard(
    viewModel: AppViewModel,
    onClose: () -> Unit,
    // Retained for existing callers; this wizard no longer offers experimental adoption.
    @Suppress("UNUSED_PARAMETER") onUseFileImport: () -> Unit = onClose,
) {
    var showHelio by remember { mutableStateOf(false) }
    if (showHelio) {
        HelioPairDialog(viewModel, onClose)
        return
    }
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(WizardStep.Type) }
    var type by remember { mutableStateOf<DeviceType?>(null) }


    // The chosen strap, in whichever shape its path produces.
    var pickedWhoop by remember { mutableStateOf<WhoopBleClient.DiscoveredWhoop?>(null) }
    var pickedStrap by remember { mutableStateOf<StandardHrSource.DiscoveredStrap?>(null) }
    var pickedMachine by remember { mutableStateOf<com.otidotid.alke.ble.FtmsSource.DiscoveredMachine?>(null) }
    var nameDraft by remember { mutableStateOf("") }
    var askMakeActive by remember { mutableStateOf(false) }

    // Discovery-only HR source for the strap path (also Garmin Broadcast HR). Never persists, never
    // connects - we only read its `discovered` / `scanning` StateFlows while scanning. Created once.
    val hrScanner = remember { viewModel.makeStrapScanner() }
    // Discovery-only FTMS source for the gym-equipment path. Same throwaway contract.
    val ftmsScanner = remember { viewModel.makeFtmsScanner() }

    fun startScan(t: DeviceType) {
        when {
            t.isWhoop -> viewModel.presentWhoopScan(t.whoopModel ?: WhoopModel.WHOOP4)
            t == DeviceType.GymEquipment -> ftmsScanner.scan()
            else -> hrScanner.scan()
        }
    }

    fun stopAllScans() {
        viewModel.stopWhoopScan()
        hrScanner.stopScan()
        ftmsScanner.stopScan()
    }

    // Belt-and-braces: stop whichever scan is live whenever the wizard leaves composition.
    DisposableEffect(Unit) { onDispose { stopAllScans() } }

    fun goBack() {

        when (step) {
            WizardStep.Type -> Unit
            WizardStep.Prep -> step = WizardStep.Type
            WizardStep.Pick -> { stopAllScans(); step = WizardStep.Prep }
            WizardStep.Confirm -> {
                // Re-enter the pick step and restart its scan so the user can choose a different device.
                type?.let { startScan(it) }
                pickedWhoop = null; pickedStrap = null; pickedMachine = null
                step = WizardStep.Pick
            }
        }
    }

    val confirmAdvertisedName = run {
        pickedWhoop?.let { return@run it.name?.takeIf { n -> n.isNotBlank() } ?: (type?.title ?: "Device") }
        pickedStrap?.let { return@run it.name }
        pickedMachine?.let { return@run it.name }
        type?.title ?: "Device"
    }
    val confirmName = nameDraft.trim().ifEmpty { confirmAdvertisedName }
    val confirmBrand = when {
        type?.isWhoop == true -> "WHOOP"
        type == DeviceType.GymEquipment -> "Gym equipment"
        pickedStrap != null -> brandGuess(pickedStrap!!.name)
        else -> "Heart-rate strap"
    }
    val confirmRssi = pickedWhoop?.rssi ?: pickedStrap?.rssi ?: pickedMachine?.rssi ?: -70

    fun finishAdd(makeActive: Boolean) {
        stopAllScans()
        val now = System.currentTimeMillis() / 1000
        val pw = pickedWhoop
        val ps = pickedStrap
        val pm = pickedMachine

        val device: PairedDeviceRow? = when {
            pw != null && type?.whoopModel != null -> {
                // WHOOP: honest live capability set (no calibrated SpO₂ % — import-only; #548);
                // id namespaced by address; model "4.0" / "5.0 MG". Steps only on 5.0/MG.
                val wm = type!!.whoopModel!!
                val modelLabel = if (wm == WhoopModel.WHOOP4) "4.0" else "5.0 MG"
                PairedDeviceRow(
                    id = "whoop-${pw.address}",
                    brand = "WHOOP",
                    model = modelLabel,
                    nickname = confirmName,
                    peripheralId = pw.address,
                    sourceKind = SourceKind.liveBLE.name,
                    capabilities = WhoopLiveCapabilities.encoded(modelLabel),
                    status = DeviceStatus.paired.name,
                    addedAt = now,
                    lastSeenAt = now,
                )
            }
            ps != null -> {
                PairedDeviceRow(
                    id = "strap-${ps.address}",
                    brand = brandGuess(ps.name),
                    model = ps.name,
                    nickname = if (confirmName == ps.name) null else confirmName,
                    peripheralId = ps.address,
                    sourceKind = SourceKind.liveBLE.name,
                    capabilities = "hr,hrv",
                    status = DeviceStatus.paired.name,
                    addedAt = now,
                    lastSeenAt = now,
                )
            }
            pm != null -> {
                // FTMS gym machine: a live machine + (when reported) HR session, recorded via the existing
                // live-workout path. sourceKind "ftms" routes the SourceCoordinator to the FtmsSource.
                PairedDeviceRow(
                    id = "ftms-${pm.address}",
                    brand = "Gym equipment",
                    model = pm.name,
                    nickname = if (confirmName == pm.name) null else confirmName,
                    peripheralId = pm.address,
                    sourceKind = SourceKind.ftms.name,
                    capabilities = "hr",
                    status = DeviceStatus.paired.name,
                    addedAt = now,
                    lastSeenAt = now,
                )
            }
            else -> null
        }
        if (device == null) { onClose(); return }
        scope.launch { viewModel.registerDevice(device, makeActive = makeActive) }
        onClose()
    }


    AlertDialog(
        onDismissRequest = { stopAllScans(); onClose() },
        containerColor = Palette.surfaceOverlay,
        title = {
            val hTitle = headerTitle(step, type)
            val hSub = headerSubtitle(step)
            val showBack = step != WizardStep.Type
            Row(verticalAlignment = Alignment.Top) {
                if (showBack) {
                    IconButton(onClick = { goBack() }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = uiString(R.string.l10n_add_device_wizard_back_b52b36b7),
                            tint = Palette.textSecondary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(hTitle, style = AlkeType.title2, color = Palette.textPrimary)
                    hSub?.let {
                        Text(it, style = AlkeType.caption, color = Palette.textTertiary)
                    }
                }
                IconButton(onClick = { stopAllScans(); onClose() }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = uiString(R.string.l10n_add_device_wizard_close_bbfa773e), tint = Palette.textTertiary, modifier = Modifier.size(20.dp))
                }
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                when (step) {
                    WizardStep.Type -> TypeStep(onHelio = { showHelio = true }, onPick = { t ->
                        type = t; nameDraft = ""
                        step = WizardStep.Prep
                    })
                    WizardStep.Prep -> type?.let { t ->
                        PrepStep(t, onScan = { startScan(t); step = WizardStep.Pick })
                    }
                    WizardStep.Pick -> type?.let { t ->
                        when {
                            t.isWhoop -> WhoopPickStep(
                                viewModel = viewModel,
                                onSelect = { strap ->
                                    pickedWhoop = strap; pickedStrap = null; pickedMachine = null
                                    nameDraft = strap.name?.takeIf { it.isNotBlank() } ?: t.title
                                    viewModel.stopWhoopScan()
                                    step = WizardStep.Confirm
                                },
                                onRescan = { viewModel.presentWhoopScan(t.whoopModel ?: WhoopModel.WHOOP4) },
                            )
                            t == DeviceType.GymEquipment -> FtmsPickStep(
                                scanner = ftmsScanner,
                                onSelect = { machine ->
                                    pickedMachine = machine
                                    pickedWhoop = null; pickedStrap = null
                                    nameDraft = machine.name
                                    ftmsScanner.stopScan()
                                    step = WizardStep.Confirm
                                },
                                onRescan = { ftmsScanner.scan() },
                            )
                            else -> HrPickStep(
                                // Standard Bluetooth HR profile.
                                scanner = hrScanner,
                                onSelect = { strap ->
                                    pickedStrap = strap
                                    pickedWhoop = null; pickedMachine = null
                                    nameDraft = strap.name
                                    hrScanner.stopScan()
                                    step = WizardStep.Confirm
                                },
                                onRescan = { hrScanner.scan() },
                            )
                        }
                    }
                    WizardStep.Confirm -> ConfirmStep(
                        advertisedName = confirmAdvertisedName,
                        brand = confirmBrand,
                        rssi = confirmRssi,
                        name = nameDraft,
                        onName = { nameDraft = it },
                        onAdd = { askMakeActive = true },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {},
    )

    // After adding, offer to make the new device active.
    if (askMakeActive) {
        AlertDialog(
            onDismissRequest = { askMakeActive = false; finishAdd(makeActive = false) },
            containerColor = Palette.surfaceOverlay,
            title = { Text(uiString(R.string.l10n_add_device_wizard_make_this_your_active_device_b425485c), style = AlkeType.title2, color = Palette.textPrimary) },
            text = {
                Text(
                    uiString(R.string.l10n_add_device_wizard_make_confirmname_your_active_device_now_90ceb73e, confirmName),
                    style = AlkeType.subhead,
                    color = Palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { askMakeActive = false; finishAdd(makeActive = true) }) {
                    Text(uiString(R.string.l10n_add_device_wizard_make_active_75690bb8), style = AlkeType.body, color = Palette.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { askMakeActive = false; finishAdd(makeActive = false) }) {
                    Text(uiString(R.string.l10n_add_device_wizard_not_now_e4571490), style = AlkeType.body, color = Palette.textSecondary)
                }
            },
        )
    }

}


private fun headerTitle(step: WizardStep, type: DeviceType?): String = when (step) {
    WizardStep.Type -> "Add a device"
    WizardStep.Prep -> type?.title ?: "Add a device"
    WizardStep.Pick -> "Pick your device"
    WizardStep.Confirm -> "Name & confirm"
}

private fun headerSubtitle(step: WizardStep): String? = when (step) {
    WizardStep.Type -> "What are you adding?"
    WizardStep.Prep -> "Get it ready, then scan."
    WizardStep.Pick -> "Tap the one that's yours."
    WizardStep.Confirm -> null
}

// MARK: - Step 1 - type picker

@Composable
private fun TypeStep(onHelio: () -> Unit, onPick: (DeviceType) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TypeRow(Icons.Filled.Watch, DeviceType.Whoop5MG.title, "Newer WHOOP band with live data and history sync") {
            onPick(DeviceType.Whoop5MG)
        }
        TypeRow(Icons.Filled.Watch, DeviceType.Whoop4.title, "ALKE's primary, fully-supported band") {
            onPick(DeviceType.Whoop4)
        }
        if (com.otidotid.alke.helio.HelioLab.enabled) TypeRow(Icons.Filled.GraphicEq, "Amazfit Helio Strap", "Sync health data with Zepp") { onHelio() }
        TypeRow(Icons.Filled.FavoriteBorder, DeviceType.HrStrap.title, "Polar, Wahoo, Coospo, Garmin HRM") {
            onPick(DeviceType.HrStrap)
        }
        TypeRow(Icons.AutoMirrored.Filled.DirectionsRun, DeviceType.GymEquipment.title, "Treadmill, indoor bike, rower or cross-trainer (Bluetooth FTMS)") {
            onPick(DeviceType.GymEquipment)
        }

        WhoopFirstNote()
    }
}

@Composable
private fun TypeRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .frostedCardSurface(cornerRadius = 14.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = uiString(R.string.l10n_add_device_wizard_title_subtitle_8d9004e8, title, subtitle) }
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Palette.accent, modifier = Modifier.size(28.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = AlkeType.headline, color = Palette.textPrimary)
            Text(subtitle, style = AlkeType.caption, color = Palette.textTertiary)
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = Palette.textTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun WhoopFirstNote() {
    Row(
        modifier = Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Filled.FavoriteBorder, contentDescription = null, tint = Palette.textTertiary, modifier = Modifier.size(16.dp))
        Text(
            "WHOOP and Amazfit Helio Strap sync health data. Standard heart-rate straps and gym equipment support live training.",
            style = AlkeType.footnote,
            color = Palette.textTertiary,
        )
    }
}

/**
 * The one-phone pairing warning shown before pairing a WHOOP strap. A WHOOP band bonds to a single
 * device/app at a time, so connecting it to ALKE means it won't stream to the official WHOOP app at the
 * same time (and vice versa). Honest + reversible: re-pairing in the other app hands the strap back. No
 * em-dashes. Mirrors the iOS one-phone warning card so all platforms say the same thing.
 */
@Composable
private fun OnePhoneWarningCard() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.statusWarning.copy(alpha = 0.10f))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            Icons.Filled.PhonelinkErase,
            contentDescription = null,
            tint = Palette.statusWarning,
            modifier = Modifier.size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                uiString(R.string.l10n_add_device_wizard_one_phone_at_a_time_cff4ff44),
                style = AlkeType.headline,
                color = Palette.statusWarning,
            )
            Text(
                uiString(R.string.l10n_add_device_wizard_a_whoop_strap_bonds_to_a_d39bdf4a),
                style = AlkeType.footnote,
                color = Palette.statusWarning,
            )
        }
    }
}

// MARK: - Step 2 - type-specific prep + guidance

@Composable
private fun PrepStep(type: DeviceType, onScan: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when {
                    type.isWhoop -> Icons.Filled.Watch
                    type == DeviceType.GymEquipment -> Icons.AutoMirrored.Filled.DirectionsRun
                    else -> Icons.Filled.FavoriteBorder
                },
                contentDescription = null,
                tint = Palette.accent,
                modifier = Modifier.size(28.dp),
            )
            Text(type.title, style = AlkeType.title2, color = Palette.textPrimary)
        }

        if (type == DeviceType.Whoop5MG) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.statusWarning.copy(alpha = 0.10f))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Icons.Filled.Science, contentDescription = null, tint = Palette.statusWarning, modifier = Modifier.size(18.dp))
                Text(
                    uiString(R.string.l10n_add_device_wizard_whoop_5_0_mg_support_is_e452e686),
                    style = AlkeType.footnote,
                    color = Palette.statusWarning,
                )
            }
        }

        // A WHOOP strap bonds to ONE phone/app at a time. Make the trade-off explicit BEFORE pairing so it
        // isn't a surprise, with the honest reassurance that it is reversible. Mirrors the iOS one-phone
        // pairing warning card. Shown for both WHOOP models (the constraint is the strap's, not the app's).
        if (type.isWhoop) {
            OnePhoneWarningCard()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .frostedCardSurface(cornerRadius = 14.dp)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            prepInstructions(type).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                    Text("•", style = AlkeType.body, color = Palette.accent)
                    Text(line, style = AlkeType.body, color = Palette.textSecondary)
                }
            }
        }

        TextButton(
            onClick = onScan,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.accent)
                .semantics { contentDescription = uiString(R.string.l10n_add_device_wizard_scan_for_type_title_be2c98fb, type.title) },
        ) {
            Text(uiString(R.string.l10n_add_device_wizard_scan_28cba55d), style = AlkeType.headline, color = Palette.goldDeepText)
        }
    }
}

/** Type-specific "get it ready" guidance - the point of the branching wizard. US English copy. */
private fun prepInstructions(type: DeviceType): List<String> = when (type) {
    DeviceType.Whoop4 -> listOf(
        "Put your WHOOP 4.0 on your wrist and make sure it's awake.",
        "Make sure it's NOT connected to the official WHOOP app right now.",
        "ALKE will look for it nearby.",
    )
    DeviceType.Whoop5MG -> listOf(
        "WHOOP 5.0 / MG bonds to one device at a time, so unpair it from the official WHOOP app first.",
        "Put the band into pairing mode, on your wrist and awake.",
        "ALKE will look for it nearby.",
    )
    DeviceType.HrStrap -> listOf(
        "Wake your strap. Put it on, or dampen the contacts.",
        "Make sure it isn't connected to another app (a bike computer, the brand's own app…).",
        "ALKE will look for it nearby.",
    )
    DeviceType.GymEquipment -> listOf(
        "Wake the machine. Start pedalling, walking or rowing so it powers on its Bluetooth.",
        "Make sure it isn't already connected to another app (Zwift, the gym's app, a bike computer…).",
        "ALKE looks for machines that broadcast the standard Bluetooth Fitness Machine service.",
    )
}


// MARK: - Step 3 - pick from the live scan

@Composable
private fun WhoopPickStep(
    viewModel: AppViewModel,
    onSelect: (WhoopBleClient.DiscoveredWhoop) -> Unit,
    onRescan: () -> Unit,
) {
    val found by viewModel.discoveredWhoops.collectAsStateWithLifecycle()
    PickList(searching = true, isEmpty = found.isEmpty(), onRescan = onRescan) {
        found.sortedByDescending { it.rssi }.forEach { strap ->
            DiscoveredRow(
                name = strap.name?.takeIf { it.isNotBlank() } ?: "WHOOP",
                subtitle = "WHOOP",
                rssi = strap.rssi,
                onTap = { onSelect(strap) },
            )
        }
    }
}

@Composable
private fun HrPickStep(
    scanner: StandardHrSource,
    onSelect: (StandardHrSource.DiscoveredStrap) -> Unit,
    onRescan: () -> Unit,
) {
    val discovered by scanner.discovered.collectAsStateWithLifecycle()
    val scanning by scanner.scanning.collectAsStateWithLifecycle()
    // ALKE supported-device picker: Polar is not an offered device brand.
    // Exclude its advertised devices from this UI only; never delete existing
    // paired-device records, wearable history or the frozen BLE decoder.
    val visibleStraps = discovered.filterNot { com.otidotid.alke.polar.PolarModel.isPolar(it.name) }
    PickList(searching = scanning, isEmpty = visibleStraps.isEmpty(), onRescan = onRescan) {
        visibleStraps.sortedByDescending { it.rssi }.forEach { strap ->
            DiscoveredRow(
                name = strap.name,
                subtitle = brandGuess(strap.name),
                rssi = strap.rssi,
                onTap = { onSelect(strap) },
            )
        }
    }
}

@Composable
private fun FtmsPickStep(
    scanner: com.otidotid.alke.ble.FtmsSource,
    onSelect: (com.otidotid.alke.ble.FtmsSource.DiscoveredMachine) -> Unit,
    onRescan: () -> Unit,
) {
    val discovered by scanner.discovered.collectAsStateWithLifecycle()
    val scanning by scanner.scanning.collectAsStateWithLifecycle()
    PickList(searching = scanning, isEmpty = discovered.isEmpty(), onRescan = onRescan) {
        discovered.sortedByDescending { it.rssi }.forEach { machine ->
            DiscoveredRow(
                name = machine.name,
                subtitle = "Gym equipment",
                rssi = machine.rssi,
                onTap = { onSelect(machine) },
            )
        }
    }
}

/** Shared supported-device scan results and rescan controls. */
@Composable
private fun PickList(
    searching: Boolean,
    isEmpty: Boolean,
    onRescan: () -> Unit,
    rows: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.gap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatePill(
                if (searching) "Searching…" else "Idle",
                tone = if (searching) StrandTone.Accent else StrandTone.Neutral,
                pulsing = searching,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRescan) {
                Text(uiString(R.string.l10n_add_device_wizard_rescan_84661f6a), style = AlkeType.subhead, color = Palette.accent)
            }
        }
        if (isEmpty) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .frostedCardSurface(cornerRadius = 14.dp)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(color = Palette.accent, modifier = Modifier.size(22.dp))
                Text(uiString(R.string.l10n_add_device_wizard_searching_1a6a5ba8), style = AlkeType.body, color = Palette.textPrimary)
                Text(
                    uiString(R.string.l10n_add_device_wizard_make_sure_it_s_awake_and_8c40e59f),
                    style = AlkeType.subhead,
                    color = Palette.textSecondary,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.gap)) { rows() }
        }
    }
}

@Composable
private fun DiscoveredRow(name: String, subtitle: String, rssi: Int, onTap: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .frostedCardSurface(cornerRadius = 12.dp)
            .clickable(onClick = onTap)
            .semantics { contentDescription = uiString(R.string.l10n_add_device_wizard_name_signal_signalbars_level_rssi_of_6aa514f6, name, SignalBars.level(rssi)) }
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SignalBars(rssi)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = AlkeType.body, color = Palette.textPrimary)
            Text(subtitle, style = AlkeType.caption, color = Palette.textTertiary)
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = Palette.textTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

// MARK: - Step 4 - name + confirm

@Composable
private fun ConfirmStep(
    advertisedName: String,
    brand: String,
    rssi: Int,
    name: String,
    onName: (String) -> Unit,
    onAdd: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .frostedCardSurface(cornerRadius = 12.dp)
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SignalBars(rssi)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(advertisedName, style = AlkeType.headline, color = Palette.textPrimary)
                Text(brand, style = AlkeType.caption, color = Palette.textTertiary)
            }
        }

        Overline("Name")
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            singleLine = true,
            placeholder = { Text(uiString(R.string.l10n_add_device_wizard_device_name_79d7a157), style = AlkeType.body, color = Palette.textTertiary) },
            colors = wizardFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = uiString(R.string.l10n_add_device_wizard_device_name_79d7a157) },
        )

        TextButton(
            onClick = onAdd,
            enabled = name.trim().isNotEmpty(),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (name.trim().isNotEmpty()) Palette.accent else Palette.surfaceInset),
        ) {
            Text(
                uiString(R.string.l10n_add_device_wizard_add_61cc55aa),
                style = AlkeType.headline,
                color = if (name.trim().isNotEmpty()) Palette.goldDeepText else Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun wizardFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Palette.textPrimary,
    unfocusedTextColor = Palette.textPrimary,
    cursorColor = Palette.accent,
    focusedBorderColor = Palette.accent,
    unfocusedBorderColor = Palette.hairline,
    focusedContainerColor = Palette.surfaceInset,
    unfocusedContainerColor = Palette.surfaceInset,
)

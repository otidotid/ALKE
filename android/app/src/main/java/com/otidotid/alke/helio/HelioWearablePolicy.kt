package com.otidotid.alke.helio

import com.otidotid.alke.ble.LiveState

/** Selection only, no alteration of physiological scoring or source-specific raw quantities. */
internal object HelioWearablePolicy {
    enum class Provider { WHOOP, HELIO }
    data class SelectedHr(val provider: Provider, val bpm: Int)

    /** A disconnected/stale stream must not win. Never average two devices. */
    fun selectHr(whoop: LiveState, helio: LiveState, workout: Boolean): SelectedHr? {
        fun valid(state: LiveState): Int? =
            state.heartRate?.takeIf { state.connected && it in 30..220 }
        val primary = if (workout) Provider.HELIO else Provider.WHOOP
        val first = valid(if (workout) helio else whoop)
        if (first != null) return SelectedHr(primary, first)
        val fallback = valid(if (workout) whoop else helio)
        return fallback?.let { SelectedHr(if (workout) Provider.WHOOP else Provider.HELIO, it) }
    }

    /** WHOOP HR first for daily time-series, Helio fills missing time points. No addition. */
    fun dailyReadOrder(whoopIds: List<String>, helioId: String): List<String> =
        (whoopIds.filterNot { it == helioId } + helioId).distinct()

    /** Internal compatibility anchor only. Pairing Helio must never demote a registered WHOOP.
     *  Keep legacy generic-strap selection unchanged. */
    fun connectionAnchor(requested: String?, devices: List<com.otidotid.alke.data.PairedDeviceRow>): String? {
        val present = devices.filter { it.status != com.otidotid.alke.data.DeviceStatus.archived.name }
        val helio = present.firstOrNull { it.id == HelioLab.ID }
        if (helio == null) return requested
        val requestedRow = present.firstOrNull { it.id == requested }
        if (requestedRow != null && requestedRow.id != HelioLab.ID) return requested
        val whoop = present.filter { com.otidotid.alke.ble.SourceIdentity.isWhoop(it) }
            .sortedWith(compareByDescending<com.otidotid.alke.data.PairedDeviceRow> { it.status == com.otidotid.alke.data.DeviceStatus.active.name }
                .thenByDescending { !it.peripheralId.isNullOrBlank() })
            .firstOrNull()
        return whoop?.id ?: helio.id
    }

    /** Daily totals cannot prove disjoint wear windows. Keep the larger known total
     *  when Helio history is partial; never add two potentially overlapping totals. */
    fun selectSteps(helio: Int?, whoop: Int?): Int? {
        val h = helio?.takeIf { it >= 0 }
        val w = whoop?.takeIf { it >= 0 }
        return when {
            h == null -> w
            w == null -> h
            h >= w -> h
            else -> w
        }
    }

    /** Validated vendor percentage; never a WHOOP optical ADC count. */
    fun validSpo2(value: Double?): Double? = value?.takeIf { it.isFinite() && it in 80.0..100.0 }
}

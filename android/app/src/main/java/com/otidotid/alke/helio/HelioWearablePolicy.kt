package com.otidotid.alke.helio

import com.otidotid.alke.ble.LiveState

/** Selection only, no alteration of physiological scoring or source-specific raw quantities. */
internal object HelioWearablePolicy {
    enum class Provider { WHOOP, HELIO, TREX }
    data class SelectedHr(val provider: Provider, val bpm: Int)
    val trexId get() = com.otidotid.alke.trex.TrexLab.ID
    fun isAmazfit(id: String?) = id == HelioLab.ID || id == trexId
    fun selectHr(whoop: LiveState, helio: LiveState, workout: Boolean): SelectedHr? =
        selectHr(whoop, helio, LiveState(), workout)
    fun selectHr(whoop: LiveState, helio: LiveState, trex: LiveState, workout: Boolean): SelectedHr? {
        val order = if (workout) listOf(Provider.HELIO to helio, Provider.TREX to trex, Provider.WHOOP to whoop)
            else listOf(Provider.WHOOP to whoop, Provider.HELIO to helio, Provider.TREX to trex)
        return order.firstNotNullOfOrNull { (provider, state) ->
            state.heartRate?.takeIf { state.connected && state.wearDetected != false && it in 30..220 }?.let { SelectedHr(provider, it) }
        }
    }

    fun dailyReadOrder(whoopIds: List<String>, helioId: String): List<String> =
        (whoopIds.filterNot { it == helioId } + helioId).distinct()
    fun dailyReadOrder(whoopIds: List<String>, available: Set<String>): List<String> =
        (whoopIds.filterNot { isAmazfit(it) } + listOf(HelioLab.ID, trexId).filter { it in available }).distinct()

    /** The legacy registry anchor is not a radio exclusivity rule. */
    fun connectionAnchor(requested: String?, devices: List<com.otidotid.alke.data.PairedDeviceRow>): String? {
        val present = devices.filter { it.status != com.otidotid.alke.data.DeviceStatus.archived.name }
        val amazfit = listOf(HelioLab.ID, trexId).mapNotNull { id -> present.firstOrNull { it.id == id } }
        if (amazfit.isEmpty()) return requested
        val requestedRow = present.firstOrNull { it.id == requested }
        if (requestedRow != null && !isAmazfit(requestedRow.id)) return requested
        val whoop = present.filter { com.otidotid.alke.ble.SourceIdentity.isWhoop(it) }
            .sortedWith(compareByDescending<com.otidotid.alke.data.PairedDeviceRow> { it.status == com.otidotid.alke.data.DeviceStatus.active.name }
                .thenByDescending { !it.peripheralId.isNullOrBlank() })
            .firstOrNull()
        return whoop?.id ?: amazfit.first().id
    }
    fun selectSteps(helio: Int?, whoop: Int?): Int? = selectSteps(null, helio, whoop)
    fun selectSteps(trex: Int?, helio: Int?, whoop: Int?): Int? =
        sequenceOf(trex, helio, whoop).filterNotNull().firstOrNull { it >= 0 }
    fun selectSpo2(trex: Double?, helio: Double?, whoop: Double?): Double? =
        sequenceOf(trex, helio, whoop).mapNotNull { validSpo2(it) }.firstOrNull()

    /** Validated vendor percentage; never a WHOOP optical ADC count. */
    fun validSpo2(value: Double?): Double? = value?.takeIf { it.isFinite() && it in 80.0..100.0 }
}

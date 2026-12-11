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

    /** Validated vendor percentage; never a WHOOP optical ADC count. */
    fun validSpo2(value: Double?): Double? = value?.takeIf { it.isFinite() && it in 80.0..100.0 }
}

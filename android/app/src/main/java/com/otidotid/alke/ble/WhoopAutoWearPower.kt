package com.otidotid.alke.ble

/** Only live, device-reported wear transitions may change the automatic power overlay.
 * A disconnected link, no HR, or a historical wear event is not proof of removal. */
internal object WhoopAutoWearPower {
    const val OFF_CONFIRM_MS = 30_000L
    fun liveWearEvent(event: String, replayed: Boolean): Boolean? = when {
        replayed -> null
        event.startsWith("WRIST_ON") -> true
        event.startsWith("WRIST_OFF") -> false
        else -> null
    }

    fun canSave(connected: Boolean, bonded: Boolean, confirmedOffWrist: Boolean): Boolean =
        connected && bonded && confirmedOffWrist

    fun hourlyRefresh(manualLowRefresh: Boolean, autoSaving: Boolean): Boolean =
        manualLowRefresh || autoSaving

    fun backgroundCapture(requested: Boolean, autoSaving: Boolean): Boolean =
        requested && !autoSaving
}

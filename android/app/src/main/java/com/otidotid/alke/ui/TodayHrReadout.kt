package com.otidotid.alke.ui

import com.otidotid.alke.ble.LiveState

/** Display-only. Keep source connection identity, scoring, and historical graph unchanged. */
internal object TodayHrReadout {
    fun liveBpm(primary: LiveState, alternate: LiveState?, primaryOffWrist: Boolean = false,
                alternateOffWrist: Boolean = false, nowElapsed:Long?=null): Int? {
        fun usable(state: LiveState?, offWrist: Boolean): Int? =
            state?.let { com.otidotid.alke.helio.HelioWearablePolicy.freshBpm(it,nowElapsed) }?.takeIf { !offWrist && it in 35..220 }
        return usable(primary, primaryOffWrist) ?: usable(alternate, alternateOffWrist)
    }
}

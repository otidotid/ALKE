package com.otidotid.alke.helio

/** A disconnected transport never resets the history cadence. Monotonic time only, per driver/address.
 * A manual request is coalesced and may shorten a healthy interval, not an interrupted-pass cooldown.
 */
internal class TrexSyncSchedule {
    private var next = 0L
    private var retry = false
    @Synchronized fun due(now: Long) = now >= next
    @Synchronized fun begin(now: Long) {
        retry = true
        next = now + RETRY_MS
    }
    @Synchronized fun finish(now: Long, complete: Boolean) {
        retry = !complete
        next = now + if (complete) PERIOD_MS else RETRY_MS
    }
    @Synchronized fun manual(now: Long) {
        if (!retry) next = minOf(next, now + MANUAL_DELAY_MS)
    }
    @Synchronized fun remaining(now: Long) = (next - now).coerceAtLeast(0L)
    companion object {
        const val PERIOD_MS = 300_000L
        const val RETRY_MS = 180_000L
        const val MANUAL_DELAY_MS = 10_000L
    }
}

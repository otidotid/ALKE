package com.otidotid.alke.ai

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One ALKE Worker inference per app process. Only the head of the automatic
 * queue competes with interactive requests. Manual calls can use the gap.
 * No sensor payloads, credentials or queued jobs are persisted here.
 */
internal class CloudRequestQueue(
    private val gapMillis: Long = 2_000L,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val waitFor: suspend (Long) -> Unit = { delay(it) },
) {
    private val automatic = Mutex()
    private val wire = Mutex()
    private var completed: Long? = null // protected by wire

    suspend fun <T> send(background: Boolean = true, request: suspend () -> T): T {
        if (background) automatic.lock()
        try {
            while (true) {
                val remaining = wire.withLock {
                    currentCoroutineContext().ensureActive()
                    val remaining = if (background) completed?.let { gapMillis - (now() - it) } ?: 0L else 0L
                    if (remaining <= 0L) {
                        try { return request() } finally { completed = now() }
                    }
                    remaining
                }
                // Release the wire while waiting, then recheck after intervening chat.
                waitFor(remaining)
            }
        } finally {
            if (background) automatic.unlock()
        }
    }
}

internal val cloudRequests = CloudRequestQueue()

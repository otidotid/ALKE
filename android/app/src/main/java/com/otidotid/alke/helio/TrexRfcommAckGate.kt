package com.otidotid.alke.helio

import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/** One outstanding outbound data frame, as observed in Zepp's serial traffic.
 * ACK frames are consumed directly by the socket reader, independent of the channel router.
 */
internal class TrexRfcommAckGate {
    class Pending(val session: Int, val sequence: Int) {
        val result = CompletableDeferred<Unit>()
    }
    private val pending = AtomicReference<Pending?>(null)
    fun begin(session: Int, sequence: Int): Pending {
        val entry = Pending(session, sequence)
        check(pending.compareAndSet(null, entry)) { "RFCOMM data frame already pending" }
        return entry
    }
    // 0: unrelated/malformed; 1: accepted; -1: matching negative/unknown result.
    fun accept(payload: ByteArray): Int {
        val entry = pending.get() ?: return 0
        if (payload.size != 4 || TrexRfcommCodec.u8(payload[0]) != entry.session ||
            TrexRfcommCodec.u8(payload[1]) != entry.sequence) return 0
        if (TrexRfcommCodec.u8(payload[2]) == 1 && TrexRfcommCodec.u8(payload[3]) == 0) {
            entry.result.complete(Unit)
            return 1
        }
        entry.result.completeExceptionally(IOException("RFCOMM ACK rejected"))
        return -1
    }
    fun finish(entry: Pending) { pending.compareAndSet(entry, null) }
    fun fail() {
        pending.getAndSet(null)?.result?.completeExceptionally(IOException("RFCOMM session closed while awaiting ACK"))
    }
}

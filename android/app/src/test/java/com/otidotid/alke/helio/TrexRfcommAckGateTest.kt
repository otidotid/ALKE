package com.otidotid.alke.helio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TrexRfcommAckGateTest {
    @Test fun acceptsOnlyMatchingAckAndSupportsSequenceWrap() = runBlocking {
        val gate = TrexRfcommAckGate()
        val first = gate.begin(36, 255)
        assertEquals(0, gate.accept(byteArrayOf(35, -1, 1, 0)))
        assertEquals(0, gate.accept(byteArrayOf(36, 0, 1, 0)))
        assertEquals(0, gate.accept(byteArrayOf(36, -1, 1)))
        assertFalse(first.result.isCompleted)
        assertEquals(1, gate.accept(byteArrayOf(36, -1, 1, 0)))
        first.result.await()
        gate.finish(first)
        val second = gate.begin(36, 0)
        assertEquals(0, gate.accept(byteArrayOf(36, -1, 1, 0)))
        assertFalse(second.result.isCompleted)
        assertEquals(1, gate.accept(byteArrayOf(36, 0, 1, 0)))
        second.result.await()
        gate.finish(second)
    }
    @Test fun preventsConcurrentPendingAndReleasesOnDisconnect() = runBlocking {
        val gate = TrexRfcommAckGate()
        val first = gate.begin(36, 2)
        try { gate.begin(36, 3); fail("Concurrent frame accepted") }
        catch (_: IllegalStateException) {}
        gate.fail()
        try { first.result.await(); fail("Disconnect did not fail pending ACK") }
        catch (_: IOException) {}
        val next = gate.begin(37, 2)
        assertEquals(0, gate.accept(byteArrayOf(36, 2, 1, 0)))
        assertEquals(1, gate.accept(byteArrayOf(37, 2, 1, 0)))
        next.result.await()
        gate.finish(next)
    }
    @Test fun rejectsMatchingNegativeAck() = runBlocking {
        val gate = TrexRfcommAckGate()
        val first = gate.begin(36, 2)
        assertEquals(-1, gate.accept(byteArrayOf(36, 2, 0, 0)))
        try { first.result.await(); fail("Negative ACK accepted") }
        catch (_: IOException) {}
        gate.finish(first)
    }
}

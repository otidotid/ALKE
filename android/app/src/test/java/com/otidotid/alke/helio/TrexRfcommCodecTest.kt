package com.otidotid.alke.helio

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.UUID

class TrexRfcommCodecTest {
    private val c = TrexRfcommCodec

    @Test fun observedPublicDiscoveryFrame() {
        val expected = byteArrayOf(0x55,1,0,0,0,0x74,0xf2.toByte(),0xaa.toByte())
        assertArrayEquals(expected,c.encode(1,0))
        val frame = c.read(ByteArrayInputStream(expected))
        assertEquals(1,frame.command)
        assertEquals(0,frame.sequence)
        assertTrue(frame.payload.isEmpty())
    }

    @Test fun streamsAcrossReadBoundariesAndLargePackets() {
        val payload = ByteArray(32768) { (it % 256).toByte() }
        val combined = c.encode(7,255,payload) + c.encode(8,0,byteArrayOf(1,2,3,4))
        val input = object : ByteArrayInputStream(combined) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b,off,minOf(7,len))
        }
        val first = c.read(input)
        assertArrayEquals(payload,first.payload)
        assertEquals(255,first.sequence)
        assertEquals(8,c.read(input).command)
    }

    @Test fun rejectsBadChecksum() {
        val frame = c.encode(7,0,byteArrayOf(1,2,3))
        frame[5] = 2
        try { c.read(ByteArrayInputStream(frame)); fail("Invalid checksum accepted") }
        catch (_: IllegalStateException) {}
    }

    @Test fun dynamicallyParsesChannelsAndFreshSessionNonce() {
        val first = "00000016-0000-3512-2118-0009af100700"
        val second = "00000017-0000-3512-2118-0009af100700"
        val directory = byteArrayOf(1,2,0) + first.toByteArray(Charsets.US_ASCII) + byteArrayOf(0,9,0) +
            second.toByteArray(Charsets.US_ASCII) + byteArrayOf(0,11,0)
        val parsed = c.channels(directory)
        assertEquals(UUID.fromString(first),parsed[9])
        assertEquals(UUID.fromString(second),parsed[11])
        val nonce = byteArrayOf(10,20,30,40)
        val response = nonce + byteArrayOf(1,35,0,0x80.toByte(),0,0,0)
        assertEquals(TrexRfcommCodec.Session(35,32768),c.session(response,nonce))
        try { c.session(response,byteArrayOf(1,2,3,4)); fail("Stale nonce accepted") }
        catch (_: IllegalArgumentException) {}
        assertArrayEquals(byteArrayOf(35,11,0,1,7),c.channelPayload(35,11,byteArrayOf(7)))
    }
}

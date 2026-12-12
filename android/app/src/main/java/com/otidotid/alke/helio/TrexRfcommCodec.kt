package com.otidotid.alke.helio

import java.io.InputStream
import java.io.EOFException
import java.util.UUID

/**
 * Zepp Classic serial framing. Wire format confirmed against two private T-Rex
 * Ultra 2 traces. Reference: Gadgetbridge ZeppOsBtbrSupport (protocol behavior).
 * Independent implementation; no captured credentials or device identifiers.
 */
internal object TrexRfcommCodec {
    val service: UUID = UUID.fromString("00000022-0000-3512-2118-0009af100700")
    data class Frame(val command: Int, val sequence: Int, val payload: ByteArray)
    fun u8(b: Byte) = b.toInt() and 255
    fun u16(b: ByteArray, at: Int) = u8(b[at]) or (u8(b[at+1]) shl 8)
    fun crc(bytes: ByteArray, start: Int, end: Int): Int {
        var value = 0xffff
        for (i in start until end) {
            value = value xor (u8(bytes[i]) shl 8)
            repeat(8) { value = ((value shl 1) xor (if (value and 0x8000 != 0) 0x1021 else 0)) and 0xffff }
        }
        return value
    }
    fun encode(command: Int, sequence: Int, payload: ByteArray = byteArrayOf()): ByteArray {
        require(command in 1..255 && sequence in 0..255 && payload.size <= 65535)
        val result = ByteArray(payload.size + 8)
        result[0] = 0x55
        result[1] = command.toByte()
        result[2] = sequence.toByte()
        result[3] = payload.size.toByte()
        result[4] = (payload.size ushr 8).toByte()
        payload.copyInto(result, 5)
        val checksum = crc(result, 1, result.size-3)
        result[result.size-3] = checksum.toByte()
        result[result.size-2] = (checksum ushr 8).toByte()
        result[result.lastIndex] = 0xaa.toByte()
        return result
    }
    private fun InputStream.exact(count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = read(out, offset, count-offset)
            if (n < 0) throw EOFException("RFCOMM closed")
            if (n > 0) offset += n
        }
        return out
    }
    fun read(input: InputStream): Frame {
        // A socket read need not coincide with a protocol frame.
        var discarded = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("RFCOMM closed")
            if (b == 0x55) break
            check(++discarded < 65536) { "RFCOMM framing lost" }
        }
        val header = input.exact(4)
        val tail = input.exact(u16(header, 2)+3)
        val payload = tail.copyOfRange(0, tail.size-3)
        val body = header + payload
        check(u8(tail.last()) == 0xaa && crc(body, 0, body.size) == u16(tail, tail.size-3)) { "RFCOMM checksum or trailer invalid" }
        return Frame(u8(header[0]), u8(header[1]), payload)
    }
    fun channels(payload: ByteArray): Map<Int, UUID> {
        require(payload.size >= 3 && u8(payload[0]) <= 1) { "Unsupported channel directory" }
        val count = u16(payload, 1)
        require(count in 1..256)
        var pos = 3
        val channels = linkedMapOf<Int, UUID>()
        repeat(count) {
            val start = pos
            while (pos < payload.size && payload[pos] != 0.toByte()) pos++
            require(pos-start == 36 && pos+3 <= payload.size) { "Invalid channel directory" }
            val uuid = UUID.fromString(payload.copyOfRange(start,pos).toString(Charsets.US_ASCII))
            val number = u16(payload, pos+1)
            require(!channels.containsKey(number) && uuid !in channels.values)
            channels[number] = uuid
            pos += 3
        }
        require(pos == payload.size)
        return channels
    }
    data class Session(val id: Int, val mtu: Int)
    fun session(payload: ByteArray, nonce: ByteArray): Session {
        require(nonce.size == 4 && payload.size >= 8 && payload.copyOfRange(0,4).contentEquals(nonce)) { "Session nonce mismatch" }
        require(u8(payload[4]) == 1) { "Watch refused RFCOMM session" }
        return Session(u8(payload[5]), u16(payload,6).also { require(it >= 23) })
    }
    fun channelPayload(session: Int, channel: Int, bytes: ByteArray): ByteArray =
        byteArrayOf(session.toByte(), channel.toByte(), (channel ushr 8).toByte(), 1) + bytes
    fun ack(session: Int, sequence: Int): ByteArray =
        byteArrayOf(session.toByte(), sequence.toByte(), 1, 0)
}

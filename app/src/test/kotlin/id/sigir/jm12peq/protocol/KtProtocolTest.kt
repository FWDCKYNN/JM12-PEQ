package id.sigir.jm12peq.protocol

import id.sigir.jm12peq.protocol.KtProtocol.Band
import id.sigir.jm12peq.protocol.KtProtocol.FilterType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class KtProtocolTest {

    @Test
    fun readPacketFormat() {
        val p = KtProtocol.readPacket(0x26)
        assertEquals(10, p.size)
        assertEquals(0x26, p[0].toInt() and 0xFF)
        assertEquals(0x52, p[4].toInt() and 0xFF)
    }

    @Test
    fun eqSwitchReadCarriesValue3() {
        val p = KtProtocol.readPacket(KtProtocol.REG_EQ_SWITCH)
        assertEquals(3, p[6].toInt() and 0xFF)
    }

    @Test
    fun encodeBandGoldenBytes() {
        // PK 1000 Hz +3.0 dB Q 1.0 -> gain 30 (1E 00), freq register 500 (F4 01),
        // Q 1000 (E8 03), tipe 0.
        val packets = KtProtocol.encodeBand(0, Band(FilterType.PEAK, 1000, 3.0, 1.0))
        assertEquals(2, packets.size)
        assertEquals(0x26, packets[0][0].toInt() and 0xFF)
        assertEquals(0x57, packets[0][4].toInt() and 0xFF)
        assertArrayEquals(byteArrayOf(0x1E, 0x00, 0xF4.toByte(), 0x01), packets[0].copyOfRange(6, 10))
        assertEquals(0x27, packets[1][0].toInt() and 0xFF)
        assertArrayEquals(byteArrayOf(0xE8.toByte(), 0x03, 0x00, 0x00), packets[1].copyOfRange(6, 10))
    }

    @Test
    fun encodeDecodeRoundtrip() {
        val band = Band(FilterType.LOW_SHELF, 120, -4.5, 0.71)
        val packets = KtProtocol.encodeBand(2, band)
        val decoded = KtProtocol.decodeBand(
            2,
            packets[0].copyOfRange(6, 10),
            packets[1].copyOfRange(6, 10),
        )
        assertEquals(band.type, decoded.type)
        assertEquals(band.freqHz, decoded.freqHz)
        assertEquals(band.gainDb, decoded.gainDb, 0.001)
        assertEquals(band.q, decoded.q, 0.001)
    }

    @Test
    fun disabledBandWritesZeroGain() {
        val packets = KtProtocol.encodeBand(1, Band(FilterType.PEAK, 500, 6.0, 1.0, enabled = false))
        assertArrayEquals(byteArrayOf(0, 0), packets[0].copyOfRange(6, 8))
    }

    @Test
    fun validateRejectsOutOfRange() {
        assertNotNull(KtProtocol.validate(Band(FilterType.PEAK, 1000, 13.0, 1.0)))
        assertNotNull(KtProtocol.validate(Band(FilterType.PEAK, 1000, 3.0, 0.1)))
        assertNotNull(KtProtocol.validate(Band(FilterType.HIGH_SHELF, 8000, 9.0, 0.71)))
        assertNotNull(KtProtocol.validate(Band(FilterType.LOW_SHELF, 100, 3.0, 2.0)))
        assertNotNull(KtProtocol.validate(Band(FilterType.PEAK, 10, 3.0, 1.0)))
        assertNull(KtProtocol.validate(Band(FilterType.PEAK, 1000, 3.0, 1.0)))
    }

    @Test
    fun parseReplyChecksRegisterAndOp() {
        val reply = ByteArray(10)
        reply[0] = 0x26
        reply[4] = 0x52
        reply[6] = 30
        assertNotNull(KtProtocol.parseReply(reply, 0x26))
        assertNull(KtProtocol.parseReply(reply, 0x27))
        assertNull(KtProtocol.parseReply(reply, 0x26, write = true))
    }

    @Test
    fun globalGainScale() {
        assertEquals(0.0, KtProtocol.globalGainDb(13), 0.001)
        assertEquals(-6.0, KtProtocol.globalGainDb(9), 0.001)
        assertEquals(3.0, KtProtocol.globalGainDb(15), 0.001)
    }
}

package id.sigir.jm12peq.protocol

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Protokol register KT Micro untuk JCally JM12 firmware stok.
 * Sumber: catatan riset project (audit Contour Apache-2.0 dan devicePEQ 0BSD).
 * Payload 10 byte tanpa report ID; report ID 0x4B ditambah lapisan USB.
 */
object KtProtocol {
    const val VID = 0x31B2
    const val PID = 0x0111
    const val PRODUCT_NAME = "KT02H20 HIFI Audio"
    const val REPORT_ID = 0x4B
    const val PAYLOAD_BYTES = 10
    const val BAND_COUNT = 5

    const val REG_EQ_SWITCH = 0x24
    const val REG_BAND_BASE = 0x26
    const val REG_GLOBAL_GAIN = 0x3B

    const val EQ_OFF = 2
    const val EQ_ON = 3

    private const val OP_READ = 0x52
    private const val OP_WRITE = 0x57
    private const val OP_SAVE = 0x53

    enum class FilterType(val code: Int, val label: String) {
        PEAK(0, "PK"),
        LOW_SHELF(3, "LS"),
        HIGH_SHELF(4, "HS");

        companion object {
            fun fromCode(code: Int): FilterType? = entries.firstOrNull { it.code == code }
        }
    }

    data class Band(
        val type: FilterType = FilterType.PEAK,
        val freqHz: Int = 1000,
        val gainDb: Double = 0.0,
        val q: Double = 0.71,
        val enabled: Boolean = true,
    )

    fun readPacket(register: Int): ByteArray {
        val value = if (register == REG_EQ_SWITCH) byteArrayOf(3, 0, 0, 0) else ByteArray(4)
        return packet(register, OP_READ, value)
    }

    fun writePacket(register: Int, value: ByteArray): ByteArray {
        require(value.size == 4) { "Nilai register harus 4 byte" }
        return packet(register, OP_WRITE, value)
    }

    fun savePacket(): ByteArray = packet(0, OP_SAVE, ByteArray(4))

    fun eqSwitchPacket(on: Boolean): ByteArray =
        writePacket(REG_EQ_SWITCH, byteArrayOf((if (on) EQ_ON else EQ_OFF).toByte(), 0, 0, 0))

    fun globalGainPacket(step: Int): ByteArray {
        require(step in 1..15) { "Global gain langkah 1..15" }
        return writePacket(REG_GLOBAL_GAIN, byteArrayOf(step.toByte(), 0, 0, 0))
    }

    /** Dua paket tulis untuk satu band. [reservedByte] dipertahankan dari bacaan DAC bila ada. */
    fun encodeBand(index: Int, band: Band, reservedByte: Int = 0): List<ByteArray> {
        require(index in 0 until BAND_COUNT) { "Indeks band 0..4" }
        validate(band)?.let { throw IllegalArgumentException(it) }
        val gainTenths = if (band.enabled) (band.gainDb * 10).roundToInt() else 0
        val storedFreq = band.freqHz / 2
        val qMilli = (band.q * 1000).roundToInt()
        val gf = word(gainTenths) + word(storedFreq)
        val qt = word(qMilli) + byteArrayOf(band.type.code.toByte(), reservedByte.toByte())
        return listOf(
            writePacket(REG_BAND_BASE + index * 2, gf),
            writePacket(REG_BAND_BASE + index * 2 + 1, qt),
        )
    }

    fun decodeBand(index: Int, gfValue: ByteArray, qtValue: ByteArray): Band {
        require(index in 0 until BAND_COUNT) { "Indeks band 0..4" }
        require(gfValue.size == 4 && qtValue.size == 4) { "Nilai register harus 4 byte" }
        val gainTenths = signedWord(gfValue, 0)
        val storedFreq = unsignedWord(gfValue, 2)
        val qMilli = unsignedWord(qtValue, 0)
        val type = FilterType.fromCode(qtValue[2].toInt() and 0xFF) ?: FilterType.PEAK
        return Band(
            type = type,
            freqHz = storedFreq * 2,
            gainDb = gainTenths / 10.0,
            q = qMilli / 1000.0,
            enabled = gainTenths != 0,
        )
    }

    /** Nilai 4 byte dari payload respons, atau null bila respons tidak cocok. */
    fun parseReply(payload: ByteArray, register: Int, write: Boolean = false): ByteArray? {
        if (payload.size < PAYLOAD_BYTES) return null
        if ((payload[0].toInt() and 0xFF) != register) return null
        val expectedOp = if (write) OP_WRITE else OP_READ
        if ((payload[4].toInt() and 0xFF) != expectedOp) return null
        return payload.copyOfRange(6, 10)
    }

    fun validate(band: Band): String? {
        if (band.freqHz !in 20..20000) return "Frekuensi harus 20..20000 Hz"
        if (!band.gainDb.isFinite() || !band.q.isFinite()) return "Nilai tidak valid"
        return when (band.type) {
            FilterType.PEAK -> when {
                abs(band.gainDb) > 12.0 -> "Gain PK maksimal ±12 dB"
                band.q !in 0.2..10.0 -> "Q PK harus 0.2..10"
                else -> null
            }
            else -> when {
                abs(band.gainDb) > 6.0 -> "Gain shelf maksimal ±6 dB"
                band.q !in 0.7..1.0 -> "Q shelf harus 0.7..1.0"
                else -> null
            }
        }
    }

    /** dB global gain dari langkah register 0x3B: langkah 13 = 0 dB, 1.5 dB per langkah. */
    fun globalGainDb(step: Int): Double = (step - 13) * 1.5

    private fun packet(register: Int, op: Int, value: ByteArray): ByteArray {
        val p = ByteArray(PAYLOAD_BYTES)
        p[0] = register.toByte()
        p[4] = op.toByte()
        value.copyInto(p, 6)
        return p
    }

    private fun word(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun unsignedWord(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

    private fun signedWord(b: ByteArray, offset: Int): Int {
        val v = unsignedWord(b, offset)
        return if (v > 32767) v - 65536 else v
    }
}

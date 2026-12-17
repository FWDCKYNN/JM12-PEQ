package id.sigir.jm12peq

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.sigir.jm12peq.protocol.KtProtocol
import id.sigir.jm12peq.protocol.KtProtocol.Band
import id.sigir.jm12peq.protocol.KtProtocol.FilterType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private const val ACTION_USB_PERMISSION = "id.sigir.jm12peq.USB_PERMISSION"

data class DacSnapshot(
    val eqOn: Boolean,
    val bands: List<Band>,
    val globalGainStep: Int,
    val reservedBytes: List<Int>,
)

class MainActivity : ComponentActivity() {

    private val usbManager by lazy { getSystemService(Context.USB_SERVICE) as UsbManager }
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var connection: UsbDeviceConnection? = null
    private var hidInterface: UsbInterface? = null
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null

    private var status by mutableStateOf("Hubungkan JM12 untuk memulai.")
    private var busy by mutableStateOf(false)
    private var eqOn by mutableStateOf(true)
    private var globalGainStep by mutableStateOf(9)
    private val bands = mutableStateListOf<Band>().apply {
        addAll(List(KtProtocol.BAND_COUNT) { Band(freqHz = listOf(100, 300, 1000, 3000, 8000)[it]) })
    }
    private val logLines = mutableStateListOf<String>()
    private var lastSnapshot: DacSnapshot? = null
    private var reservedBytes: List<Int> = List(KtProtocol.BAND_COUNT) { 0 }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    status = if (granted) "Izin USB diberikan. Tekan Muat dari DAC."
                    else "Izin USB ditolak. Aplikasi tidak dapat berkomunikasi dengan DAC."
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> status = "JM12 terhubung. Tekan Muat dari DAC."
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    closeConnection()
                    status = "JM12 terputus."
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(usbReceiver, filter)
        }
        setContent {
            MaterialTheme {
                HomeScreen()
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(usbReceiver) }
        closeConnection()
        executor.shutdownNow()
        super.onDestroy()
    }

    // ---------- USB ----------

    private fun findDevice(): UsbDevice? =
        usbManager.deviceList.values.firstOrNull {
            it.vendorId == KtProtocol.VID && it.productId == KtProtocol.PID
        }

    private fun log(line: String) {
        mainHandler.post {
            logLines.add(line)
            while (logLines.size > 200) logLines.removeAt(0)
        }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    /** Buka koneksi. Mengembalikan pesan error, atau null bila siap. */
    private fun openConnection(): String? {
        val device = findDevice() ?: return "JM12 tidak ditemukan. Hubungkan DAC terlebih dahulu."
        val name = device.productName ?: ""
        if (name != KtProtocol.PRODUCT_NAME) {
            return "Perangkat 31B2:0111 terdeteksi tapi namanya \"$name\", bukan JM12. " +
                "Aplikasi menolak menulis ke perangkat yang tidak dikenal."
        }
        if (!usbManager.hasPermission(device)) {
            val intent = PendingIntent.getBroadcast(
                this, 0,
                Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            usbManager.requestPermission(device, intent)
            return "Meminta izin USB. Setujui dialognya, lalu tekan lagi."
        }
        if (connection != null) return null
        val conn = usbManager.openDevice(device) ?: return "Gagal membuka perangkat USB."
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
        log("Interface: " + interfaces.joinToString { "id=${it.id} class=${it.interfaceClass} ep=${it.endpointCount}" })
        val hid = interfaces.firstOrNull { it.id == 3 && it.interfaceClass == UsbConstants.USB_CLASS_HID }
            ?: interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
            ?: return "Interface HID tidak ditemukan."
        val endpoints = (0 until hid.endpointCount).map { hid.getEndpoint(it) }
        log("Endpoint HID ${hid.id}: " + endpoints.joinToString {
            "0x${it.address.toString(16)} type=${it.type} dir=${it.direction} max=${it.maxPacketSize}"
        })
        val input = endpoints.firstOrNull {
            it.type == UsbConstants.USB_ENDPOINT_XFER_INT && it.direction == UsbConstants.USB_DIR_IN
        } ?: return "Endpoint interrupt IN tidak ditemukan."
        val output = endpoints.firstOrNull {
            it.type == UsbConstants.USB_ENDPOINT_XFER_INT && it.direction == UsbConstants.USB_DIR_OUT
        }
        if (!conn.claimInterface(hid, true)) {
            conn.close()
            return "Gagal klaim interface HID."
        }
        connection = conn
        hidInterface = hid
        epIn = input
        epOut = output
        return null
    }

    private fun closeConnection() {
        runCatching { hidInterface?.let { connection?.releaseInterface(it) } }
        runCatching { connection?.close() }
        connection = null
        hidInterface = null
        epIn = null
        epOut = null
    }

    /** Kirim payload 10 byte, tunggu respons. Null bila timeout. */
    private fun transact(payload: ByteArray, expectReply: Boolean = true): ByteArray? {
        val conn = connection ?: return null
        val input = epIn ?: return null
        // Buang laporan lama yang mengantre.
        val drainBuf = ByteArray(64)
        var drained = 0
        while (drained < 16 && conn.bulkTransfer(input, drainBuf, drainBuf.size, 5) > 0) drained++

        val wire = byteArrayOf(KtProtocol.REPORT_ID.toByte()) + payload
        log("TX ${hex(wire)}")
        val sent = if (epOut != null) {
            conn.bulkTransfer(epOut, wire, wire.size, 500)
        } else {
            conn.controlTransfer(0x21, 0x09, (0x02 shl 8) or KtProtocol.REPORT_ID,
                hidInterface?.id ?: 0, wire, wire.size, 500)
        }
        if (sent != wire.size) {
            log("Kirim gagal: $sent dari ${wire.size} byte")
            return null
        }
        if (!expectReply) return ByteArray(0)
        val deadline = System.currentTimeMillis() + 500
        val buf = ByteArray(64)
        while (System.currentTimeMillis() < deadline) {
            val n = conn.bulkTransfer(input, buf, buf.size, 100)
            if (n > 0) {
                val raw = buf.copyOf(n)
                log("RX ${hex(raw)}")
                if ((raw[0].toInt() and 0xFF) == KtProtocol.REPORT_ID && raw.size >= 11) {
                    return raw.copyOfRange(1, 11)
                }
            }
        }
        log("Timeout menunggu respons")
        return null
    }

    private fun readRegister(register: Int): ByteArray? {
        repeat(3) {
            val reply = transact(KtProtocol.readPacket(register)) ?: return@repeat
            KtProtocol.parseReply(reply, register)?.let { return it }
        }
        return null
    }

    private fun readSnapshot(): DacSnapshot? {
        val eqValue = readRegister(KtProtocol.REG_EQ_SWITCH) ?: return null
        val eq = (eqValue[0].toInt() and 0xFF) and 1 == 1
        val readBands = mutableListOf<Band>()
        val reserved = mutableListOf<Int>()
        for (i in 0 until KtProtocol.BAND_COUNT) {
            val gf = readRegister(KtProtocol.REG_BAND_BASE + i * 2) ?: return null
            val qt = readRegister(KtProtocol.REG_BAND_BASE + i * 2 + 1) ?: return null
            readBands.add(KtProtocol.decodeBand(i, gf, qt))
            reserved.add(qt[3].toInt() and 0xFF)
        }
        val gainValue = readRegister(KtProtocol.REG_GLOBAL_GAIN) ?: return null
        val step = gainValue[0].toInt() and 0xFF
        return DacSnapshot(eq, readBands, step, reserved)
    }

    // ---------- Aksi ----------

    private fun runBusy(block: () -> String) {
        if (busy) return
        busy = true
        executor.execute {
            val message = try {
                block()
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
            mainHandler.post {
                status = message
                busy = false
            }
        }
    }

    private fun applySnapshotToUi(snapshot: DacSnapshot) {
        mainHandler.post {
            eqOn = snapshot.eqOn
            globalGainStep = snapshot.globalGainStep.coerceIn(1, 15)
            bands.clear()
            bands.addAll(snapshot.bands)
        }
        lastSnapshot = snapshot
        reservedBytes = snapshot.reservedBytes
    }

    private fun actionRead() = runBusy {
        openConnection()?.let { return@runBusy it }
        val snapshot = readSnapshot() ?: return@runBusy "Gagal membaca DAC. Periksa log pada Pengaturan."
        applySnapshotToUi(snapshot)
        val backupFile = File(filesDir, "backup.json")
        if (!backupFile.exists()) {
            backupFile.writeText(snapshotToJson(snapshot).toString())
            "Pengaturan terbaca. Cadangan awal tersimpan."
        } else {
            "Pengaturan terbaca dari DAC."
        }
    }

    private fun writeAll(target: DacSnapshot, before: DacSnapshot): String? {
        // Saklar EQ: hanya ditulis bila berubah (alur terbukti Contour).
        if (target.eqOn != before.eqOn) {
            val eqReply = transact(KtProtocol.eqSwitchPacket(target.eqOn))
                ?: return "Tidak ada respons saat menulis saklar EQ."
            val eqAck = KtProtocol.parseReply(eqReply, KtProtocol.REG_EQ_SWITCH, write = true)
                ?: return "Respons saklar EQ tidak cocok."
            if ((eqAck[0].toInt() and 0xFF) != 3) return "Saklar EQ tidak diakui DAC."
        }
        // Band
        for (i in 0 until KtProtocol.BAND_COUNT) {
            val packets = KtProtocol.encodeBand(i, target.bands[i], reservedBytes.getOrElse(i) { 0 })
            for (packet in packets) {
                val register = packet[0].toInt() and 0xFF
                val reply = transact(packet)
                    ?: return "Tidak ada respons saat menulis band ${i + 1}."
                val ack = KtProtocol.parseReply(reply, register, write = true)
                    ?: return "Respons band ${i + 1} tidak cocok."
                if ((ack[0].toInt() and 0xFF) != 3) return "Band ${i + 1} tidak diakui DAC."
            }
        }
        // Global gain: hanya ditulis bila berubah, supaya kiriman PEQ biasa
        // persis alur terbukti (band + SAVE) tanpa register ekstra.
        if (target.globalGainStep != before.globalGainStep) {
            val gainReply = transact(KtProtocol.globalGainPacket(target.globalGainStep))
                ?: return "Tidak ada respons saat menulis global gain."
            val gainAck = KtProtocol.parseReply(gainReply, KtProtocol.REG_GLOBAL_GAIN, write = true)
                ?: return "Respons global gain tidak cocok."
            if ((gainAck[0].toInt() and 0xFF) != 3) return "Global gain tidak diakui DAC."
        }
        return null
    }

    private fun actionSend(target: DacSnapshot, label: String) = runBusy {
        for (band in target.bands) {
            KtProtocol.validate(band)?.let { return@runBusy "Nilai tidak valid: $it" }
        }
        openConnection()?.let { return@runBusy it }
        // Baca dulu sebelum menulis, sekaligus cadangan segar di log.
        val before = readSnapshot() ?: return@runBusy "Gagal membaca DAC sebelum menulis. Dibatalkan."
        applySnapshotToUi(before)
        writeAll(target, before)?.let { return@runBusy "$it Penulisan dihentikan." }
        transact(KtProtocol.savePacket(), expectReply = false)
        log("SAVE terkirim, menunggu DAC kembali...")
        closeConnection()
        // DAC lepas dari USB sekitar 0,8 detik setelah SAVE, dan kadang
        // muncul lagi di bus sebelum siap menjawab. Coba baca berulang
        // sampai 10 detik, jangan langsung menyerah pada bacaan pertama.
        val deadline = System.currentTimeMillis() + 10000
        var after: DacSnapshot? = null
        while (System.currentTimeMillis() < deadline && after == null) {
            Thread.sleep(500)
            val device = findDevice() ?: continue
            if (!usbManager.hasPermission(device)) continue
            if (openConnection() != null) {
                closeConnection()
                continue
            }
            after = readSnapshot()
            if (after == null) closeConnection()
        }
        if (after == null) {
            return@runBusy "$label terkirim dan SAVE dilakukan, tapi DAC belum bisa dibaca lagi. " +
                "Lepas dan hubungkan kembali DAC, lalu tekan Muat dari DAC untuk verifikasi."
        }
        applySnapshotToUi(after)
        val matches = after.eqOn == target.eqOn &&
            after.globalGainStep == target.globalGainStep &&
            after.bands.zip(target.bands).all { (a, b) ->
                a.type == b.type && kotlin.math.abs(a.freqHz - b.freqHz) <= 2 &&
                    kotlin.math.abs(a.gainDb - if (b.enabled) b.gainDb else 0.0) < 0.05 &&
                    kotlin.math.abs(a.q - b.q) < 0.005
            }
        if (matches) "$label tersimpan permanen dan terverifikasi dari DAC."
        else "$label terkirim, tetapi isi DAC berbeda dari yang dikirim. Periksa log pada Pengaturan."
    }

    // ---------- Penyimpanan ----------

    private fun snapshotToJson(s: DacSnapshot): JSONObject = JSONObject().apply {
        put("eqOn", s.eqOn)
        put("globalGainStep", s.globalGainStep)
        put("bands", JSONArray().apply {
            s.bands.forEach { b ->
                put(JSONObject().apply {
                    put("type", b.type.name)
                    put("freqHz", b.freqHz)
                    put("gainDb", b.gainDb)
                    put("q", b.q)
                    put("enabled", b.enabled)
                })
            }
        })
    }

    private fun snapshotFromJson(json: JSONObject): DacSnapshot {
        val arr = json.getJSONArray("bands")
        val list = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Band(
                type = runCatching { FilterType.valueOf(o.getString("type")) }.getOrDefault(FilterType.PEAK),
                freqHz = o.getInt("freqHz"),
                gainDb = o.getDouble("gainDb"),
                q = o.getDouble("q"),
                enabled = o.optBoolean("enabled", true),
            )
        }
        return DacSnapshot(
            eqOn = json.optBoolean("eqOn", true),
            bands = list,
            globalGainStep = json.optInt("globalGainStep", 9),
            reservedBytes = reservedBytes,
        )
    }

    private fun parseAutoEq(text: String): Triple<List<Band>, Int, Int?> {
        val regex = Regex(
            """Filter\s+\d+:\s+(ON|OFF)\s+(PK|LS|HS|LSQ|HSQ|LSC|HSC|LP|HP)\s+Fc\s+([\d.]+)\s*Hz\s+Gain\s+([-\d.]+)\s*dB\s+Q\s+([-\d.]+)""",
            RegexOption.IGNORE_CASE,
        )
        val result = mutableListOf<Band>()
        var skipped = 0
        for (match in regex.findAll(text)) {
            val (onOff, typeText, fc, gain, q) = match.destructured
            val type = when (typeText.uppercase()) {
                "PK" -> FilterType.PEAK
                "LS", "LSQ", "LSC" -> FilterType.LOW_SHELF
                "HS", "HSQ", "HSC" -> FilterType.HIGH_SHELF
                else -> null
            }
            if (type == null || result.size >= KtProtocol.BAND_COUNT) {
                skipped++
                continue
            }
            val band = Band(
                type = type,
                freqHz = (fc.toDouble() / 2).roundToInt() * 2,
                gainDb = gain.toDouble(),
                q = q.toDouble(),
                enabled = onOff.equals("ON", ignoreCase = true),
            )
            if (KtProtocol.validate(band) != null) skipped++ else result.add(band)
        }
        while (result.size < KtProtocol.BAND_COUNT) {
            result.add(Band(freqHz = 1000, gainDb = 0.0, enabled = false))
        }
        // Baris "Preamp: -5.5 dB" (Squiglink/AutoEq) -> langkah global gain
        // terdekat. Preamp positif tidak dipakai (risiko clipping).
        val preampDb = Regex(
            """Preamp:\s*([-\d.]+)\s*dB""", RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        val preampStep = preampDb?.takeIf { it <= 0.0 }?.let {
            ((it.coerceIn(-18.0, 3.0) / 1.5).roundToInt() + 13).coerceIn(1, 15)
        }
        return Triple(result, skipped, preampStep)
    }

    // ---------- UI v0.2.2 (dark glass profesional) ----------

    private val bandColors = listOf(
        Color(0xFF8B7CFF), Color(0xFF4DA3FF), Color(0xFF2BD98A),
        Color(0xFFFFB84D), Color(0xFFFF6EC7),
    )

    private fun parseNumber(text: String): Double? =
        text.trim().replace('−', '-').replace('–', '-')
            .replace(" ", "").replace(',', '.').toDoubleOrNull()

    private fun fmt(value: Double, digits: Int = 1): String =
        "%+.${digits}f".format(value).replace('.', ',')

    /** Palet kaca: gelap (utama) dan terang. */
    private data class Palette(
        val dark: Boolean,
        val bg: Brush,
        val card: Color,
        val border: Color,
        val text: Color,
        val muted: Color,
        val accent: Color,
        val dialog: Color,
    )

    private fun palette(dark: Boolean): Palette = if (dark) Palette(
        dark = true,
        bg = Brush.verticalGradient(listOf(Color(0xFF10131C), Color(0xFF1B2140), Color(0xFF0C0F16))),
        card = Color.White.copy(alpha = 0.08f),
        border = Color.White.copy(alpha = 0.12f),
        text = Color(0xFFF2F5FA),
        muted = Color(0xFF9AA7BD),
        accent = Color(0xFF2DD4BF),
        dialog = Color(0xFF1A2033),
    ) else Palette(
        dark = false,
        bg = Brush.verticalGradient(listOf(Color(0xFFF4F7FC), Color(0xFFE3ECF9), Color(0xFFF8FAFD))),
        card = Color.White.copy(alpha = 0.55f),
        border = Color(0xFF1B2140).copy(alpha = 0.10f),
        text = Color(0xFF141A26),
        muted = Color(0xFF5A6B80),
        accent = Color(0xFF0E9594),
        dialog = Color(0xFFF2F6FC),
    )

    /** Label antarmuka dua bahasa. */
    private data class Labels(
        val connected: String, val connect: String, val equalizer: String,
        val settings: String, val loadDac: String, val preset: String,
        val save: String, val processing: String, val saveChip: String,
        val savePreset: String, val cancel: String, val close: String,
        val preampNote: String, val editorNote: String, val band: String,
        val frequency: String, val back: String, val theme: String,
        val language: String, val managePreset: String, val resetFlat: String,
        val restore: String, val log: String, val guide: String, val about: String,
    )

    private fun labels(en: Boolean): Labels = if (!en) Labels(
        "JM12 terhubung", "Hubungkan JM12 untuk memulai", "Equalizer",
        "Pengaturan", "Muat dari DAC", "Preset", "Simpan", "Memproses...",
        "Simpan ke Chip DAC", "Simpan sebagai Preset", "Batal", "Tutup",
        "Chip DAC bergerak dalam langkah 1,5 dB; nilai dibulatkan ke langkah terdekat.",
        "Perubahan pada editor diterapkan setelah penyimpanan ke chip DAC berhasil.",
        "Band EQ", "Frekuensi", "Kembali", "Tema", "Bahasa", "Kelola Preset",
        "Reset PEQ ke Flat", "Pulihkan Pengaturan Awal", "Log",
        "Panduan Penggunaan", "Tentang",
    ) else Labels(
        "JM12 connected", "Connect the JM12 to begin", "Equalizer",
        "Settings", "Load from DAC", "Preset", "Save", "Processing...",
        "Save to DAC Chip", "Save as Preset", "Cancel", "Close",
        "The DAC chip moves in 1.5 dB steps; values snap to the nearest step.",
        "Editor changes apply after saving to the DAC chip succeeds.",
        "Band EQ", "Frequency", "Back", "Theme", "Language", "Manage Presets",
        "Reset PEQ to Flat", "Restore Initial Settings", "Log",
        "User Guide", "About",
    )

    /** Respons gabungan aproksimasi (Gaussian/sigmoid di sumbu log) untuk kurva. */
    private fun responseDb(freqHz: Double): Double {
        var db = 0.0
        for (band in bands) {
            if (!band.enabled || band.gainDb == 0.0) continue
            val x = ln(freqHz / band.freqHz) / ln(2.0)
            db += when (band.type) {
                FilterType.PEAK -> band.gainDb * exp(-x * x * band.q * band.q)
                FilterType.LOW_SHELF -> band.gainDb / (1.0 + exp(2.2 * x))
                FilterType.HIGH_SHELF -> band.gainDb / (1.0 + exp(-2.2 * x))
            }
        }
        return db
    }

    @Composable
    private fun GlassCard(pal: Palette, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(20.dp))
                .background(pal.card)
                .border(1.dp, pal.border, RoundedCornerShape(20.dp))
                .padding(14.dp),
        ) { content() }
    }

    // Titik kurva dihitung sekali per perubahan bands (bukan tiap frame
    // Canvas), sumbu log dipra-hitung. 72 titik cukup halus di lebar HP.
    private val curveSteps = 72
    private val curveLogFreq = DoubleArray(curveSteps + 1) {
        ln(20.0) + ln(1000.0) * it / curveSteps
    }

    @Composable
    private fun EqCurve(selected: Int, pal: Palette) {
        val snapshot = bands.toList()
        val points = remember(snapshot) {
            FloatArray(curveSteps + 1) { i ->
                responseDb(exp(curveLogFreq[i])).toFloat()
            }
        }
        val dotDb = remember(snapshot) {
            FloatArray(snapshot.size) { responseDb(snapshot[it].freqHz.toDouble()).toFloat() }
        }
        val path = remember { Path() }
        val fill = remember { Path() }
        val glowStroke = remember { Stroke(width = 10f, cap = StrokeCap.Round) }
        val lineStroke = remember { Stroke(width = 4f, cap = StrokeCap.Round) }
        val grid = remember(pal) { pal.text.copy(alpha = 0.10f) }
        val zeroGrid = remember(pal) { pal.text.copy(alpha = 0.30f) }
        val fillColor = remember(pal) { pal.accent.copy(alpha = 0.14f) }
        val glowColor = remember(pal) { pal.accent.copy(alpha = 0.35f) }
        Canvas(modifier = Modifier.fillMaxWidth().height(104.dp)) {
            val w = size.width
            val h = size.height
            for (db in -12..12 step 6) {
                val y = h / 2 - (db / 14f) * (h / 2)
                drawLine(if (db == 0) zeroGrid else grid, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            }
            for (f in doubleArrayOf(100.0, 1000.0, 10000.0)) {
                val x = (ln(f / 20.0) / ln(1000.0) * w).toFloat()
                drawLine(grid, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
            }
            path.reset()
            for (i in 0..curveSteps) {
                val x = w * i / curveSteps
                val y = h / 2 - (points[i].coerceIn(-14f, 14f) / 14f) * (h / 2)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            fill.reset()
            fill.addPath(path); fill.lineTo(w, h); fill.lineTo(0f, h); fill.close()
            drawPath(fill, fillColor)
            drawPath(path, glowColor, style = glowStroke)
            drawPath(path, pal.accent, style = lineStroke)
            snapshot.forEachIndexed { index, band ->
                val x = (ln(band.freqHz / 20.0) / ln(1000.0) * w).toFloat()
                val y = h / 2 - (dotDb[index].coerceIn(-14f, 14f) / 14f) * (h / 2)
                drawCircle(pal.text, radius = if (index == selected) 11f else 7f, center = Offset(x, y))
                drawCircle(bandColors[index], radius = if (index == selected) 8f else 5f, center = Offset(x, y))
            }
        }
    }

    @Composable
    private fun GlassButton(
        text: String, pal: Palette, modifier: Modifier = Modifier,
        enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed) 0.96f else 1f,
            animationSpec = tween(120), label = "pressScale",
        )
        Box(
            modifier = modifier
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(RoundedCornerShape(50))
                .background(
                    when {
                        !enabled -> pal.card.copy(alpha = 0.4f)
                        primary -> pal.accent
                        else -> pal.card
                    },
                )
                .border(1.dp, if (primary) pal.accent else pal.border, RoundedCornerShape(50))
                .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                color = if (primary) Color(0xFF06231F) else pal.text,
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
            )
        }
    }

    /**
     * Kotak nilai ringkas, rentang satu baris kecil di bawah. Tanda
     * plus/minus ada di keyboard (KeyboardType.Text menampilkan simbol
     * di keyboard Samsung), bukan tombol di UI. Parser menerima +6,
     * -3,5, dan minus unicode.
     */
    @Composable
    private fun NumberField(
        label: String, valueText: String, rangeText: String, pal: Palette,
        modifier: Modifier = Modifier, onParsed: (Double) -> Unit,
    ) {
        var text by remember(valueText) { mutableStateOf(valueText) }
        Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            OutlinedTextField(
                value = text,
                onValueChange = { input ->
                    val filtered = input.filter { it.isDigit() || it in "+-−.," }
                    text = filtered
                    parseNumber(filtered)?.let(onParsed)
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                modifier = Modifier.fillMaxWidth().height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(pal.card).border(1.dp, pal.border, RoundedCornerShape(10.dp)),
                textStyle = TextStyle(
                    color = pal.text, fontSize = 13.sp, textAlign = TextAlign.Center,
                ),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedTextColor = pal.text,
                    unfocusedTextColor = pal.text,
                    cursorColor = pal.accent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            Text(
                "$label · $rangeText", color = pal.muted, fontSize = 9.sp,
                maxLines = 1, modifier = Modifier.padding(top = 3.dp),
            )
        }
    }

    /**
     * Slider berdiri custom: sentuh/seret langsung mengikuti jari, thumb
     * bulat bersih, garis detent + penanda "0" hanya di titik netral
     * gain/preamp. Angka skala samping dibuang (berdesakan); rentang
     * ditampilkan satu baris di bawah kotak nilai.
     */
    @Composable
    private fun VerticalSlider(
        value: Float, range: ClosedFloatingPointRange<Float>, pal: Palette,
        color: Color, centerValue: Float? = null, height: Int = 150,
        onChange: (Float) -> Unit,
    ) {
        val span = range.endInclusive - range.start
        val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
        var dragging by remember { mutableStateOf(false) }
        val animated by animateFloatAsState(
            targetValue = fraction,
            animationSpec = tween(if (dragging) 0 else 120),
            label = "vSlider",
        )
        val shown = if (dragging) fraction else animated
        var heightPx by remember { mutableStateOf(1f) }
        fun update(y: Float) {
            val f = (1f - y / heightPx).coerceIn(0f, 1f)
            onChange(range.start + f * span)
        }
        Box(modifier = Modifier.width(48.dp).height(height.dp)) {
            Box(
                modifier = Modifier.fillMaxSize()
                    .onSizeChanged { heightPx = it.height.toFloat() }
                    .pointerInput(range) {
                        detectTapGestures { offset -> update(offset.y) }
                    }
                    .pointerInput(range) {
                        detectVerticalDragGestures(
                            onDragStart = { dragging = true; update(it.y) },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                        ) { change, _ -> update(change.position.y); change.consume() }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2
                    val top = 14f
                    val bottom = size.height - 14f
                    val thumbY = bottom - shown * (bottom - top)
                    val track = pal.text.copy(alpha = 0.18f)
                    drawLine(track, Offset(cx, top), Offset(cx, bottom), strokeWidth = 10f, cap = StrokeCap.Round)
                    val fillFrom = if (centerValue != null) {
                        val cf = ((centerValue - range.start) / span).coerceIn(0f, 1f)
                        bottom - cf * (bottom - top)
                    } else bottom
                    drawLine(color, Offset(cx, fillFrom), Offset(cx, thumbY), strokeWidth = 10f, cap = StrokeCap.Round)
                    if (centerValue != null) {
                        drawLine(
                            pal.text.copy(alpha = 0.55f),
                            Offset(cx - 16f, fillFrom), Offset(cx + 16f, fillFrom),
                            strokeWidth = 3f, cap = StrokeCap.Round,
                        )
                    }
                    drawCircle(Color.White, radius = 17f, center = Offset(cx, thumbY))
                    drawCircle(color, radius = 13f, center = Offset(cx, thumbY))
                }
            }
            if (centerValue != null) {
                val cf = ((centerValue - range.start) / span).coerceIn(0f, 1f)
                Text(
                    "0", color = pal.muted, fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.CenterEnd)
                        .offset(y = ((0.5f - cf) * height).dp),
                )
            }
        }
    }

    @Composable
    private fun HomeScreen() {
        var selected by remember { mutableStateOf(0) }
        var showSaveChoice by remember { mutableStateOf(false) }
        var showClippingConfirm by remember { mutableStateOf(false) }
        var showPresetName by remember { mutableStateOf(false) }
        var showPresetList by remember { mutableStateOf(false) }
        var showAutoEq by remember { mutableStateOf(false) }
        var showImportText by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var showLog by remember { mutableStateOf(false) }
        var showGuide by remember { mutableStateOf(false) }
        var showAbout by remember { mutableStateOf(false) }
        var confirmReset by remember { mutableStateOf(false) }
        var confirmRestore by remember { mutableStateOf(false) }
        var presetName by remember { mutableStateOf("") }
        var importText by remember { mutableStateOf("") }
        var themeMode by remember { mutableStateOf(0) } // 0 gelap, 1 terang, 2 sistem
        var english by remember { mutableStateOf(false) }
        var presetVersion by remember { mutableStateOf(0) }
        var pendingExport by remember { mutableStateOf<Pair<String, String>?>(null) }

        val dark = when (themeMode) {
            1 -> false
            2 -> isSystemInDarkTheme()
            else -> true
        }
        val pal = remember(dark) { palette(dark) }
        val t = remember(english) { labels(english) }
        // Status koneksi dibaca ulang tiap status berubah (colok/cabut/izin).
        val connected = remember(status) { findDevice() != null }

        fun applyToEditor(snapshot: DacSnapshot, message: String) {
            eqOn = snapshot.eqOn
            globalGainStep = snapshot.globalGainStep.coerceIn(1, 15)
            bands.clear()
            bands.addAll(snapshot.bands.take(KtProtocol.BAND_COUNT))
            while (bands.size < KtProtocol.BAND_COUNT) {
                bands.add(Band(freqHz = 1000, gainDb = 0.0, enabled = false))
            }
            status = message
        }

        fun loadPresets(): JSONObject {
            val file = File(filesDir, "presets.json")
            return if (file.exists()) {
                runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
            } else JSONObject()
        }

        fun savePreset(name: String) {
            val all = loadPresets()
            all.put(name, snapshotToJson(DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes)))
            File(filesDir, "presets.json").writeText(all.toString())
            presetVersion++
            status = "Preset \"$name\" tersimpan. Belum dikirim ke DAC."
        }

        fun deletePreset(name: String) {
            val all = loadPresets()
            all.remove(name)
            File(filesDir, "presets.json").writeText(all.toString())
            presetVersion++
            status = "Preset \"$name\" dihapus."
        }

        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            runCatching {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                    ?: error("File kosong")
                val trimmed = text.trim()
                if (trimmed.startsWith("{")) {
                    val json = JSONObject(trimmed)
                    val snapshotJson = if (json.has("bands")) json
                    else json.getJSONObject(json.keys().next())
                    applyToEditor(snapshotFromJson(snapshotJson), "Preset dari file dimuat ke editor. Belum dikirim ke DAC.")
                } else {
                    val (parsed, skipped, preampStep) = parseAutoEq(text)
                    bands.clear()
                    bands.addAll(parsed)
                    if (preampStep != null) globalGainStep = preampStep
                    status = "File dimuat ke editor. $skipped band dilewati." +
                        (if (preampStep != null) " Preamp ikut diatur." else "") +
                        " Belum dikirim ke DAC."
                }
            }.onFailure { status = "Gagal mengimpor file: ${it.message}" }
        }

        val exportLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            val pending = pendingExport
            pendingExport = null
            if (uri == null || pending == null) return@rememberLauncherForActivityResult
            runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(pending.second.toByteArray()) }
                status = "Preset \"${pending.first}\" diekspor."
            }.onFailure { status = "Gagal mengekspor preset: ${it.message}" }
        }

        Box(modifier = Modifier.fillMaxSize().background(pal.bg)) {
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("JM12 PEQ", color = pal.text, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier.width(8.dp).height(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(if (connected) Color(0xFF2BD98A) else pal.muted),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (connected) t.connected else t.connect,
                                color = pal.muted, fontSize = 12.sp,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.equalizer, color = pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(4.dp))
                        Switch(checked = eqOn, onCheckedChange = { eqOn = it })
                        Spacer(Modifier.width(4.dp))
                        GlassButton("⚙", pal) { showSettings = true }
                    }
                }

                Text(status, color = pal.muted, fontSize = 13.sp)

                GlassCard(pal, Modifier.fillMaxWidth()) { EqCurve(selected, pal) }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton(t.loadDac, pal, Modifier.weight(1f), enabled = !busy) { actionRead() }
                    GlassButton(t.preset, pal, Modifier.weight(1f), enabled = !busy) { showPresetList = true }
                    GlassButton("AutoEq", pal, Modifier.weight(1f), enabled = !busy) { showAutoEq = true }
                }

                // Kartu band (kiri) + fader preamp tegak (kanan).
                val preampDb = KtProtocol.globalGainDb(globalGainStep)
                var dragTotal by remember { mutableStateOf(0f) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassCard(
                        pal,
                        Modifier.weight(1f).pointerInput(selected) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragTotal = 0f },
                                onDragEnd = {
                                    if (dragTotal < -60f) selected = (selected + 1).coerceAtMost(4)
                                    if (dragTotal > 60f) selected = (selected - 1).coerceAtLeast(0)
                                },
                            ) { _, amount -> dragTotal += amount }
                        },
                    ) {
                        AnimatedContent(
                            targetState = selected,
                            transitionSpec = {
                                val dir = if (targetState > initialState) 1 else -1
                                (slideInHorizontally(tween(260)) { dir * it / 3 } + fadeIn(tween(260)))
                                    .togetherWith(
                                        slideOutHorizontally(tween(260)) { -dir * it / 3 } +
                                            fadeOut(tween(200)),
                                    )
                            },
                            label = "bandSwipe",
                        ) { index ->
                            BandEditor(index, bands[index], pal, t) { updated ->
                                if (updated != bands[index]) bands[index] = updated
                            }
                        }
                    }
                    GlassCard(pal, Modifier.width(100.dp)) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Preamp", color = pal.text, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            VerticalSlider(
                                value = preampDb.toFloat(),
                                range = -18f..3f,
                                pal = pal, color = pal.accent,
                                centerValue = 0f, height = 196,
                            ) { db ->
                                val snapped = (db * 2).roundToInt() / 2.0
                                val step = ((snapped / 1.5).roundToInt() + 13).coerceIn(1, 15)
                                if (step != globalGainStep) globalGainStep = step
                            }
                            Text("${fmt(preampDb)} dB", color = pal.text,
                                fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            NumberField(
                                "dB", fmt(preampDb),
                                "−18 s.d. +3", pal, Modifier.width(72.dp),
                            ) { db ->
                                globalGainStep = ((db.coerceIn(-18.0, 3.0) / 1.5).roundToInt() + 13)
                                    .coerceIn(1, 15)
                            }
                        }
                    }
                }
                Text(t.preampNote, color = pal.muted, fontSize = 10.sp)

                // Indikator titik + chip band
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    repeat(KtProtocol.BAND_COUNT) { index ->
                        Box(
                            modifier = Modifier.padding(horizontal = 3.dp)
                                .width(if (index == selected) 18.dp else 7.dp).height(7.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (index == selected) bandColors[index] else pal.text.copy(alpha = 0.25f))
                                .clickable { selected = index },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    repeat(KtProtocol.BAND_COUNT) { index ->
                        val isSelected = index == selected
                        Box(
                            modifier = Modifier.weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (isSelected) bandColors[index] else pal.card)
                                .border(1.dp, if (isSelected) bandColors[index] else pal.border, RoundedCornerShape(50))
                                .clickable { selected = index }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${t.band} ${index + 1}",
                                color = if (isSelected) Color.White else pal.text,
                                fontWeight = FontWeight.SemiBold, fontSize = 11.sp,
                            )
                        }
                    }
                }

                Spacer(Modifier.weight(1f))
                GlassButton(
                    text = if (busy) t.processing else t.save,
                    pal = pal, modifier = Modifier.fillMaxWidth(),
                    enabled = !busy, primary = true,
                ) { showSaveChoice = true }
                Text(t.editorNote, color = pal.muted, fontSize = 11.sp)
            }

            if (showSettings) {
                SettingsScreen(
                    pal = pal, t = t, english = english, themeMode = themeMode,
                    presetNames = remember(presetVersion) {
                        loadPresets().keys().asSequence().toList()
                    },
                    onBack = { showSettings = false },
                    onTheme = { themeMode = it },
                    onLanguage = { english = it },
                    onDeletePreset = { deletePreset(it) },
                    onExportPreset = { name ->
                        val json = loadPresets().optJSONObject(name)
                        if (json != null) {
                            pendingExport = name to JSONObject().put(name, json).toString(2)
                            exportLauncher.launch("$name.json")
                        }
                    },
                    onResetFlat = { confirmReset = true },
                    onRestore = { confirmRestore = true },
                    onLog = { showLog = true },
                    onGuide = { showGuide = true },
                    onAbout = { showAbout = true },
                )
            }
        }

        if (showSaveChoice) {
            AlertDialog(
                onDismissRequest = { showSaveChoice = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.save, color = pal.accent) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassButton(t.saveChip, pal, Modifier.fillMaxWidth(), enabled = !busy, primary = true) {
                            showSaveChoice = false
                            val maxBoost = bands.filter { it.enabled }.maxOfOrNull { it.gainDb } ?: 0.0
                            if (maxBoost + KtProtocol.globalGainDb(globalGainStep) > 0) {
                                showClippingConfirm = true
                            } else {
                                actionSend(DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes), "Pengaturan")
                            }
                        }
                        GlassButton(t.savePreset, pal, Modifier.fillMaxWidth(), enabled = !busy) {
                            showSaveChoice = false
                            showPresetName = true
                        }
                        Text(
                            "Penyimpanan ke chip DAC bersifat permanen; DAC terlepas dari USB sesaat " +
                                "selama proses. Preset hanya tersimpan di ponsel.",
                            fontSize = 12.sp,
                        )
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { showSaveChoice = false }) { Text(t.cancel, color = pal.accent) } },
            )
        }

        if (showClippingConfirm) {
            val maxBoost = bands.filter { it.enabled }.maxOfOrNull { it.gainDb } ?: 0.0
            val preampDb = KtProtocol.globalGainDb(globalGainStep)
            AlertDialog(
                onDismissRequest = { showClippingConfirm = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text("Peringatan Clipping", color = pal.accent) },
                text = {
                    Text(
                        "Boost terbesar ${fmt(maxBoost)} dB dengan preamp " +
                            "${fmt(preampDb)} dB berisiko clipping.",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showClippingConfirm = false
                        actionSend(DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes), "Pengaturan")
                    }) { Text("Lanjut Simpan", color = pal.accent, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { showClippingConfirm = false }) {
                        Text(t.cancel, color = pal.accent)
                    }
                },
            )
        }

        if (showPresetName) {
            AlertDialog(
                onDismissRequest = { showPresetName = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text("Nama Preset", color = pal.accent) },
                text = {
                    OutlinedTextField(
                        value = presetName,
                        onValueChange = { presetName = it },
                        label = { Text("Nama preset", color = pal.accent) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (presetName.isBlank()) {
                            status = "Isi nama preset terlebih dahulu."
                        } else {
                            savePreset(presetName.trim())
                            showPresetName = false
                        }
                    }) { Text(t.savePreset, color = pal.accent) }
                },
                dismissButton = { TextButton(onClick = { showPresetName = false }) { Text(t.cancel, color = pal.accent) } },
            )
        }

        if (showPresetList) {
            val names = remember(presetVersion) { loadPresets().keys().asSequence().toList() }
            AlertDialog(
                onDismissRequest = { showPresetList = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.preset, color = pal.accent) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (names.isEmpty()) Text("Belum ada preset tersimpan.")
                        names.forEach { name ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                GlassButton(name, pal, Modifier.weight(1f)) {
                                    val all = loadPresets()
                                    applyToEditor(
                                        snapshotFromJson(all.getJSONObject(name)),
                                        "Preset \"$name\" dimuat ke editor. Belum dikirim ke DAC.",
                                    )
                                    showPresetList = false
                                }
                                GlassButton("Hapus", pal) { deletePreset(name) }
                            }
                        }
                        GlassButton("Impor Preset dari Folder", pal, Modifier.fillMaxWidth()) {
                            showPresetList = false
                            importLauncher.launch(arrayOf("text/*", "application/json", "*/*"))
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { showPresetList = false }) { Text(t.close, color = pal.accent) } },
            )
        }

        if (showAutoEq) {
            val targets = listOf(
                "Harman Target" to listOf(
                    Band(FilterType.LOW_SHELF, 60, 2.0, 0.71),
                    Band(FilterType.PEAK, 150, 1.0, 1.0),
                    Band(FilterType.PEAK, 1000, 0.5, 1.0),
                    Band(FilterType.PEAK, 3000, 1.5, 1.0),
                    Band(FilterType.HIGH_SHELF, 10000, 1.0, 0.71),
                ),
                "Bass Boost" to listOf(
                    Band(FilterType.LOW_SHELF, 60, 4.0, 0.71),
                    Band(FilterType.PEAK, 150, 2.5, 1.0),
                    Band(FilterType.PEAK, 1000, 0.0, 1.0),
                    Band(FilterType.PEAK, 3000, 0.5, 1.0),
                    Band(FilterType.HIGH_SHELF, 10000, 0.5, 0.71),
                ),
                "Vocal Presence" to listOf(
                    Band(FilterType.LOW_SHELF, 60, -1.0, 0.71),
                    Band(FilterType.PEAK, 150, -0.5, 1.0),
                    Band(FilterType.PEAK, 1000, 1.5, 1.0),
                    Band(FilterType.PEAK, 3000, 2.5, 1.0),
                    Band(FilterType.HIGH_SHELF, 10000, 1.0, 0.71),
                ),
                "Treble Extension" to listOf(
                    Band(FilterType.LOW_SHELF, 60, 0.5, 0.71),
                    Band(FilterType.PEAK, 150, 0.0, 1.0),
                    Band(FilterType.PEAK, 1000, 0.5, 1.0),
                    Band(FilterType.PEAK, 3000, 1.5, 1.0),
                    Band(FilterType.HIGH_SHELF, 8000, 3.0, 0.71),
                ),
                "Flat / Netral" to listOf(
                    Band(FilterType.LOW_SHELF, 60, 0.0, 0.71, enabled = false),
                    Band(FilterType.PEAK, 150, 0.0, 1.0, enabled = false),
                    Band(FilterType.PEAK, 1000, 0.0, 1.0, enabled = false),
                    Band(FilterType.PEAK, 3000, 0.0, 1.0, enabled = false),
                    Band(FilterType.HIGH_SHELF, 10000, 0.0, 0.71, enabled = false),
                ),
            )
            AlertDialog(
                onDismissRequest = { showAutoEq = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text("AutoEq", color = pal.accent) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Pilih target kurva. Hasilnya dimuat ke editor dan belum dikirim ke DAC.",
                            fontSize = 12.sp,
                        )
                        targets.forEach { (name, presetBands) ->
                            GlassButton(name, pal, Modifier.fillMaxWidth()) {
                                bands.clear()
                                bands.addAll(presetBands)
                                status = "Target \"$name\" dimuat ke editor. Belum dikirim ke DAC."
                                showAutoEq = false
                            }
                        }
                        GlassButton("Tempel Teks AutoEq", pal, Modifier.fillMaxWidth()) {
                            showAutoEq = false
                            showImportText = true
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { showAutoEq = false }) { Text(t.close, color = pal.accent) } },
            )
        }

        if (showImportText) {
            AlertDialog(
                onDismissRequest = { showImportText = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text("Impor AutoEq", color = pal.accent) },
                text = {
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        label = { Text("Tempel teks Filter ... Fc ... Gain ... Q", color = pal.accent) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showImportText = false
                        val (parsed, skipped, preampStep) = parseAutoEq(importText)
                        bands.clear()
                        bands.addAll(parsed)
                        if (preampStep != null) globalGainStep = preampStep
                        status = "Impor selesai ke editor. $skipped band dilewati " +
                            "(di luar batas atau lebih dari 5). Belum dikirim ke DAC."
                    }) { Text("Impor", color = pal.accent) }
                },
                dismissButton = { TextButton(onClick = { showImportText = false }) { Text(t.cancel, color = pal.accent) } },
            )
        }

        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.resetFlat, color = pal.accent) },
                text = {
                    Text(
                        "Seluruh band ditulis kembali ke 0 dB dan disimpan permanen ke chip DAC. " +
                            "Preamp tidak diubah. Lanjutkan?",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmReset = false
                        showSettings = false
                        val flat = bands.map { it.copy(gainDb = 0.0, enabled = false) }
                        actionSend(DacSnapshot(eqOn, flat, globalGainStep, reservedBytes), "Reset PEQ")
                    }) { Text(t.resetFlat, color = pal.accent) }
                },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(t.cancel, color = pal.accent) } },
            )
        }

        if (confirmRestore) {
            AlertDialog(
                onDismissRequest = { confirmRestore = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.restore, color = pal.accent) },
                text = {
                    Text(
                        "Pengaturan dari cadangan pembacaan pertama ditulis kembali ke chip DAC " +
                            "dan disimpan permanen. Lanjutkan?",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmRestore = false
                        showSettings = false
                        val file = File(filesDir, "backup.json")
                        if (!file.exists()) {
                            status = "Belum ada cadangan. Tekan Muat dari DAC terlebih dahulu."
                        } else {
                            actionSend(snapshotFromJson(JSONObject(file.readText())), "Pengaturan awal")
                        }
                    }) { Text(t.restore, color = pal.accent) }
                },
                dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text(t.cancel, color = pal.accent) } },
            )
        }

        if (showLog) {
            AlertDialog(
                onDismissRequest = { showLog = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.log, color = pal.accent) },
                text = {
                    Text(
                        logLines.joinToString("\n").ifEmpty { "(log kosong)" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    )
                },
                confirmButton = { TextButton(onClick = { showLog = false }) { Text(t.close, color = pal.accent) } },
            )
        }

        if (showGuide) {
            AlertDialog(
                onDismissRequest = { showGuide = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.guide, color = pal.accent) },
                text = {
                    Text(
                        "1. Hubungkan JM12 ke ponsel (Android 9+, USB host/OTG).\n" +
                            "2. Tekan Muat dari DAC dan setujui izin USB. Pembacaan pertama " +
                            "tersimpan otomatis sebagai cadangan pengaturan awal.\n" +
                            "3. Atur 5 band EQ dan preamp. Geser kartu band menyamping atau " +
                            "ketuk chip Band EQ untuk berpindah band. Nilai dapat digeser " +
                            "atau diketik langsung.\n" +
                            "4. Tekan Simpan, lalu Simpan ke Chip DAC. DAC terlepas dari USB " +
                            "sesaat selama penyimpanan; ini normal. Aplikasi membaca ulang " +
                            "pengaturan untuk verifikasi.\n" +
                            "5. Untuk kembali ke pengaturan awal, gunakan Pengaturan, lalu " +
                            "Pulihkan Pengaturan Awal.\n\n" +
                            "Catatan: perubahan editor baru diterapkan setelah penyimpanan " +
                            "berhasil. Nonaktifkan Dolby Atmos dan EQ bawaan ponsel untuk " +
                            "menghindari pemrosesan ganda. Pada Squiglink, batasi jumlah " +
                            "filter menjadi 5 dan gunakan Export biasa, bukan Export " +
                            "Graphic EQ.",
                        modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    )
                },
                confirmButton = { TextButton(onClick = { showGuide = false }) { Text(t.close, color = pal.accent) } },
            )
        }

        if (showAbout) {
            AlertDialog(
                onDismissRequest = { showAbout = false },
                containerColor = pal.dialog,
                titleContentColor = pal.text,
                textContentColor = pal.text,
                title = { Text(t.about, color = pal.accent) },
                text = {
                    Text(
                        "JM12 PEQ versi 0.2.2\n\n" +
                            "Aplikasi Android untuk mengakses parametric equalizer 5 band " +
                            "pada JCally JM12 (chip KT02H20), tanpa PC dan tanpa " +
                            "memodifikasi firmware.\n\n" +
                            "Copyright (C) 2026 FWDCKYNN\n" +
                            "Dilisensikan di bawah GNU General Public License v3.0.\n\n" +
                            "Protokol komunikasi chip dipelajari dari proyek open-source " +
                            "Contour (Apache-2.0), devicePEQ (0BSD), dan ja11-config " +
                            "(EUPL-1.2).\n\n" +
                            "Proyek ini tidak berafiliasi dengan JCally, FiiO, atau KTMicro.",
                    )
                },
                confirmButton = { TextButton(onClick = { showAbout = false }) { Text(t.close, color = pal.accent) } },
            )
        }
    }

    @Composable
    private fun SettingsScreen(
        pal: Palette, t: Labels, english: Boolean, themeMode: Int,
        presetNames: List<String>,
        onBack: () -> Unit, onTheme: (Int) -> Unit, onLanguage: (Boolean) -> Unit,
        onDeletePreset: (String) -> Unit, onExportPreset: (String) -> Unit,
        onResetFlat: () -> Unit, onRestore: () -> Unit,
        onLog: () -> Unit, onGuide: () -> Unit, onAbout: () -> Unit,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().background(pal.bg)
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassButton("← ${t.back}", pal) { onBack() }
                Spacer(Modifier.width(12.dp))
                Text(t.settings, color = pal.text, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }

            GlassCard(pal, Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t.theme, color = pal.text, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Gelap", "Terang", "Sistem").forEachIndexed { index, name ->
                            Box(
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(50))
                                    .background(if (themeMode == index) pal.accent else pal.card)
                                    .border(1.dp, pal.border, RoundedCornerShape(50))
                                    .clickable { onTheme(index) }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    name,
                                    color = if (themeMode == index) Color(0xFF06231F) else pal.text,
                                    fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                                )
                            }
                        }
                    }
                    Text(t.language, color = pal.text, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Indonesia" to false, "English" to true).forEach { (name, en) ->
                            Box(
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(50))
                                    .background(if (english == en) pal.accent else pal.card)
                                    .border(1.dp, pal.border, RoundedCornerShape(50))
                                    .clickable { onLanguage(en) }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    name,
                                    color = if (english == en) Color(0xFF06231F) else pal.text,
                                    fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }

            GlassCard(pal, Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t.managePreset, color = pal.text, fontWeight = FontWeight.Bold)
                    if (presetNames.isEmpty()) {
                        Text("Belum ada preset tersimpan.", color = pal.muted, fontSize = 13.sp)
                    }
                    presetNames.forEach { name ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(name, color = pal.text, modifier = Modifier.weight(1f), fontSize = 14.sp)
                            GlassButton("Ekspor", pal) { onExportPreset(name) }
                            GlassButton("Hapus", pal) { onDeletePreset(name) }
                        }
                    }
                }
            }

            GlassButton(t.resetFlat, pal, Modifier.fillMaxWidth()) { onResetFlat() }
            GlassButton(t.restore, pal, Modifier.fillMaxWidth()) { onRestore() }
            GlassButton(t.log, pal, Modifier.fillMaxWidth()) { onLog() }
            GlassButton(t.guide, pal, Modifier.fillMaxWidth()) { onGuide() }
            GlassButton(t.about, pal, Modifier.fillMaxWidth()) { onAbout() }
        }
    }

    @Composable
    private fun BandEditor(index: Int, band: Band, pal: Palette, t: Labels, onChange: (Band) -> Unit) {
        val color = bandColors[index]
        val gainLimit = if (band.type == FilterType.PEAK) 12.0 else 6.0
        val qRange = if (band.type == FilterType.PEAK) 0.2f..10f else 0.7f..1.0f
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        "${t.band} ${index + 1}",
                        color = pal.text, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    )
                    Text(
                        "${band.type.label} · ${band.freqHz} Hz · ${fmt(band.gainDb)} dB · " +
                            "Q ${"%.2f".format(band.q).replace('.', ',')}",
                        color = pal.muted, fontSize = 12.sp,
                    )
                }
                Switch(checked = band.enabled, onCheckedChange = { onChange(band.copy(enabled = it)) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterType.entries.forEach { type ->
                    val isSelected = band.type == type
                    Box(
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(if (isSelected) color else pal.card)
                            .border(1.dp, if (isSelected) color else pal.border, RoundedCornerShape(50))
                            .clickable {
                                val adjusted = when (type) {
                                    FilterType.PEAK -> band.copy(type = type)
                                    else -> band.copy(
                                        type = type,
                                        gainDb = band.gainDb.coerceIn(-6.0, 6.0),
                                        q = band.q.coerceIn(0.7, 1.0),
                                    )
                                }
                                onChange(adjusted)
                            }
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                    ) {
                        Text(
                            type.label,
                            color = if (isSelected) Color.White else pal.text,
                            fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(t.frequency, color = pal.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    VerticalSlider(
                        value = ln(band.freqHz.toDouble()).toFloat(),
                        range = ln(20.0).toFloat()..ln(20000.0).toFloat(),
                        pal = pal, color = color,
                    ) {
                        val hz = (exp(it.toDouble()) / 2).roundToInt().coerceIn(10, 10000) * 2
                        onChange(band.copy(freqHz = hz))
                    }
                    NumberField(
                        "Hz", band.freqHz.toString(),
                        "20–20k", pal, Modifier.width(64.dp),
                    ) { hz ->
                        val even = (hz.coerceIn(20.0, 20000.0) / 2).roundToInt() * 2
                        onChange(band.copy(freqHz = even.coerceIn(20, 20000)))
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Gain", color = pal.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    VerticalSlider(
                        value = band.gainDb.toFloat(),
                        range = (-gainLimit).toFloat()..gainLimit.toFloat(),
                        pal = pal, color = color, centerValue = 0f,
                    ) {
                        val g = (it * 10).roundToInt() / 10.0
                        // Menggeser gain berarti band dipakai; tanpa ini band mati
                        // (gain awal 0 dari DAC) terkirim tetap 0 dB.
                        onChange(band.copy(gainDb = g, enabled = band.enabled || g != 0.0))
                    }
                    NumberField(
                        "dB", fmt(band.gainDb),
                        "−${gainLimit.toInt()} s.d. +${gainLimit.toInt()}", pal,
                        Modifier.width(64.dp),
                    ) { db ->
                        val g = (db.coerceIn(-gainLimit, gainLimit) * 10).roundToInt() / 10.0
                        onChange(band.copy(gainDb = g, enabled = band.enabled || g != 0.0))
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Q", color = pal.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    VerticalSlider(
                        value = band.q.toFloat().coerceIn(qRange.start, qRange.endInclusive),
                        range = qRange, pal = pal, color = color,
                    ) {
                        val q = (it * 100).roundToInt() / 100.0
                        onChange(band.copy(q = q))
                    }
                    NumberField(
                        "Q", "%.2f".format(band.q).replace('.', ','),
                        if (band.type == FilterType.PEAK) "0,2–10" else "0,7–1,0",
                        pal, Modifier.width(64.dp),
                    ) { q ->
                        val clamped = q.coerceIn(qRange.start.toDouble(), qRange.endInclusive.toDouble())
                        onChange(band.copy(q = (clamped * 100).roundToInt() / 100.0))
                    }
                }
            }
            KtProtocol.validate(band)?.let {
                Text(it, color = Color(0xFFFF8A80), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            }
        }
    }
}

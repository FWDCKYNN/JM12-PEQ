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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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

    private var status by mutableStateOf("Colok JM12, lalu tekan Muat setting DAC.")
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
                    status = if (granted) "Izin USB diberikan. Tekan Baca dari DAC."
                    else "Izin USB ditolak. App tidak bisa bicara dengan DAC."
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> status = "Perangkat USB tercolok. Tekan Baca dari DAC."
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    closeConnection()
                    status = "DAC dicabut."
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
        val device = findDevice() ?: return "JM12 tidak ditemukan. Colok DAC-nya dulu."
        val name = device.productName ?: ""
        if (name != KtProtocol.PRODUCT_NAME) {
            return "Perangkat 31B2:0111 terdeteksi tapi namanya \"$name\", bukan JM12. " +
                "App menolak menulis ke perangkat yang tidak dikenal."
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
        val snapshot = readSnapshot() ?: return@runBusy "Gagal membaca DAC. Lihat log di bawah."
        applySnapshotToUi(snapshot)
        val backupFile = File(filesDir, "backup.json")
        if (!backupFile.exists()) {
            backupFile.writeText(snapshotToJson(snapshot).toString())
            "Terbaca. Cadangan awal tersimpan di HP."
        } else {
            "Terbaca dari DAC."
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
                "Cabut-colok DAC, lalu tekan Baca dari DAC untuk verifikasi."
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
        else "$label terkirim, tapi isi DAC berbeda dari yang dikirim. Lihat tabel dan log."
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

    // ---------- UI Tahap 2 (playful) ----------

    private val bandColors = listOf(
        Color(0xFF7C4DFF), Color(0xFF2979FF), Color(0xFF00B248),
        Color(0xFFFF9100), Color(0xFFF500A5),
    )

    private fun parseNumber(text: String): Double? =
        text.trim().replace(',', '.').toDoubleOrNull()

    private fun fmt(value: Double, digits: Int = 1): String =
        "%+.${digits}f".format(value).replace('.', ',')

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
    private fun EqCurve(selected: Int) {
        val color = bandColors[selected]
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFE3EAE5), RoundedCornerShape(20.dp)),
        ) {
            val w = size.width
            val h = size.height
            // Garis grid horizontal tiap 6 dB, vertikal per dekade.
            for (db in listOf(-12, -6, 0, 6, 12)) {
                val y = h / 2 - (db / 14f) * (h / 2)
                drawLine(
                    if (db == 0) Color(0xFFBDBDBD) else Color(0xFFE8E8E8),
                    Offset(0f, y), Offset(w, y), strokeWidth = 1f,
                )
            }
            for (f in listOf(100.0, 1000.0, 10000.0)) {
                val x = (ln(f / 20.0) / ln(1000.0) * w).toFloat()
                drawLine(Color(0xFFE8E8E8), Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
            }
            fun yFor(db: Double): Float =
                (h / 2 - (db.coerceIn(-14.0, 14.0) / 14.0) * (h / 2)).toFloat()
            val path = Path()
            val steps = 120
            for (i in 0..steps) {
                val freq = 20.0 * exp(ln(1000.0) * i / steps)
                val x = w * i / steps
                val y = yFor(responseDb(freq))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            val fill = Path().apply {
                addPath(path); lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(fill, color.copy(alpha = 0.15f))
            drawPath(path, color, style = Stroke(width = 5f, cap = StrokeCap.Round))
            bands.forEachIndexed { index, band ->
                val x = (ln(band.freqHz / 20.0) / ln(1000.0) * w).toFloat()
                val y = yFor(responseDb(band.freqHz.toDouble()))
                drawCircle(Color.White, radius = if (index == selected) 13f else 9f, center = Offset(x, y))
                drawCircle(bandColors[index], radius = if (index == selected) 10f else 6.5f, center = Offset(x, y))
            }
        }
    }

    /** Tombol pill warna-warni dengan animasi tekan (mengecil sebentar). */
    @Composable
    private fun PlayfulButton(
        text: String,
        color: Color,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        textColor: Color = Color.White,
        onClick: () -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed) 0.93f else 1f,
            animationSpec = tween(120),
            label = "pressScale",
        )
        Box(
            modifier = modifier
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(RoundedCornerShape(50))
                .background(if (enabled) color else color.copy(alpha = 0.4f))
                .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
                .padding(horizontal = 16.dp, vertical = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, color = textColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }

    /** Kolom angka yang bisa diketik; koma atau titik sama-sama diterima. */
    @Composable
    private fun NumberField(
        label: String,
        valueText: String,
        onParsed: (Double) -> Unit,
        onDark: Boolean = false,
        modifier: Modifier = Modifier,
    ) {
        var text by remember(valueText) { mutableStateOf(valueText) }
        OutlinedTextField(
            value = text,
            onValueChange = { input ->
                text = input
                parseNumber(input)?.let(onParsed)
            },
            label = { Text(label, fontSize = 11.sp) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = modifier.width(118.dp),
            colors = if (onDark) {
                TextFieldDefaults.colors(
                    focusedContainerColor = Color.White.copy(alpha = 0.18f),
                    unfocusedContainerColor = Color.White.copy(alpha = 0.12f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedLabelColor = Color.White,
                    unfocusedLabelColor = Color.White.copy(alpha = 0.85f),
                    cursorColor = Color.White,
                    focusedIndicatorColor = Color.White,
                    unfocusedIndicatorColor = Color.White.copy(alpha = 0.5f),
                )
            } else {
                TextFieldDefaults.colors()
            },
        )
    }

    @Composable
    private fun HomeScreen() {
        var selected by remember { mutableStateOf(0) }
        var showSaveChoice by remember { mutableStateOf(false) }
        var showPresetName by remember { mutableStateOf(false) }
        var showPresetList by remember { mutableStateOf(false) }
        var showAutoEq by remember { mutableStateOf(false) }
        var showImportText by remember { mutableStateOf(false) }
        var showLog by remember { mutableStateOf(false) }
        var presetName by remember { mutableStateOf("") }
        var importText by remember { mutableStateOf("") }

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

        fun savePreset(name: String) {
            val file = File(filesDir, "presets.json")
            val all = if (file.exists()) JSONObject(file.readText()) else JSONObject()
            all.put(name, snapshotToJson(DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes)))
            file.writeText(all.toString())
            status = "Preset \"$name\" tersimpan di HP. Belum dikirim ke DAC."
        }

        // Impor preset dari folder: file teks AutoEq atau JSON preset.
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
            }.onFailure { status = "Gagal impor file: ${it.message}" }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFF7F8F7))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("JM12 PEQ", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("EQ aktif", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = eqOn, onCheckedChange = { eqOn = it })
                }
            }
            Text(status, fontSize = 14.sp)

            EqCurve(selected)

            // Pilihan band, bisa digeser horizontal.
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                bands.forEachIndexed { index, _ ->
                    val color = bandColors[index]
                    val isSelected = index == selected
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (isSelected) color else Color.White)
                            .border(2.dp, color, RoundedCornerShape(50))
                            .clickable { selected = index }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    ) {
                        Text(
                            "Band EQ ${index + 1}",
                            color = if (isSelected) Color.White else color,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            BandEditor(selected, bands[selected]) { updated -> bands[selected] = updated }

            // Preamp di bawah kartu band.
            val preampDb = KtProtocol.globalGainDb(globalGainStep)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE3EAE5), RoundedCornerShape(22.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Preamp", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    NumberField(
                        label = "Preamp dB",
                        valueText = fmt(preampDb),
                        onParsed = { db ->
                            globalGainStep = ((db.coerceIn(-18.0, 3.0) / 1.5).roundToInt() + 13)
                                .coerceIn(1, 15)
                        },
                    )
                }
                Slider(
                    value = preampDb.toFloat(),
                    onValueChange = { db ->
                        // UI melangkah 0,5 dB, chip DAC 1,5 dB: bulatkan ke langkah chip.
                        val snapped = (db * 2).roundToInt() / 2.0
                        globalGainStep = ((snapped / 1.5).roundToInt() + 13).coerceIn(1, 15)
                    },
                    valueRange = -18f..3f,
                    steps = 41,
                )
                Text(
                    "Nilai aktual ${fmt(preampDb)} dB (langkah $globalGainStep). " +
                        "Chip DAC melangkah 1,5 dB, nilai dibulatkan ke langkah terdekat.",
                    fontSize = 12.sp,
                    color = Color(0xFF5A6B60),
                )
            }

            val maxBoost = bands.filter { it.enabled }.maxOfOrNull { it.gainDb } ?: 0.0
            if (maxBoost + preampDb > 0) {
                Text(
                    "Peringatan: boost terbesar ${fmt(maxBoost)} dB dengan preamp " +
                        "${fmt(preampDb)} dB bisa clipping. Turunkan preamp.",
                    color = MaterialTheme.colorScheme.error,
                )
            }

            PlayfulButton(
                text = if (busy) "Memproses..." else "Save",
                color = Color(0xFF111111),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { showSaveChoice = true }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlayfulButton("Muat setting DAC", Color(0xFF00B248), Modifier.weight(1f), enabled = !busy) {
                    actionRead()
                }
                PlayfulButton("Preset", Color(0xFF2979FF), Modifier.weight(1f), enabled = !busy) {
                    showPresetList = true
                }
                PlayfulButton("AutoEq", Color(0xFFF500A5), Modifier.weight(1f), enabled = !busy) {
                    showAutoEq = true
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    val file = File(filesDir, "backup.json")
                    if (!file.exists()) {
                        status = "Belum ada cadangan. Muat setting DAC dulu."
                    } else {
                        actionSend(snapshotFromJson(JSONObject(file.readText())), "Cadangan awal")
                    }
                }, enabled = !busy) { Text("Pulihkan cadangan") }
                TextButton(onClick = { showLog = true }) { Text("Lihat log") }
            }
            Text(
                "Slider dan angka di sini baru editor. Suara berubah setelah Save ke chip DAC.",
                fontSize = 12.sp,
                color = Color(0xFF5A6B60),
            )
        }

        if (showSaveChoice) {
            AlertDialog(
                onDismissRequest = { showSaveChoice = false },
                title = { Text("Mau disimpan ke mana?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        PlayfulButton(
                            "Simpan ke chip DAC (permanen)", Color(0xFF7C4DFF),
                            Modifier.fillMaxWidth(), enabled = !busy,
                        ) {
                            showSaveChoice = false
                            actionSend(
                                DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes),
                                "Settingan",
                            )
                        }
                        PlayfulButton(
                            "Simpan sebagai preset EQ saja", Color(0xFF2979FF),
                            Modifier.fillMaxWidth(), enabled = !busy,
                        ) {
                            showSaveChoice = false
                            showPresetName = true
                        }
                        Text(
                            "Simpan ke chip DAC menulis setting permanen ke JM12; DAC lepas dari USB sebentar. " +
                                "Preset hanya tersimpan di HP.",
                            fontSize = 12.sp,
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showSaveChoice = false }) { Text("Batal") }
                },
            )
        }

        if (showPresetName) {
            AlertDialog(
                onDismissRequest = { showPresetName = false },
                title = { Text("Nama preset") },
                text = {
                    OutlinedTextField(
                        value = presetName,
                        onValueChange = { presetName = it },
                        label = { Text("Nama preset") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (presetName.isBlank()) {
                            status = "Isi nama preset dulu."
                        } else {
                            savePreset(presetName.trim())
                            showPresetName = false
                        }
                    }) { Text("Simpan preset") }
                },
                dismissButton = {
                    TextButton(onClick = { showPresetName = false }) { Text("Batal") }
                },
            )
        }

        if (showPresetList) {
            val file = File(filesDir, "presets.json")
            val names = if (file.exists()) {
                runCatching { JSONObject(file.readText()).keys().asSequence().toList() }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            AlertDialog(
                onDismissRequest = { showPresetList = false },
                title = { Text("Preset") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (names.isEmpty()) Text("Belum ada preset tersimpan.")
                        names.forEachIndexed { index, name ->
                            PlayfulButton(
                                name, bandColors[index % bandColors.size],
                                Modifier.fillMaxWidth(),
                            ) {
                                val all = JSONObject(File(filesDir, "presets.json").readText())
                                applyToEditor(
                                    snapshotFromJson(all.getJSONObject(name)),
                                    "Preset \"$name\" dimuat ke editor. Belum dikirim ke DAC.",
                                )
                                showPresetList = false
                            }
                        }
                        PlayfulButton("Impor preset dari folder...", Color(0xFF111111), Modifier.fillMaxWidth()) {
                            showPresetList = false
                            importLauncher.launch(arrayOf("text/*", "application/json", "*/*"))
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showPresetList = false }) { Text("Tutup") }
                },
            )
        }

        if (showAutoEq) {
            val targets = listOf(
                "Harman-ish" to listOf(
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
                "Vokal Jernih" to listOf(
                    Band(FilterType.LOW_SHELF, 60, -1.0, 0.71),
                    Band(FilterType.PEAK, 150, -0.5, 1.0),
                    Band(FilterType.PEAK, 1000, 1.5, 1.0),
                    Band(FilterType.PEAK, 3000, 2.5, 1.0),
                    Band(FilterType.HIGH_SHELF, 10000, 1.0, 0.71),
                ),
                "Treble Terang" to listOf(
                    Band(FilterType.LOW_SHELF, 60, 0.5, 0.71),
                    Band(FilterType.PEAK, 150, 0.0, 1.0),
                    Band(FilterType.PEAK, 1000, 0.5, 1.0),
                    Band(FilterType.PEAK, 3000, 1.5, 1.0),
                    Band(FilterType.HIGH_SHELF, 8000, 3.0, 0.71),
                ),
            )
            AlertDialog(
                onDismissRequest = { showAutoEq = false },
                title = { Text("AutoEq") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Pilih target, hasilnya masuk ke editor. Belum dikirim ke DAC.", fontSize = 12.sp)
                        targets.forEachIndexed { index, (name, presetBands) ->
                            PlayfulButton(name, bandColors[index % bandColors.size], Modifier.fillMaxWidth()) {
                                bands.clear()
                                bands.addAll(presetBands)
                                status = "Target AutoEq \"$name\" dimuat ke editor. Belum dikirim ke DAC."
                                showAutoEq = false
                            }
                        }
                        PlayfulButton("Tempel teks AutoEq sendiri", Color(0xFF111111), Modifier.fillMaxWidth()) {
                            showAutoEq = false
                            showImportText = true
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showAutoEq = false }) { Text("Tutup") }
                },
            )
        }

        if (showImportText) {
            AlertDialog(
                onDismissRequest = { showImportText = false },
                title = { Text("Import AutoEq") },
                text = {
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        label = { Text("Tempel teks Filter ... Fc ... Gain ... Q") },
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
                        status = "Import selesai ke editor. $skipped band dilewati " +
                            "(di luar batas atau lebih dari 5). Belum dikirim ke DAC."
                    }) { Text("Import") }
                },
                dismissButton = {
                    TextButton(onClick = { showImportText = false }) { Text("Batal") }
                },
            )
        }

        if (showLog) {
            AlertDialog(
                onDismissRequest = { showLog = false },
                title = { Text("Log") },
                text = {
                    Text(
                        logLines.joinToString("\n").ifEmpty { "(log kosong)" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showLog = false }) { Text("Tutup") }
                },
            )
        }
    }

    @Composable
    private fun BandEditor(index: Int, band: Band, onChange: (Band) -> Unit) {
        val color = bandColors[index]
        val gainLimit = if (band.type == FilterType.PEAK) 12.0 else 6.0
        val qRange = if (band.type == FilterType.PEAK) 0.2f..10f else 0.7f..1.0f
        val sliderColors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = Color.White,
            inactiveTrackColor = Color.White.copy(alpha = 0.35f),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(color)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        "Band EQ ${index + 1}",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp,
                    )
                    Text(
                        "${band.type.label} · ${band.freqHz} Hz · ${fmt(band.gainDb)} dB · Q ${"%.2f".format(band.q).replace('.', ',')}",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = band.enabled,
                    onCheckedChange = { onChange(band.copy(enabled = it)) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterType.entries.forEach { type ->
                    val isSelected = band.type == type
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (isSelected) Color.White else Color.White.copy(alpha = 0.25f))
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
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            type.label,
                            color = if (isSelected) color else Color.White,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Frekuensi", color = Color.White, fontWeight = FontWeight.Bold)
                NumberField(
                    label = "Hz",
                    valueText = band.freqHz.toString(),
                    onDark = true,
                    onParsed = { hz ->
                        val even = (hz.coerceIn(20.0, 20000.0) / 2).roundToInt() * 2
                        onChange(band.copy(freqHz = even.coerceIn(20, 20000)))
                    },
                )
            }
            Slider(
                value = ln(band.freqHz.toDouble()).toFloat(),
                onValueChange = {
                    val hz = (exp(it.toDouble()) / 2).roundToInt().coerceIn(10, 10000) * 2
                    onChange(band.copy(freqHz = hz))
                },
                valueRange = ln(20.0).toFloat()..ln(20000.0).toFloat(),
                colors = sliderColors,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Gain", color = Color.White, fontWeight = FontWeight.Bold)
                NumberField(
                    label = "Gain dB",
                    valueText = fmt(band.gainDb),
                    onDark = true,
                    onParsed = { db ->
                        val g = (db.coerceIn(-gainLimit, gainLimit) * 10).roundToInt() / 10.0
                        onChange(band.copy(gainDb = g, enabled = band.enabled || g != 0.0))
                    },
                )
            }
            Slider(
                value = band.gainDb.toFloat(),
                onValueChange = {
                    val g = (it * 10).roundToInt() / 10.0
                    // Geser gain = band mau dipakai. Tanpa ini band mati
                    // (gain awal 0 dari DAC) terkirim tetap 0 dB.
                    onChange(band.copy(gainDb = g, enabled = band.enabled || g != 0.0))
                },
                valueRange = (-gainLimit).toFloat()..gainLimit.toFloat(),
                colors = sliderColors,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Q", color = Color.White, fontWeight = FontWeight.Bold)
                NumberField(
                    label = "Q",
                    valueText = "%.2f".format(band.q).replace('.', ','),
                    onDark = true,
                    onParsed = { q ->
                        val clamped = q.coerceIn(qRange.start.toDouble(), qRange.endInclusive.toDouble())
                        onChange(band.copy(q = (clamped * 100).roundToInt() / 100.0))
                    },
                )
            }
            Slider(
                value = band.q.toFloat().coerceIn(qRange.start, qRange.endInclusive),
                onValueChange = {
                    val q = (it * 100).roundToInt() / 100.0
                    onChange(band.copy(q = q))
                },
                valueRange = qRange,
                colors = sliderColors,
            )
            KtProtocol.validate(band)?.let {
                Text(it, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

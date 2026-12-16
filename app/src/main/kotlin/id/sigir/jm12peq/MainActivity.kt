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
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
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

    private var status by mutableStateOf("Colok JM12, lalu tekan Baca dari DAC.")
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

    private fun parseAutoEq(text: String): Pair<List<Band>, Int> {
        val regex = Regex(
            """Filter\s+\d+:\s+(ON|OFF)\s+(PK|LS|HS|LSQ|HSQ|LP|HP)\s+Fc\s+([\d.]+)\s*Hz\s+Gain\s+([-\d.]+)\s*dB\s+Q\s+([-\d.]+)""",
            RegexOption.IGNORE_CASE,
        )
        val result = mutableListOf<Band>()
        var skipped = 0
        for (match in regex.findAll(text)) {
            val (onOff, typeText, fc, gain, q) = match.destructured
            val type = when (typeText.uppercase()) {
                "PK" -> FilterType.PEAK
                "LS", "LSQ" -> FilterType.LOW_SHELF
                "HS", "HSQ" -> FilterType.HIGH_SHELF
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
        return result to skipped
    }

    // ---------- UI sederhana (Tahap 1) ----------

    @Composable
    private fun HomeScreen() {
        var showSendConfirm by remember { mutableStateOf(false) }
        var showImport by remember { mutableStateOf(false) }
        var importText by remember { mutableStateOf("") }
        var presetName by remember { mutableStateOf("") }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("JM12 PEQ", style = MaterialTheme.typography.headlineMedium)
            Text(status)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actionRead() }, enabled = !busy) { Text("Baca dari DAC") }
                Button(onClick = { showSendConfirm = true }, enabled = !busy) {
                    Text("Kirim + Simpan permanen")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("EQ aktif")
                Switch(checked = eqOn, onCheckedChange = { eqOn = it })
            }
            Column {
                Text(
                    "Global gain: langkah $globalGainStep " +
                        "(${KtProtocol.globalGainDb(globalGainStep)} dB)"
                )
                Slider(
                    value = globalGainStep.toFloat(),
                    onValueChange = { globalGainStep = it.roundToInt() },
                    valueRange = 1f..15f,
                    steps = 13,
                )
            }

            bands.forEachIndexed { index, band ->
                BandEditor(index, band) { updated -> bands[index] = updated }
            }

            val maxBoost = bands.filter { it.enabled }.maxOfOrNull { it.gainDb } ?: 0.0
            if (maxBoost + KtProtocol.globalGainDb(globalGainStep) > 0) {
                Text(
                    "Peringatan: boost terbesar +${maxBoost} dB dengan global gain " +
                        "${KtProtocol.globalGainDb(globalGainStep)} dB bisa clipping. " +
                        "Turunkan global gain.",
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showImport = true }, enabled = !busy) {
                    Text("Import AutoEq")
                }
                OutlinedButton(
                    onClick = {
                        val file = File(filesDir, "backup.json")
                        if (!file.exists()) {
                            status = "Belum ada cadangan. Baca dari DAC dulu."
                        } else {
                            val backup = snapshotFromJson(JSONObject(file.readText()))
                            actionSend(backup, "Cadangan awal")
                        }
                    },
                    enabled = !busy,
                ) { Text("Pulihkan cadangan") }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Nama preset") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    if (presetName.isBlank()) {
                        status = "Isi nama preset dulu."
                    } else {
                        val file = File(filesDir, "presets.json")
                        val all = if (file.exists()) JSONObject(file.readText()) else JSONObject()
                        all.put(
                            presetName,
                            snapshotToJson(DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes)),
                        )
                        file.writeText(all.toString())
                        status = "Preset \"$presetName\" tersimpan di HP."
                    }
                }) { Text("Simpan preset") }
                OutlinedButton(onClick = {
                    val file = File(filesDir, "presets.json")
                    if (!file.exists()) {
                        status = "Belum ada preset."
                    } else {
                        val all = JSONObject(file.readText())
                        val names = all.keys().asSequence().toList()
                        val name = if (presetName.isNotBlank()) presetName else names.firstOrNull()
                        if (name == null || !all.has(name)) {
                            status = "Preset tidak ditemukan. Tersedia: ${names.joinToString()}"
                        } else {
                            val preset = snapshotFromJson(all.getJSONObject(name))
                            eqOn = preset.eqOn
                            globalGainStep = preset.globalGainStep
                            bands.clear()
                            bands.addAll(preset.bands)
                            status = "Preset \"$name\" dimuat ke editor. Belum dikirim ke DAC."
                        }
                    }
                }) { Text("Muat preset") }
                }
            }

            Text("Log", style = MaterialTheme.typography.titleMedium)
            Text(
                logLines.joinToString("\n"),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
            )
        }

        if (showSendConfirm) {
            AlertDialog(
                onDismissRequest = { showSendConfirm = false },
                title = { Text("Kirim ke DAC?") },
                text = {
                    Text(
                        "Settingan editor akan ditulis ke JM12 dan disimpan permanen. " +
                            "DAC akan lepas dari USB sebentar setelah simpan. " +
                            "Cadangan awal tetap tersimpan di HP."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showSendConfirm = false
                        actionSend(
                            DacSnapshot(eqOn, bands.toList(), globalGainStep, reservedBytes),
                            "Settingan",
                        )
                    }) { Text("Kirim") }
                },
                dismissButton = {
                    TextButton(onClick = { showSendConfirm = false }) { Text("Batal") }
                },
            )
        }

        if (showImport) {
            AlertDialog(
                onDismissRequest = { showImport = false },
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
                        showImport = false
                        val (parsed, skipped) = parseAutoEq(importText)
                        bands.clear()
                        bands.addAll(parsed)
                        status = "Import selesai ke editor. $skipped band dilewati " +
                            "(di luar batas atau lebih dari 5). Belum dikirim ke DAC."
                    }) { Text("Import") }
                },
                dismissButton = {
                    TextButton(onClick = { showImport = false }) { Text("Batal") }
                },
            )
        }
    }

    @Composable
    private fun BandEditor(index: Int, band: Band, onChange: (Band) -> Unit) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Band ${index + 1}", style = MaterialTheme.typography.titleMedium)
                    Switch(
                        checked = band.enabled,
                        onCheckedChange = { onChange(band.copy(enabled = it)) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterType.entries.forEach { type ->
                        FilterChip(
                            selected = band.type == type,
                            onClick = {
                                val adjusted = when (type) {
                                    FilterType.PEAK -> band.copy(type = type)
                                    else -> band.copy(
                                        type = type,
                                        gainDb = band.gainDb.coerceIn(-6.0, 6.0),
                                        q = band.q.coerceIn(0.7, 1.0),
                                    )
                                }
                                onChange(adjusted)
                            },
                            label = { Text(type.label) },
                        )
                    }
                }
                val logMin = ln(20.0)
                val logMax = ln(20000.0)
                Text("Frekuensi: ${band.freqHz} Hz")
                Slider(
                    value = ln(band.freqHz.toDouble()).toFloat(),
                    onValueChange = {
                        val hz = (exp(it.toDouble()) / 2).roundToInt().coerceIn(10, 10000) * 2
                        onChange(band.copy(freqHz = hz))
                    },
                    valueRange = logMin.toFloat()..logMax.toFloat(),
                )
                val gainRange = if (band.type == FilterType.PEAK) -12f..12f else -6f..6f
                Text("Gain: ${"%.1f".format(band.gainDb)} dB")
                Slider(
                    value = band.gainDb.toFloat(),
                    onValueChange = {
                        val g = (it * 10).roundToInt() / 10.0
                        // Geser gain = band mau dipakai. Tanpa ini band mati
                        // (gain awal 0 dari DAC) terkirim tetap 0 dB.
                        onChange(band.copy(gainDb = g, enabled = band.enabled || g != 0.0))
                    },
                    valueRange = gainRange,
                )
                val qRange = if (band.type == FilterType.PEAK) 0.2f..10f else 0.7f..1.0f
                Text("Q: ${"%.2f".format(band.q)}")
                Slider(
                    value = band.q.toFloat().coerceIn(qRange.start, qRange.endInclusive),
                    onValueChange = {
                        val q = (it * 100).roundToInt() / 100.0
                        onChange(band.copy(q = q))
                    },
                    valueRange = qRange,
                )
                KtProtocol.validate(band)?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

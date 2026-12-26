package com.nb6rules.obraessentials.farlink

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nb6rules.obraessentials.*
import java.util.*

/** FarDriver protocol: same frames, CRC and register map as the iPhone FarLink tab. */
object FD {
    val SERVICE: UUID = UUID.fromString("0000FFE0-0000-1000-8000-00805F9B34FB")
    val CHAR: UUID = UUID.fromString("0000FFEC-0000-1000-8000-00805F9B34FB")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    val flashReadAddr = intArrayOf(
        0xE2, 0xE8, 0xEE, 0x00, 0x06, 0x0C, 0x12, 0xE2, 0xE8, 0xEE, 0x18, 0x1E, 0x24, 0x2A,
        0xE2, 0xE8, 0xEE, 0x30, 0x5D, 0x63, 0x69, 0xE2, 0xE8, 0xEE, 0x7C, 0x82, 0x88, 0x8E,
        0xE2, 0xE8, 0xEE, 0x94, 0x9A, 0xA0, 0xA6, 0xE2, 0xE8, 0xEE, 0xAC, 0xB2, 0xB8, 0xBE,
        0xE2, 0xE8, 0xEE, 0xC4, 0xCA, 0xD0, 0xE2, 0xE8, 0xEE, 0xD6, 0xDC, 0xF4, 0xFA,
    )

    fun crc16(b: IntArray, n: Int = b.size): Int {
        var crc = 0x7F3C
        for (i in 0 until n) { crc = crc xor b[i]; repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 } }
        return crc
    }

    fun writeRegister(addr: Int, value: Int): ByteArray {
        val p = intArrayOf(0xAA, 0xC6, addr, addr, value and 0xFF, (value shr 8) and 0xFF)
        val c = crc16(p)
        return (p + intArrayOf(c and 0xFF, c shr 8)).map { it.toByte() }.toByteArray()
    }

    fun legacy(cmd: Int, sub: Int, v1: Int, v2: Int): ByteArray {
        val p = intArrayOf(0xAA, cmd, cmd.inv() and 0xFF, sub, v1, v2)
        val sum = p.sum() and 0xFF
        return (p + intArrayOf(sum, sum.inv() and 0xFF)).map { it.toByte() }.toByteArray()
    }

    val openSession = legacy(0x13, 0x07, 0x01, 0xF1)
    val keepAlive = legacy(0x13, 0x07, 0x5F, 0x5F)
    val startGathering = writeRegister(0xA0, 0x88 or (0x06 shl 8))
}

class FrameParser {
    private val buf = ArrayList<Int>()
    /** Returns (address, six words) per valid status frame. */
    fun feed(data: ByteArray): List<Pair<Int, IntArray>> {
        data.forEach { buf += it.toInt() and 0xFF }
        val out = ArrayList<Pair<Int, IntArray>>()
        var i = 0
        while (buf.size - i >= 16) {
            if (buf[i] != 0xAA) { i++; continue }
            val f = IntArray(16) { buf[i + it] }
            val id = f[1] and 0x3F
            val crc = FD.crc16(f, 14)
            if (f[1] shr 6 == 2 && id < FD.flashReadAddr.size && f[14] == (crc and 0xFF) && f[15] == (crc shr 8)) {
                out += FD.flashReadAddr[id] to IntArray(6) { f[2 + it * 2] or (f[3 + it * 2] shl 8) }
                i += 16
            } else i++
        }
        repeat(i) { buf.removeAt(0) }
        return out
    }
}

@SuppressLint("MissingPermission")
object FarLinkBle {
    val devices = mutableStateListOf<BluetoothDevice>()
    val status = mutableStateOf("Not connected")
    val words = mutableStateListOf<Int>().apply { repeat(256) { add(0) } }
    val seen = mutableStateListOf<Boolean>().apply { repeat(256) { add(false) } }
    val log = mutableStateListOf<String>()
    val connected = mutableStateOf(false)
    val pending = mutableStateMapOf<Int, PendingWrite>()
    private var gatt: BluetoothGatt? = null
    private var ch: BluetoothGattCharacteristic? = null
    private val parser = FrameParser()
    private val main = Handler(Looper.getMainLooper())
    private val keep = object : Runnable { override fun run() { send(FD.keepAlive); main.postDelayed(this, 2000) } }

    private val scan = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) { main.post { if (devices.none { it.address == r.device.address } && r.device.name != null) devices += r.device } }
    }

    fun scan(ctx: Context) {
        devices.clear()
        val s = ctx.getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner ?: return run { status.value = "Bluetooth is off" }
        s.startScan(scan); status.value = "Scanning…"
        main.postDelayed({ s.stopScan(scan); if (status.value == "Scanning…") status.value = "Pick a controller" }, 8000)
    }

    fun connect(ctx: Context, d: BluetoothDevice) {
        disconnect()
        for (i in 0 until 256) { words[i] = 0; seen[i] = false }
        pending.clear()
        status.value = "Connecting to ${d.name}…"
        gatt = d.connectGatt(ctx, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, s: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
                else main.post { status.value = "Disconnected"; connected.value = false; main.removeCallbacks(keep) }
            }
            override fun onServicesDiscovered(g: BluetoothGatt, s: Int) {
                val c = g.getService(FD.SERVICE)?.getCharacteristic(FD.CHAR)
                if (c == null) { main.post { status.value = "Not a FarDriver (no FFE0/FFEC)" }; return }
                ch = c
                g.setCharacteristicNotification(c, true)
                c.getDescriptor(FD.CCCD)?.let { desc ->
                    if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    else { @Suppress("DEPRECATION") run { desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(desc) } }
                }
                main.postDelayed({ send(FD.openSession); send(FD.startGathering); main.post(keep) }, 400)
                main.post { status.value = "Connected · ${d.name}"; connected.value = true }
            }
            @Deprecated("API < 33")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION") handle(c.value)
            }
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) = handle(v)
        })
    }

    private fun handle(v: ByteArray) {
        val frames = parser.feed(v)
        main.post {
            for ((addr, w) in frames) w.forEachIndexed { i, x ->
                val a = addr + i
                if (a < 256) {
                    words[a] = x; seen[a] = true
                    // Frames already in flight when the write went out still hold the old value.
                    pending[a]?.let { p ->
                        if (p.state == WriteState.WAITING && SystemClock.elapsedRealtime() - p.sentAt > 150)
                            pending[a] = p.copy(state = if (x == p.value) WriteState.VERIFIED else WriteState.MISMATCH, got = x)
                    }
                }
            }
        }
    }

    fun send(b: ByteArray) {
        val g = gatt ?: return; val c = ch ?: return
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, b, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        else { @Suppress("DEPRECATION") run { c.value = b; c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; g.writeCharacteristic(c) } }
        main.post { log.add(0, "→ " + b.joinToString(" ") { "%02X".format(it) }); if (log.size > 100) log.removeAt(log.lastIndex) }
    }

    fun disconnect() { main.removeCallbacks(keep); gatt?.close(); gatt = null; ch = null; connected.value = false; status.value = "Not connected" }

    /** True only once the controller has reported that the motor is neither turning nor moving. */
    val motorStopped get() = seen[0xE5] && seen[0xE2] && rpm == 0 && words[0xE2] and 0x20 == 0

    /** Writes one setting register. Returns why it was refused, or null once sent. */
    fun write(addr: Int, value: Int): String? {
        if (!connected.value) return "Not connected."
        if (!motorStopped) return "Stop the motor before changing settings."
        if (addr >= 0xD6) return "Registers 0xD6 and above are live status, not settings."
        val p = PendingWrite(value, SystemClock.elapsedRealtime(), WriteState.WAITING)
        pending[addr] = p
        send(FD.writeRegister(addr, value))
        main.postDelayed({
            pending[addr]?.let { if (it.sentAt == p.sentAt && it.state == WriteState.WAITING) pending[addr] = it.copy(state = WriteState.TIMED_OUT) }
        }, 5000)
        return null
    }

    fun resetController(): String? {
        if (!connected.value) return "Not connected."
        if (!motorStopped) return "Stop the motor first."
        send(FD.writeRegister(0xA0, 0x88 or (0x05 shl 8)))
        return null
    }

    // Decoding as in the iOS Telemetry
    private fun i16(a: Int) = words[a].toShort().toInt()
    private fun lo(a: Int) = words[a] and 0xFF
    val voltage get() = i16(0xE8) / 10.0
    val current get() = i16(0xEA) / 4.0
    val rpm get() = i16(0xE5)
    val gear get() = ((lo(0xE2) shr 2) and 3) + 1
    val mosTemp get() = i16(0xDB)
    val motorTemp get() = i16(0xF4)
    val speedKmh: Double? get() {
        if (!seen[0xD2] || !seen[0xD4] || words[0xD4] == 0) return null
        return rpm * 0.00376991136 * ((words[0xD2] shr 8) * 1270.0 + (words[0xD3] shr 8) * lo(0xD2)) / words[0xD4]
    }
}

@SuppressLint("MissingPermission")
@Composable
fun FarLinkScreen() {
    val ctx = LocalContext.current
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { FarLinkBle.scan(ctx) }
    var page by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("FarLink", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Card {
            Text(FarLinkBle.status.value)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton("Scan") {
                    perms.launch(if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
                }
                OutlinedButton({ FarLinkBle.disconnect() }) { Text("Disconnect") }
            }
            FarLinkBle.devices.forEach { d -> TextButton({ FarLinkBle.connect(ctx, d) }) { Text("${d.name}  ${d.address}") } }
        }
        TabRow(page, containerColor = Theme.bg) {
            listOf("Dash", "Tune", "Registers", "Log").forEachIndexed { i, t -> Tab(page == i, { page = i }, text = { Text(t) }) }
        }
        when (page) {
            0 -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val b = FarLinkBle
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("Speed", b.speedKmh?.let { "%.1f".format(it) } ?: "${b.rpm}", if (b.speedKmh != null) "km/h" else "rpm", Modifier.weight(1f))
                    StatTile("Power", "%.0f".format(b.voltage * b.current), "W", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("Battery", "%.1f".format(b.voltage), "V", Modifier.weight(1f))
                    StatTile("Current", "%.1f".format(b.current), "A", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("MOSFET", "${b.mosTemp}", "°C", Modifier.weight(1f))
                    StatTile("Motor", "${b.motorTemp}", "°C", Modifier.weight(1f))
                    StatTile("Gear", "${b.gear}", "", Modifier.weight(1f))
                }
            }
            1 -> TuneView()
            2 -> {
                var addr by remember { mutableStateOf("") }; var value by remember { mutableStateOf("") }
                var refused by remember { mutableStateOf<String?>(null) }
                refused?.let { Text(it, color = Color(0xFFFF5252)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(addr, { addr = it }, label = { Text("Addr (hex)") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(value, { value = it }, label = { Text("Value (dec)") }, modifier = Modifier.weight(1f))
                    AccentButton("Write") {
                        val a = addr.toIntOrNull(16); val v = value.toIntOrNull()
                        if (a != null && v != null && a in 0..255 && v in 0..65535) refused = FarLinkBle.write(a, v)
                    }
                }
                LazyColumn { items((0 until 256).filter { FarLinkBle.seen[it] }) { a ->
                    Text("0x%02X   %5d   0x%04X".format(a, FarLinkBle.words[a], FarLinkBle.words[a]), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                } }
            }
            else -> LazyColumn { items(FarLinkBle.log) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color.Gray) } }
        }
    }
}

package urc.core.net

import urc.core.ir.IrSignal
import urc.core.sys.*
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.PI
import kotlin.math.roundToInt

/** Where the sticks stand, each from -1 to 1. [x] right, [y] forward, [turn] clockwise, [lift] up. */
data class Motion(val x: Float = 0f, val y: Float = 0f, val turn: Float = 0f, val lift: Float = 0f) {
    val isRest get() = this == REST
    companion object { val REST = Motion() }
}

/** Something that drives or flies. The app calls [drive] again and again; letting go of a stick sends [Motion.REST]. */
interface Vehicle : AutoCloseable {
    fun connect()
    fun drive(m: Motion)
    fun act(a: Act) {}
    /** Percent, when it tells. */
    val battery: Int? get() = null
    override fun close() {}
}

enum class Act { TAKE_OFF, LAND, LIGHT, HORN }

/** The sticks to draw. */
enum class Sticks {
    /** One stick: forward, back, left, right. */
    CAR,
    /** Left: up, down, turn. Right: forward, back, sideways. */
    DRONE,
    /** Left: rotor speed, stays where it is put. Right: forward, back, turn. */
    HELICOPTER,
}

/** What a vehicle may use to reach it. */
class Reach(val cfg: DeviceConfig, val ir: () -> IrSender?, val ble: Ble?)

/** Every kind of vehicle the app can steer. [id] is stored with saved devices, so it must not change. */
enum class Toy(val id: String, val title: String, val way: Way, val sticks: Sticks, val acts: List<Act>, val open: (Reach) -> Vehicle) {
    TELLO("tello", "DJI / Ryze Tello", Way.WIFI, Sticks.DRONE, listOf(Act.TAKE_OFF, Act.LAND), { Tello(it.cfg) }),
    SYMA_A("syma-a", "Syma S107 / S105 (A)", Way.IR, Sticks.HELICOPTER, emptyList(), { Syma(it.ir, 0) }),
    SYMA_B("syma-b", "Syma S107 / S105 (B)", Way.IR, Sticks.HELICOPTER, emptyList(), { Syma(it.ir, 1) }),
    LEGO_IR("lego-ir", "LEGO Power Functions", Way.IR, Sticks.CAR, emptyList(), { LegoIr(it.ir, it.cfg.port) }),
    LEGO_HUB("lego-hub", "LEGO Powered Up / Technic / Boost", Way.BLE, Sticks.CAR, listOf(Act.LIGHT), { LegoHub(it.ble!!, it.cfg.host) }),
    SPHERO("sphero", "Sphero Mini / BOLT / BB-9E", Way.BLE, Sticks.CAR, listOf(Act.LIGHT), { Sphero(it.ble!!, it.cfg.host, it.cfg["name"].orEmpty()) }),
    SERIAL("ble-serial", "Arduino / ESP32 (Bluetooth)", Way.BLE, Sticks.CAR, listOf(Act.LIGHT, Act.HORN), { SerialCar(it.ble!!, it.cfg.host) });

    enum class Way { WIFI, IR, BLE }
    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
}

private fun percent(v: Float) = (v.coerceIn(-1f, 1f) * 100).roundToInt()

/** Tello drones: the maker's published text commands over the drone's own Wi-Fi. */
class Tello(private val cfg: DeviceConfig) : Vehicle {
    private val ip = Lan.check(cfg.host)
    private val lock = Lock()
    private var s: Datagram? = null
    @Volatile override var battery: Int? = null; private set

    /** Returns the drone's answer. While it answers, other commands wait. */
    private fun ask(c: String, ms: Int): String? = lock.with {
        val s = s ?: throw RemoteException(Problem.UNREACHABLE)
        while (s.receive(1) != null) { /* late answers to older commands */ }
        s.send(c.encodeToByteArray(), ip, cfg.port)
        val end = Sys.now() + ms
        while (true) {
            val left = (end - Sys.now()).toInt()
            if (left <= 0) return@with null
            val p = s.receive(left) ?: return@with null
            if (p.host == ip) return@with p.data.decodeToString().trim()
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    override fun connect() = io {
        if (s == null) s = Sys.datagram()
        if ((1..3).none { ask("command", 1500).equals("ok", true) }) { close(); throw RemoteException(Problem.UNREACHABLE, "no answer") }
        battery = ask("battery?", 1500)?.toIntOrNull()
    }

    override fun drive(m: Motion) = io {
        val c = "rc ${percent(m.x)} ${percent(m.y)} ${percent(m.lift)} ${percent(m.turn)}" // this one is never answered
        lock.with { (s ?: throw RemoteException(Problem.UNREACHABLE)).send(c.encodeToByteArray(), ip, cfg.port) }
    }

    override fun act(a: Act) = io {
        val c = when (a) { Act.TAKE_OFF -> "takeoff"; Act.LAND -> "land"; else -> return }
        val r = ask(c, 10_000)
        if (r != null && !r.startsWith("ok", true)) throw RemoteException(Problem.REFUSED, r.take(60))
        battery = ask("battery?", 1500)?.toIntOrNull() ?: battery
    }

    override fun close() { s?.close(); s = null }

    companion object { const val HOST = "192.168.10.1"; const val PORT = 8889 }
}

/** Syma S107G, S105G and the many small three-channel infrared helicopters that copy them. */
class Syma(private val ir: () -> IrSender?, private val channel: Int) : Vehicle {
    override fun connect() { ir() ?: throw RemoteException(Problem.UNSUPPORTED, "no infrared sender") }
    override fun drive(m: Motion) { (ir() ?: throw RemoteException(Problem.UNSUPPORTED)).send(signal(m, channel)) }

    companion object {
        /** Four bytes, highest bit first: turn, forward, rotor (its top bit is the channel), trim. */
        internal fun signal(m: Motion, channel: Int): IrSignal {
            fun around(v: Float) = (63.5f + v.coerceIn(-1f, 1f) * 63.5f).toInt().coerceIn(0, 127)
            val b = intArrayOf(around(m.turn), around(m.y), (m.lift.coerceIn(0f, 1f) * 127).toInt() or (channel shl 7), 63)
            val p = ArrayList<Int>(70); p += 2000; p += 2000
            for (x in b) for (i in 7 downTo 0) { p += 300; p += if (x shr i and 1 == 1) 700 else 300 }
            p += 300
            // The remotes leave a gap of its own length for each channel, so that two helicopters can fly together.
            p += (if (channel == 0) 120_000 else 180_000) - p.sum()
            return IrSignal.raw(38_000, p)
        }
    }
}

/** LEGO Power Functions receivers, after LEGO's own published description: both motors in one message ("combo PWM"). */
class LegoIr(private val ir: () -> IrSender?, private val channel: Int) : Vehicle {
    override fun connect() { ir() ?: throw RemoteException(Problem.UNSUPPORTED, "no infrared sender") }
    override fun drive(m: Motion) {
        val s = ir() ?: throw RemoteException(Problem.UNSUPPORTED)
        s.send(signal(step(m.y + m.x), step(m.y - m.x), channel.coerceIn(1, 4)))
    }

    companion object {
        /** 0 lets the motor run out, 1–7 forward, 9–15 backward from fast to slow. */
        internal fun step(v: Float): Int { val n = (abs(v.coerceIn(-1f, 1f)) * 7).roundToInt(); return if (n == 0) 0 else if (v > 0) n else 16 - n }

        internal fun signal(a: Int, b: Int, channel: Int): IrSignal {
            val first = 4 or (channel - 1)
            val word = (first shl 12) or (b shl 8) or (a shl 4) or (0xF xor first xor b xor a)
            val p = ArrayList<Int>()
            // Every message is sent several times, spaced by channel, because receivers may miss one.
            repeat(2) {
                val from = p.sum()
                p += 158; p += 1026
                for (i in 15 downTo 0) { p += 158; p += if (word shr i and 1 == 1) 553 else 263 }
                p += 158; p += 80_000 - (p.sum() - from)
            }
            return IrSignal.raw(38_000, p)
        }
    }
}

// ---------------------------------------------------------------- Bluetooth Low Energy

class BleFound(val id: String, val name: String, val services: List<String>)

/** Bluetooth Low Energy as the phone offers it. Ids of services and characteristics are full, lower-case UUIDs. */
interface Ble {
    /** Null when Bluetooth may be used; otherwise what is missing. The system asks the person itself. */
    fun scan(ms: Int, on: (BleFound) -> Unit)
    fun connect(id: String): BleLink
}

interface BleLink : AutoCloseable {
    /** Characteristics the device has. */
    val characteristics: Set<String>
    /** [sure] waits for the device to confirm. */
    fun write(characteristic: String, data: ByteArray, sure: Boolean = false)
    val isOpen: Boolean
}

object BleIds {
    fun short(s: String) = "0000$s-0000-1000-8000-00805f9b34fb"
    const val LEGO = "00001623-1212-efde-1623-785feabcd123"
    const val LEGO_DATA = "00001624-1212-efde-1623-785feabcd123"
    const val SPHERO_DATA = "00010002-574f-4f20-5370-6865726f2121"
    const val SPHERO_UNLOCK = "00020005-574f-4f20-5370-6865726f2121"
    const val NORDIC = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
    const val NORDIC_WRITE = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    val HM10 = short("ffe0")
    val HM10_DATA = short("ffe1")

    /** Which toy an advertisement belongs to. */
    fun toy(f: BleFound): Toy? = when {
        LEGO in f.services -> Toy.LEGO_HUB
        listOf("SM-", "SB-", "GB-").any { f.name.startsWith(it) } -> Toy.SPHERO
        HM10 in f.services || NORDIC in f.services || listOf("HMSoft", "BT05", "MLT-BT05", "AT-09", "JDY-").any { f.name.startsWith(it) } -> Toy.SERIAL
        else -> null
    }
}

abstract class BleVehicle(private val ble: Ble, private val id: String) : Vehicle {
    protected var link: BleLink? = null
    protected fun open(): BleLink = link?.takeIf { it.isOpen } ?: throw RemoteException(Problem.UNREACHABLE, "not connected")
    override fun connect() {
        if (link?.isOpen == true) return
        close()
        val l = io { ble.connect(id) }
        link = l
        try { hello(l) } catch (e: Exception) { close(); throw e }
    }
    protected abstract fun hello(l: BleLink)
    override fun close() { link?.let { runCatching { it.close() } }; link = null }
}

/** LEGO hubs with Bluetooth, after the "LEGO Wireless Protocol" LEGO published. Motors on A and B steer like a tank. */
class LegoHub(ble: Ble, id: String) : BleVehicle(ble, id) {
    private var color = 0
    private var last: Pair<Int, Int>? = null
    override fun hello(l: BleLink) { if (BleIds.LEGO_DATA !in l.characteristics) throw RemoteException(Problem.UNSUPPORTED); last = null }

    private fun power(port: Int, v: Int) = open().write(BleIds.LEGO_DATA, byteArrayOf(8, 0, 0x81.toByte(), port.toByte(), 0x11, 0x51, 0, v.toByte()))

    override fun drive(m: Motion) = io {
        val a = percent(m.y + m.x); val b = percent(m.y - m.x)
        if (a to b == last && m.isRest) return
        // Models are built with the motors facing each other, so one of them has to turn the other way round.
        power(0, -a); power(1, b); last = a to b
    }

    override fun act(a: Act) { if (a == Act.LIGHT) io { color = color % 9 + 1; open().write(BleIds.LEGO_DATA, byteArrayOf(8, 0, 0x81.toByte(), 0x32, 0x11, 0x51, 0, color.toByte())) } }
    override fun close() { runCatching { if (link?.isOpen == true) { power(0, 0); power(1, 0) } }; super.close() }
}

/** Sphero robots of the second generation. Message format as in github.com/artificial-intelligence-class/spherov2.py (MIT licence). */
class Sphero(ble: Ble, id: String, name: String) : BleVehicle(ble, id) {
    private var count = 0
    private var heading = 0
    private var resting = true
    private val bolt = name.startsWith("SB-")
    private val bb9e = name.startsWith("GB-")
    private var lights = 0

    override fun hello(l: BleLink) {
        if (BleIds.SPHERO_DATA !in l.characteristics) throw RemoteException(Problem.UNSUPPORTED)
        if (BleIds.SPHERO_UNLOCK in l.characteristics) l.write(BleIds.SPHERO_UNLOCK, "usetheforce...band".encodeToByteArray(), true)
        l.write(BleIds.SPHERO_DATA, packet(0x13, 0x0D, count++, null), true) // wake up
        Sys.sleep(300)
    }

    /** The stick shows where to go, seen from where the robot faced when it was switched on. */
    override fun drive(m: Motion) = io {
        val far = hypot(m.x, m.y).coerceAtMost(1f)
        val rest = far < 0.05f
        if (rest && resting) return
        if (!rest) heading = ((atan2(m.x, m.y) * 180 / PI).roundToInt() + 360) % 360
        resting = rest
        open().write(BleIds.SPHERO_DATA, packet(0x16, 0x07, count++, if (bolt) 2 else null, if (rest) 0 else (far * 200).roundToInt(), heading shr 8, heading and 255, 0))
    }

    override fun act(a: Act) {
        if (a != Act.LIGHT) return
        val c = COLORS[lights++ % COLORS.size]
        val (r, g, b) = Triple(c shr 16, c shr 8 and 255, c and 255)
        // "Set lights" with a mask that says which ones: front and back on a BOLT, the body on the others.
        io { open().write(BleIds.SPHERO_DATA, if (bolt) packet(0x1A, 0x1C, count++, 1, 0x3F, r, g, b, r, g, b)
            else packet(0x1A, 0x0E, count++, null, 0, if (bb9e) 0x07 else 0x0E, r, g, b)) }
    }
    override fun close() { runCatching { if (link?.isOpen == true && !resting) drive(Motion.REST) }; super.close() }

    companion object {
        private val COLORS = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF, 0x000000)

        internal fun packet(device: Int, command: Int, number: Int, target: Int?, vararg data: Int): ByteArray {
            val b = Bytes()
            if (target == null) b.write(0x0A) else b.write(0x3A).write(target).write(1)
            b.write(device).write(command).write(number % 255)
            for (x in data) b.write(x)
            val d = b.done()
            val sum = 0xFF - (d.sumOf { it.toInt() and 255 } and 0xFF)
            val o = Bytes().write(0x8D)
            for (x in d + sum.toByte()) when (x.toInt() and 255) {
                0xAB -> o.write(0xAB).write(0x23)
                0x8D -> o.write(0xAB).write(0x05)
                0xD8 -> o.write(0xAB).write(0x50)
                else -> o.write(x.toInt())
            }
            return o.write(0xD8).done()
        }
    }
}

/** Home-made cars with a Bluetooth serial module. One letter per direction, as the usual Arduino car sketches expect. */
class SerialCar(ble: Ble, id: String) : BleVehicle(ble, id) {
    private var to = ""
    private var last = ' '
    private var speed = ' '
    private var light = false
    override fun hello(l: BleLink) {
        to = listOf(BleIds.HM10_DATA, BleIds.NORDIC_WRITE).firstOrNull { it in l.characteristics } ?: throw RemoteException(Problem.UNSUPPORTED)
        last = ' '; speed = ' '
    }
    private fun say(c: Char) = open().write(to, byteArrayOf(c.code.toByte()))

    override fun drive(m: Motion) = io {
        val c = letter(m)
        if (c == 'S' && last == 'S') return
        val far = maxOf(abs(m.x), abs(m.y))
        val v = if (far > 0.95f) 'q' else '0' + (far * 10).toInt().coerceAtMost(9)
        if (c != 'S' && v != speed) { say(v); speed = v }
        say(c); last = c
    }

    override fun act(a: Act) = io { when (a) { Act.LIGHT -> { light = !light; say(if (light) 'W' else 'w') }; Act.HORN -> { say('V'); Sys.sleep(300); say('v') }; else -> {} } }
    override fun close() { runCatching { if (link?.isOpen == true) say('S') }; super.close() }

    companion object {
        /** F forward, B back, L and R on the spot, G I H J the corners, S stop. */
        internal fun letter(m: Motion): Char {
            val x = if (m.x > 0.35f) 1 else if (m.x < -0.35f) -1 else 0
            val y = if (m.y > 0.35f) 1 else if (m.y < -0.35f) -1 else 0
            return when { y > 0 -> "GFI"[x + 1]; y < 0 -> "HBJ"[x + 1]; else -> "LSR"[x + 1] }
        }
    }
}

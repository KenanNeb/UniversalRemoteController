package urc.core.net

import urc.core.ir.IrSignal
import urc.core.sys.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** Bytes to and from an adapter plugged into the phone. */
interface Pipe {
    fun write(b: ByteArray)
    /** Whatever arrived, or null when nothing did within [ms]. */
    fun read(ms: Int): ByteArray?
}

/** An adapter with a receiver, which can copy the button of another remote. */
interface IrLearner {
    /** Waits up to [ms] for a button; null when none came or [stop] says so. */
    fun learn(ms: Int, stop: () -> Boolean): IrSignal?
}

/** Which adapters the app knows by their USB numbers. */
object UsbIr {
    enum class Family(val title: String) { ELKSMART("ElkSmart / Ocrustar"), TIQIAA("Tiqiaa / ZaZa") }

    fun family(vendor: Int, product: Int): Family? = when {
        // The maker uses many product numbers for the same adapter, so the vendor number decides.
        vendor == 0x045C -> Family.ELKSMART
        (vendor == 0x10C4 || vendor == 0x045E) && product == 0x8468 -> Family.TIQIAA
        else -> null
    }

    fun open(vendor: Int, product: Int, pipe: Pipe): IrSender = when (family(vendor, product)) {
        Family.ELKSMART -> ElkSmart(pipe, product)
        Family.TIQIAA -> Tiqiaa(pipe)
        null -> throw RemoteException(Problem.UNSUPPORTED)
    }
}

/**
 * ElkSmart plug-in adapters (EKX4S, EKX5S …, app "Ocrustar"). How they talk was described by others:
 * github.com/deadboy18/Ocrustar-USB-IR for USB, github.com/ariemeir/infrared-reverse-engineering-iphone-remote-app
 * for the iPhone. [usb] is false on an iPhone, where the system cuts the message into packets itself.
 */
class ElkSmart(private val pipe: Pipe, private val product: Int = 0, private val usb: Boolean = true) : IrSender, IrLearner {
    private val lock = Lock()
    private var packed: Boolean? = null

    private fun four(v: Int) = ByteArray(4) { v.toByte() }
    private fun ByteArray.starts(v: Int) = size >= 4 && (0..3).all { u8(it) == v }
    private fun flush() { while (pipe.read(5) != null) { /* old answers */ } }

    /** One old model wants its data packed once more; the adapter says who it is. */
    private fun hello(): Boolean {
        packed?.let { return it }
        var kind = if (product == 0x02AA) product else 0
        if (usb) {
            flush()
            for (attempt in 1..3) {
                pipe.write(four(0xFC))
                val end = Sys.now() + 450
                var got = ByteArray(0)
                while (Sys.now() < end && got.size < 6) got += pipe.read(100) ?: continue
                if (got.starts(0xFC) && got.size >= 6) { kind = got.be16(4); pipe.write(four(0xFA)); Sys.sleep(50); flush(); break }
            }
        }
        return (kind == 0x02AA).also { packed = it }
    }

    override fun send(s: IrSignal) = lock.with {
        val pack = hello()
        for (part in parts(s)) {
            flush()
            val m = message(part, pack)
            if (usb) for (c in chunks(m)) { pipe.write(c); Sys.sleep(2) } else pipe.write(m)
            // It answers when the light has gone out. Sending earlier would cut the signal off.
            val end = Sys.now() + part.durationUs / 1000 + 700
            while (Sys.now() < end) if (pipe.read(50)?.starts(0xFF) == true) break
        }
    }

    override fun learn(ms: Int, stop: () -> Boolean): IrSignal? = lock.with {
        hello(); flush()
        val end = Sys.now() + ms
        var found: IrSignal? = null
        try {
            while (found == null && Sys.now() < end && !stop()) {
                pipe.write(four(0xFE))
                val b = Bytes()
                while (Sys.now() < end && !stop()) {
                    b.write(pipe.read(100) ?: continue)
                    val all = b.done()
                    val at = (0..all.size - 6).firstOrNull { i -> (0..3).all { all.u8(i + it) == 0xFE } } ?: continue
                    val n = all.be16(at + 4)
                    if (all.size - at - 6 < n) continue
                    found = decode(all.copyOfRange(at + 6, at + 6 + n))
                    break // null was only stray light; listen again
                }
            }
        } finally { runCatching { pipe.write(four(0xFD)); Sys.sleep(30); flush() } }
        found
    }

    companion object {
        const val APPLE_PROTOCOL = "com.OCRUSTAR.protocol"

        /** The adapter takes less than a second at a time, so longer signals are cut in one of their pauses. */
        internal fun parts(s: IrSignal): List<IrSignal> {
            val out = ArrayList<IrSignal>()
            var from = 0; var sum = 0L; var pause = -1; var i = 0
            while (i < s.pattern.size) {
                sum += s.pattern[i]
                if (sum > 950_000 && pause > from) {
                    out += IrSignal(s.frequency, s.pattern.copyOfRange(from, pause))
                    from = pause; i = pause; sum = 0; pause = -1
                    continue
                }
                if (i % 2 == 1 && s.pattern[i] >= 8000) pause = i + 1
                i++
            }
            out += IrSignal(s.frequency, s.pattern.copyOfRange(from, s.pattern.size))
            return out
        }

        /** Bits in reverse order, then turned over. */
        internal fun mangle(v: Int): Int {
            var r = 0
            for (i in 0 until 8) if (v shr i and 1 == 1) r = r or (0x80 shr i)
            return r.inv() and 0xFF
        }

        /** Short times in steps of 16 µs, long ones as they are in groups of 7 bits. A byte FF would mean something else. */
        private fun Bytes.time(us: Int) {
            if (us <= 2032) { write(((us + 8) / 16).coerceIn(2, 127)); return }
            var t = us
            while (generateSequence(t) { it ushr 7 }.takeWhile { it > 0x7F }.any { it and 0x7F == 0x7F }) t--
            while (t > 0x7F) { write(t and 0x7F or 0x80); t = t ushr 7 }
            write(t)
        }

        internal fun compress(p: IntArray): ByteArray {
            val pairs = p.toList().chunked(2).map { it[0] to it[1] }
            val often = pairs.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(2).map { it.key }
            // The two most frequent pairs become 0 and 1; 0 is always the shorter one.
            val (zero, one) = (if (often.size == 1) often + often else often).sortedBy { it.first + it.second }
            val o = Bytes()
            for (x in listOf(one, zero)) { o.time(x.first); o.time(x.second) }
            repeat(3) { o.write(0xFF) }
            for (x in pairs) when (x) { zero -> o.write(0); one -> o.write(1); else -> { o.time(x.first); o.time(x.second) } }
            return o.done()
        }

        private class Node(val weight: Int, val symbol: Int, val a: Node? = null, val b: Node? = null)

        /** A heap whose order for equal weights is that of Java's PriorityQueue. */
        private class Heap {
            private val q = ArrayList<Node>()
            val size get() = q.size
            fun add(x: Node) {
                q += x
                var k = q.lastIndex
                while (k > 0) {
                    val up = (k - 1) / 2
                    if (x.weight >= q[up].weight) break
                    q[k] = q[up]; k = up
                }
                q[k] = x
            }
            fun take(): Node {
                val first = q[0]; val x = q.removeAt(q.lastIndex)
                if (q.isEmpty()) return first
                var k = 0
                while (k < q.size / 2) {
                    var c = 2 * k + 1
                    if (c + 1 < q.size && q[c].weight > q[c + 1].weight) c++
                    if (x.weight <= q[c].weight) break
                    q[k] = q[c]; k = c
                }
                q[k] = x
                return first
            }
        }

        /** Huffman coding for the old model. It rebuilds the tree by itself, so ties have to fall the same way. */
        internal fun pack(d: ByteArray): ByteArray {
            val count = IntArray(256); for (x in d) count[x.toInt() and 255]++
            val q = Heap()
            for (i in 0..255) if (count[i] > 0) q.add(Node(count[i], i))
            while (q.size > 1) { val a = q.take(); val b = q.take(); q.add(Node(a.weight + b.weight, -1, a, b)) }
            val codes = arrayOfNulls<String>(256)
            fun walk(n: Node, s: String) {
                if (n.symbol >= 0) codes[n.symbol] = s.ifEmpty { "0" } else { walk(n.a!!, s + "0"); walk(n.b!!, s + "1") }
            }
            walk(q.take(), "")
            val o = Bytes().be(codes.count { it != null }, 2)
            for (i in 0..255) if (codes[i] != null) o.write(i).be(count[i], 2)
            val bits = buildString { for (x in d) append(codes[x.toInt() and 255]) }
            val pad = (8 - bits.length % 8) % 8
            o.write(pad)
            for (c in (bits + "0".repeat(pad)).chunked(8)) o.write(c.toInt(2))
            return o.done()
        }

        internal fun message(s: IrSignal, pack: Boolean): ByteArray {
            val d = compress(s.pattern).let { if (pack) pack(it) else it }
            val f = s.frequency + 0x7FFFF
            return Bytes().be(-1, 4).write(mangle(f shr 8 and 255)).write(mangle(f shr 16 and 255)).write(mangle(f and 255))
                .write(mangle(d.size shr 8)).write(mangle(d.size and 255)).write(d).done()
        }

        /** Over plain USB: 62 bytes and a check byte; the last, shorter piece goes without one. */
        internal fun chunks(m: ByteArray): List<ByteArray> = (m.indices step 62).map { i ->
            val c = m.copyOfRange(i, minOf(m.size, i + 62))
            if (c.size < 62) c else {
                val sum = c.sumOf { it.toInt() and 255 }
                c + mangle(sum and 0xF0 or (sum shr 8 and 0x0F)).toByte()
            }
        }

        /**
         * What it heard: steps of 16 µs, FF adds 4080 µs to the next one. Room light shows up as flicker of a few µs around
         * the signal, so the first clean stretch counts. Null when there was only flicker.
         */
        internal fun decode(b: ByteArray): IrSignal? {
            val t = ArrayList<Int>(); var more = 0
            for (x in b) { val v = x.toInt() and 255; if (v == 255) more += 4080 else { t += v * 16 + more; more = 0 } }
            var i = 0
            while (i < t.size) { // even places are light
                val end = (i until t.size).firstOrNull { t[it] < 130 } ?: t.size
                if (end - i >= 12 && t[i] < 20_000) return IrSignal.raw(38_000, t.subList(i, end - (end - i + 1) % 2).toList())
                i = (end / 2 + 1) * 2
            }
            return null
        }
    }
}

/**
 * Tiqiaa plug-in adapters (apps "ZaZa Remote" and "Tiqiaa"), after the description in
 * github.com/CapraTheBest/tiqiaa-usb-ir. A new signal must wait for the answer to the last one.
 */
class Tiqiaa(private val pipe: Pipe) : IrSender {
    private val lock = Lock()

    /** Waits for the answer with letter [c]; true when it came. */
    private fun answer(c: Char, ms: Int): Boolean {
        val end = Sys.now() + ms; val b = Bytes()
        while (Sys.now() < end) {
            b.write(pipe.read(50) ?: continue)
            val a = b.done()
            if ((0..a.size - 4).any { a.u8(it) == 0x53 && a.u8(it + 1) == 0x54 && a.u8(it + 3) == c.code }) return true
        }
        return false
    }

    private fun control(id: Int, c: Char) =
        pipe.write(byteArrayOf(2, 9, id.toByte(), 1, 1, 0x53, 0x54, nextNumber().toByte(), c.code.toByte(), 0x45, 0x4E))

    override fun send(s: IrSignal) = lock.with {
        while (pipe.read(5) != null) { /* old answers */ }
        control(1, 'L'); answer('L', 500)
        control(2, 'S')
        if (!answer('S', 500)) throw RemoteException(Problem.UNREACHABLE, "adapter does not answer")
        for (f in frames(s, nextId(), nextNumber())) pipe.write(f)
        answer('O', (s.durationUs / 1000).toInt() + 2000)
        Unit
    }

    companion object {
        // The adapter remembers these numbers while it stays plugged in, so they go on over reconnections.
        private var id = 0
        private var number = 0
        private fun nextId(): Int { id = id % 15 + 1; return id }
        private fun nextNumber(): Int { number = (number + 1) and 255; return number }

        private val CARRIERS = intArrayOf(38000, 37900, 37917, 36000, 40000, 39700, 35750, 36400, 36700, 37000, 37700, 38380,
            38400, 38462, 38740, 39200, 42000, 43600, 44000, 33000, 33500, 34000, 34500, 35000, 40500, 41000, 41500, 42500, 43000, 45000)

        internal fun frames(s: IrSignal, id: Int, number: Int): List<ByteArray> {
            val carrier = CARRIERS.indices.minBy { abs(CARRIERS[it] - s.frequency) }
            val o = Bytes().write(0x53).write(0x54).write(number).write('D'.code).write(carrier)
            s.pattern.forEachIndexed { i, us ->
                val mark = if (i % 2 == 0) 0x80 else 0
                var n = ((us + 8) / 16).coerceAtLeast(1)
                if (n % 127 == 0) n-- // 127 always means "goes on"
                while (n > 127) { o.write(127 or mark); n -= 127 }
                o.write(n or mark)
            }
            val d = o.write(0x45).write(0x4E).done()
            val all = (d.indices step 56).map { d.copyOfRange(it, minOf(d.size, it + 56)) }
            return all.mapIndexed { i, c -> byteArrayOf(2, (c.size + 3).toByte(), id.toByte(), all.size.toByte(), (i + 1).toByte()) + c }
        }
    }
}

/**
 * Adapters that are really a sound plug: two light diodes between the left and right channel. A tone of half the carrier,
 * turned round on one side, makes them flash in turns, together at the full carrier.
 */
object IrSound {
    /** 16-bit stereo samples, left and right in turns. */
    fun samples(s: IrSignal, rate: Int = 48_000): ShortArray {
        val lead = rate / 50 // the amplifier needs a moment to wake up
        val total = (s.durationUs * rate / 1_000_000).toInt()
        val out = ShortArray(2 * (lead + total + lead))
        val step = 2 * PI * (s.frequency / 2) / rate
        var at = 0L; var on = true
        for (us in s.pattern) {
            val from = (at * rate / 1_000_000).toInt(); at += us
            val to = (at * rate / 1_000_000).toInt()
            if (on) for (i in from until to) {
                val v = (sin((i - from + 0.5) * step) * 32767).roundToInt().toShort()
                out[2 * (lead + i)] = v; out[2 * (lead + i) + 1] = (-v).toShort()
            }
            on = !on
        }
        return out
    }
}

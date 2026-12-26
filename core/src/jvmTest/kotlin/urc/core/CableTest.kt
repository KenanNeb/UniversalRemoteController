package urc.core

import urc.core.ir.*
import urc.core.net.*
import urc.core.sys.*
import kotlin.math.abs
import kotlin.test.*

/** The adapters are played from what others recorded; the reading side is written here a second time, on its own. */
class CableTest {
    private val nec = IrProtocol.encode("NEC", 4, 8)!!

    /** Undoes the compression: two pairs, three FF, then 0, 1 or pairs written out. */
    private fun unpackTimes(d: ByteArray): List<Int> {
        var i = 0
        fun time(): Int { val b = d.u8(i++); if (b < 128) return b * 16; var v = b and 127; var s = 7; while (true) { val x = d.u8(i++); v = v or ((x and 127) shl s); s += 7; if (x < 128) return v } }
        val one = time() to time(); val zero = time() to time()
        repeat(3) { assertEquals(0xFF, d.u8(i++)) }
        val out = ArrayList<Int>()
        while (i < d.size) { val p = if (d.u8(i) == 0) { i++; zero } else if (d.u8(i) == 1) { i++; one } else time() to time(); out += p.first; out += p.second }
        return out
    }
    private fun back(v: Int) = (0..7).fold(0) { a, b -> a or (((v.inv() shr b) and 1) shl (7 - b)) }
    private fun payload(m: ByteArray): Pair<Int, ByteArray> {
        assertEquals("ffffffff", m.copyOf(4).hex())
        val f = (back(m.u8(5)) shl 16 or (back(m.u8(4)) shl 8) or back(m.u8(6))) - 0x7FFFF
        assertEquals(m.size - 9, back(m.u8(7)) shl 8 or back(m.u8(8)))
        return f to m.copyOfRange(9, m.size)
    }

    @Test fun `elksmart message equals one that a real adapter sent out`() {
        // Recorded on an iPhone with a real adapter (docs/irdongle_diagnostics.log of ariemeir's project); the appliance reacted.
        val real = ("ff ff ff ff d6 ef 09 ff bd 26 67 26 20 ff ff ff 80 47 e0 22 00 26 1f 26 1f 27 1f 00 00 00 26 1f 01 01 01 01 01 01 01 01 01 27 1f " +
            "26 1f 01 01 27 1f 00 00 26 1f 01 27 67 00 26 1f 01 27 67 01 26 a0 b6 02 80 47 a0 11 26 f0 cc 03").replace(" ", "").unhex()
        val (f, d) = payload(real)
        assertEquals(38_000, f)
        val t = unpackTimes(d)
        assertEquals(listOf(9088, 4448, 608, 512), t.take(4))
        assertEquals(real.hex(), ElkSmart.message(IrSignal.raw(f, t), false).hex())
    }

    @Test fun `every kind of signal survives the way to the adapter`() {
        val all = IrProtocol.names.map { IrProtocol.encode(it, 4, 8)!! } + IrSignal.raw(36_000, listOf(500, 16_383, 2033, 2047, 400, 32_767, 2032, 500))
        for (s in all) for (pack in listOf(false, true)) {
            val (f, d) = payload(ElkSmart.message(s, pack))
            assertEquals(s.frequency, f)
            val t = unpackTimes(if (pack) unpackBits(d) else d)
            assertEquals(s.pattern.size, t.size)
            s.pattern.forEachIndexed { i, us -> assertTrue(abs(us - t[i]) <= maxOf(8, us / 100), "$us came as ${t[i]}") }
        }
    }

    private fun unpackBits(d: ByteArray): ByteArray {
        // Reads the table of weights, builds the tree with Java's own queue and follows the bits.
        class N(val w: Int, val s: Int, val a: N?, val b: N?)
        val q = java.util.PriorityQueue<N> { x, y -> x.w.compareTo(y.w) }
        val n = d.be16(0); var total = 0
        repeat(n) { val at = 2 + 3 * it; val w = d.be16(at + 1); total += w; q.add(N(w, d.u8(at), null, null)) }
        while (q.size > 1) { val a = q.poll(); val b = q.poll(); q.add(N(a.w + b.w, -1, a, b)) }
        val root = q.poll(); val pad = d.u8(2 + 3 * n); val from = 3 + 3 * n
        val out = Bytes(); var at = root
        for (i in 0 until (d.size - from) * 8 - pad) { val bit = d.u8(from + i / 8) shr (7 - i % 8) and 1; at = (if (bit == 0) at.a else at.b)!!; if (at.s >= 0) { out.write(at.s); at = root } }
        assertEquals(total, out.size)
        return out.done()
    }

    private class FakeAdapter(val id: String, val learned: String = "") : Pipe {
        val got = Bytes(); val answers = ArrayDeque<ByteArray>()
        override fun write(b: ByteArray) {
            when (b.hex()) {
                "fcfcfcfc" -> { answers += "fcfc".unhex(); answers += ("fcfc$id").unhex() }
                "fafafafa" -> answers += "fafafafa22010132".unhex()
                "fefefefe" -> { answers += "ffffffff".unhex(); learned.unhex().let { m -> answers += ("fefefefe" + "%04x".format(m.size)).unhex() + m.copyOf(20); answers += m.copyOfRange(20, m.size) } }
                "fdfdfdfd" -> answers += "ffffffff".unhex()
                else -> { got.write(b); if (b.size != 63) answers += "ffffffff".unhex() }
            }
        }
        override fun read(ms: Int): ByteArray? = answers.removeFirstOrNull() ?: run { Thread.sleep(minOf(ms, 5).toLong()); null }
    }

    @Test fun `elksmart over usb is cut and checked`() {
        for ((id, pack) in listOf("7001" to false, "02aa" to true, "1234" to false)) {
            val a = FakeAdapter(id)
            ElkSmart(a, 0x0134).send(nec)
            val all = a.got.done(); val m = Bytes(); var i = 0
            while (i < all.size) {
                val n = minOf(62, all.size - i); m.write(all, i, n)
                if (n == 62) { val sum = (i until i + 62).sumOf { all.u8(it) }; assertEquals((sum and 0xF0) or (sum shr 8), back(all.u8(i + 62))) }
                i += 63
            }
            assertEquals(ElkSmart.message(nec, pack).hex(), m.done().hex())
        }
    }

    @Test fun `a learned button is found between the flicker of room light`() {
        val clean = nec.pattern.dropLast(1)
        fun code(us: Int): String { var v = us; var s = ""; while (v > 4079) { s += "ff"; v -= 4080 }; return s + "%02x".format(v / 16) }
        val a = FakeAdapter("7001", "00010001000300010001" + clean.joinToString("") { code(it) } + "ffff3300010000010100")
        val got = ElkSmart(a).learn(3000) { false }!!
        assertEquals(clean.size + 1, got.pattern.size)
        clean.forEachIndexed { i, us -> assertTrue(abs(us - got.pattern[i]) <= 16) }
        assertNull(ElkSmart.decode(ByteArray(300) { (it % 3).toByte() }))
    }

    @Test fun `long signals are cut in a pause`() {
        val s = IrSignal(38_000, (1..12).flatMap { nec.pattern.toList() }.toIntArray())
        val p = ElkSmart.parts(s)
        assertEquals(s.pattern.toList(), p.flatMap { it.pattern.toList() })
        assertTrue(p.size == 2 && p.all { it.durationUs < 950_000 && it.pattern[0] == 9000 })
    }

    @Test fun `tiqiaa frames`() {
        val f = Tiqiaa.frames(IrSignal.raw(40_000, listOf(9000, 4500, 2032, 560)), 3, 7)
        // 9000/16 = 563 = 4*127+55; 4500/16 = 281 = 2*127+27; 127 may not stand at the end, so 126.
        assertEquals("0214030101" + "5354" + "07" + "44" + "04" + "ffffffffb7" + "7f7f1b" + "fe" + "23" + "454e", f.single().hex())
        val many = Tiqiaa.frames(nec, 1, 1)
        assertTrue(many.size > 1 && many.dropLast(1).all { it.size == 61 && it.u8(1) == 59 } && many.withIndex().all { it.value.u8(3) == many.size && it.value.u8(4) == it.index + 1 })
    }

    @Test fun `sound for the diode plug`() {
        val s = IrSound.samples(nec); val lead = 960
        assertTrue((0 until s.size step 2).all { s[it] + s[it + 1] == 0 })
        fun on(us: Int) = (0 until 6).maxOf { abs(s[2 * (lead + us * 48 / 1000 + it)].toInt()) } > 20_000
        assertTrue(on(4000) && !on(9100 + 2000) && on(13_600))
        // 19 kHz: 38 sign changes in one millisecond.
        val ms = (0 until 384).map { s[2 * (lead + 48 + it)].toInt() >= 0 }
        assertTrue(ms.zipWithNext().count { it.first != it.second } in 302..306)
    }
}

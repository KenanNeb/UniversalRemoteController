package urc.core

import urc.core.ir.*
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.test.*

class IrTest {
    private fun bits(s: IrSignal, from: Int, count: Int, limit: Int): Long {
        var v = 0L
        for (i in 0 until count) v = (v shl 1) or (if (s.pattern[from + 2 * i + 1] > limit) 1L else 0L)
        return v
    }

    @Test fun `well known codes come out as documented`() {
        // The hex notation of the LG and Samsung power keys used all over the internet, most significant bit first.
        assertEquals(0x20DF10EF, bits(IrProtocol.encode("NEC", 0x04, 0x08)!!, 2, 32, 1000))
        assertEquals(0xE0E040BF, bits(IrProtocol.encode("Samsung32", 0x07, 0x02)!!, 2, 32, 1000))
        // Sony TV power 0xA90: pulse width carries the bit, three frames are sent.
        val sony = IrProtocol.encode("SIRC", 1, 0x15)!!
        var v = 0
        for (i in 0 until 12) v = (v shl 1) or (if (sony.pattern[2 + 2 * i] > 900) 1 else 0)
        assertEquals(0xA90, v)
        assertEquals(3 * 26, sony.pattern.size)
        // JVC TV power is 0xC0E8 with address 3.
        assertEquals(0xC0E8, bits(IrProtocol.encode("JVC", 3, 0x17)!!, 2, 16, 1000))
        // Panasonic TV power 0x40040100BCBD.
        assertEquals(0x40040100BCBD, bits(IrProtocol.encode("Kaseikyo", 0x200280, 0x3D0)!!, 2, 48, 900))
    }

    @Test fun `rc5 and rc6 toggle between presses`() {
        for (p in listOf("RC5", "RC6")) {
            val a = IrProtocol.encode(p, 0, 0x0C, false)!!.pattern
            val b = IrProtocol.encode(p, 0, 0x0C, true)!!.pattern
            assertFalse(a.contentEquals(b))
        }
        // Philips RC5 power, 0x300C: known on/off list of the second and later half-bits.
        val p = IrProtocol.encode("RC5", 0, 0x0C)!!.pattern
        assertEquals(889, p[0])
        assertEquals(36_000, IrProtocol.encode("RC5", 0, 0x0C)!!.frequency)
    }

    @Test fun `flipper files are read`() {
        val r = IrFile.parse(
            """
            Filetype: IR signals file
            Version: 1
            #
            name: Power
            type: parsed
            protocol: NEC
            address: 04 00 00 00
            command: 08 00 00 00
            #
            name: Vol+
            type: raw
            frequency: 38000
            duty_cycle: 0.330000
            data: 9000 4500 560 560 560 1690 560
            #
            name: Magic_Mode
            type: parsed
            protocol: NECext
            address: 00 BF 00 00
            command: 0D F2 00 00
            """.trimIndent(),
        )
        assertEquals("NEC:4:8", r.keys[Key.POWER]!!.text)
        assertTrue(r.keys[Key.VOL_UP]!!.isRaw)
        assertEquals("Magic Mode" to IrCode("NECext:BF00:F20D"), r.extras.single())
        assertNotNull(r.extras.single().second.signal())
    }

    @Test fun `rc codes are not mistaken for raw data`() {
        assertNotNull(IrCode("RC5:0:C").signal()); assertNotNull(IrCode("RC6:0:C").signal()); assertNotNull(IrCode("RCA:F:54").signal())
    }

    @Test fun `broadlink packets survive a round trip`() {
        val s = IrProtocol.encode("NEC", 4, 8)!!
        val back = IrSignal.fromBroadlink(s.toBroadlink())!!
        assertEquals(s.pattern.size, back.pattern.size)
        s.pattern.zip(back.pattern).forEach { (a, b) -> assertTrue(abs(a - b) <= 20, "$a $b") }
    }

    private val dir = File(System.getProperty("irdb"))
    private val db = RandomAccessFile(File(dir, "data.bin"), "r").let { f ->
        IrDb(File(dir, "index.json").readText()) { o, n -> ByteArray(n).also { f.seek(o.toLong()); f.readFully(it) } }
    }

    @Test fun `every stored signal can be sent by android`() {
        var buttons = 0; var states = 0
        fun check(s: IrSignal?, where: String) {
            assertNotNull(s, where)
            assertTrue(s.durationUs < 2_000_000, "$where lasts ${s.durationUs}")
            assertTrue(s.frequency in 20_000..60_000, where)
            assertTrue(s.pattern.isNotEmpty() && s.pattern.all { it > 0 }, where)
        }
        for (kind in db.kinds) for (m in db.all(kind)) {
            if (kind == "ac") {
                val ac = db.climate(m)
                check(ac.off, "${m.id} off")
                for (st in ac.states) { check(ac.signal(st), "${m.id} $st"); states++ }
                val n = ac.nearest(AcState("cool", "auto", "", "23"))
                assertNotNull(ac.signal(n), m.id)
            } else {
                val r = db.remote(m)
                assertTrue(r.size > 0, m.id)
                for ((k, c) in r.keys) { check(c.signal(), "${m.id} $k"); buttons++ }
                for ((k, c) in r.extras) { check(c.signal(), "${m.id} $k"); buttons++ }
            }
        }
        println("checked $buttons buttons and $states air conditioner states")
        assertTrue(buttons > 5_000); assertTrue(states > 150_000)
    }

    @Test fun `button names mean the same here and in the build script`() {
        for (kind in db.kinds - "ac") for (m in db.all(kind)) {
            val r = db.remote(m)
            for ((name, _) in r.extras) Key.fromName(name)?.let { assertTrue(it in r.keys, "${m.id}: $name") }
        }
    }

    @Test fun `searching without a brand offers each power code once`() {
        val c = db.candidates("tv", null)
        assertTrue(c.size in 20..200, "${c.size}")
        assertEquals(c.size, c.mapNotNull { db.remote(it).probe()?.second?.text }.distinct().size)
        assertTrue(db.candidates("tv", "Samsung").isNotEmpty())
    }
}

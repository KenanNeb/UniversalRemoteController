package urc.core.ir

/**
 * Encoders for the infrared protocols most remotes use. `address` and `command` follow the notation of
 * Flipper Zero ".ir" files, so codes can be read from such files unchanged.
 */
object IrProtocol {
    val names = setOf(
        "NEC", "NECext", "NEC42", "NEC42ext", "Samsung32", "RC5", "RC5X", "RC6",
        "SIRC", "SIRC15", "SIRC20", "RCA", "Pioneer", "Kaseikyo", "Denon", "Sharp", "JVC",
    )

    /** [toggle] must flip on every new key press for RC5/RC6, otherwise a TV takes the second press as a held key. */
    fun encode(protocol: String, address: Long, command: Long, toggle: Boolean = false): IrSignal? {
        val a = address
        val c = command
        return when (protocol) {
            "NEC" -> nec((a and 0xFF) or (inv(a, 8) shl 8) or ((c and 0xFF) shl 16) or (inv(c, 8) shl 24), 32)
            "NECext" -> nec((a and 0xFFFF) or ((c and 0xFFFF) shl 16), 32)
            "NEC42" -> nec((a and 0x1FFF) or (inv(a, 13) shl 13) or ((c and 0xFF) shl 26) or (inv(c, 8) shl 34), 42)
            "NEC42ext" -> nec((a and 0x3FFFFFF) or ((c and 0xFFFF) shl 26), 42)
            "Samsung32" -> {
                val d = (a and 0xFF) or ((a and 0xFF) shl 8) or ((c and 0xFF) shl 16) or (inv(c, 8) shl 24)
                frame(38_000, 4500, 4500, 550, 550, 550, 1650, d, 32, stop = 550, period = 108_000)
            }
            "RCA" -> {
                val d = (a and 0xF) or ((c and 0xFF) shl 4) or (inv(a, 4) shl 12) or (inv(c, 8) shl 16)
                repeat(frame(38_000, 4000, 4000, 500, 1000, 500, 2000, d, 24, stop = 500, gap = 8000), 2)
            }
            "Pioneer" -> {
                val d = (a and 0xFF) or (inv(a, 8) shl 8) or ((c and 0xFF) shl 16) or (inv(c, 8) shl 24)
                repeat(frame(40_000, 8500, 4225, 500, 500, 500, 1500, d, 32, stop = 500, gap = 26_000), 2)
            }
            "Kaseikyo" -> kaseikyo(a, c)
            "SIRC" -> sirc((c and 0x7F) or ((a and 0x1F) shl 7), 12)
            "SIRC15" -> sirc((c and 0x7F) or ((a and 0xFF) shl 7), 15)
            "SIRC20" -> sirc((c and 0x7F) or ((a and 0x1FFF) shl 7), 20)
            "RC5", "RC5X" -> rc5(a, c, toggle, extended = protocol == "RC5X" || c > 63)
            "RC6" -> rc6(a, c, toggle)
            // Two frames: the plain one and one with the command part inverted, as the receiver expects.
            "Denon", "Sharp" -> {
                val tail = if (protocol == "Denon") 0L else 1L // two last bits: expansion + check
                val first = (a and 0x1F) or ((c and 0xFF) shl 5) or (tail shl 13)
                val second = (a and 0x1F) or (inv(c, 8) shl 5) or ((tail xor 3L) shl 13)
                val f1 = frame(38_000, 0, 0, 275, 775, 275, 1900, first, 15, stop = 275, gap = 43_000)
                val f2 = frame(38_000, 0, 0, 275, 775, 275, 1900, second, 15, stop = 275, gap = 43_000)
                repeat(IrSignal(38_000, f1.pattern + f2.pattern), 2)
            }
            "JVC" -> {
                val d = (a and 0xFF) or ((c and 0xFF) shl 8)
                val body = frame(38_000, 0, 0, 525, 525, 525, 1575, d, 16, stop = 525, period = 46_000).pattern
                IrSignal(38_000, intArrayOf(8400, 4200) + body + body + body)
            }
            else -> null
        }
    }

    private fun inv(v: Long, bits: Int): Long = v.inv() and ((1L shl bits) - 1)

    private fun nec(data: Long, bits: Int) =
        frame(38_000, 9000, 4500, 560, 560, 560, 1690, data, bits, stop = 560, period = 110_000)

    private fun sirc(data: Long, bits: Int) =
        repeat(frame(40_000, 2400, 600, 600, 600, 1200, 600, data, bits, stop = 0, period = 45_000), 3)

    private fun repeat(s: IrSignal, times: Int): IrSignal {
        var p = IntArray(0)
        kotlin.repeat(times) { p += s.pattern }
        return IrSignal(s.frequency, p)
    }

    /** Pulse-distance / pulse-width frame, least significant bit first. */
    private fun frame(
        freq: Int, leadOn: Int, leadOff: Int, zeroOn: Int, zeroOff: Int, oneOn: Int, oneOff: Int,
        data: Long, bits: Int, stop: Int, period: Int = 0, gap: Int = 0,
    ): IrSignal {
        val out = ArrayList<Int>()
        if (leadOn > 0) { out += leadOn; out += leadOff }
        for (i in 0 until bits) {
            if ((data shr i) and 1L == 1L) { out += oneOn; out += oneOff } else { out += zeroOn; out += zeroOff }
        }
        if (stop > 0) out += stop else out.removeAt(out.lastIndex)
        out += if (period > 0) (period - out.sum()).coerceAtLeast(8000) else gap
        return IrSignal.raw(freq, out)
    }

    private fun kaseikyo(address: Long, command: Long): IrSignal {
        val id = (address shr 24) and 3
        val vendor = (address shr 8) and 0xFFFF
        val genre1 = (address shr 4) and 0xF
        val genre2 = address and 0xF
        var parity = (vendor and 0xFF) xor (vendor shr 8)
        parity = (parity and 0xF) xor (parity shr 4)
        val b2 = parity or (genre1 shl 4)
        val b3 = genre2 or ((command and 0xF) shl 4)
        val b4 = (id shl 6) or ((command shr 4) and 0x3F)
        val b5 = b2 xor b3 xor b4
        val data = vendor or (b2 shl 16) or (b3 shl 24) or (b4 shl 32) or (b5 shl 40)
        return frame(37_000, 3456, 1728, 432, 432, 432, 1296, data, 48, stop = 432, period = 130_000)
    }

    /** Joins half-bits of equal level into on/off times. */
    private fun fromLevels(freq: Int, levels: List<Pair<Boolean, Int>>, gap: Int): IrSignal {
        val out = ArrayList<Int>()
        var last: Boolean? = null
        for ((on, us) in levels) {
            if (last == null && !on) continue // a frame cannot start with silence
            if (on == last) out[out.lastIndex] += us else { out += us; last = on }
        }
        if (last == true) out += gap else out[out.lastIndex] += gap
        return IrSignal.raw(freq, out)
    }

    private fun rc5(address: Long, command: Long, toggle: Boolean, extended: Boolean): IrSignal {
        val field = if (extended) 0L else 1L // the second start bit doubles as inverted command bit 6
        val word = (1L shl 13) or (field shl 12) or ((if (toggle) 1L else 0L) shl 11) or
            ((address and 0x1F) shl 6) or (command and 0x3F)
        val levels = ArrayList<Pair<Boolean, Int>>()
        for (i in 13 downTo 0) {
            val one = (word shr i) and 1L == 1L
            levels += (!one) to 889
            levels += one to 889
        }
        return fromLevels(36_000, levels, 88_000)
    }

    private fun rc6(address: Long, command: Long, toggle: Boolean): IrSignal {
        val t = 444
        val levels = arrayListOf(true to 2666, false to 889)
        fun bit(one: Boolean, half: Int = t) { levels += one to half; levels += (!one) to half }
        bit(true)
        repeat(3) { bit(false) }
        bit(toggle, 2 * t)
        for (i in 7 downTo 0) bit((address shr i) and 1L == 1L)
        for (i in 7 downTo 0) bit((command shr i) and 1L == 1L)
        return fromLevels(36_000, levels, 83_000)
    }
}

/** One button's code as stored in the database: either `NEC:4:8` (hex) or `R38000:9000,4500,…`. */
data class IrCode(val text: String) {
    val isRaw get() = text.length > 1 && text[0] == 'R' && text[1].isDigit()

    fun signal(toggle: Boolean = false): IrSignal? = runCatching {
        if (isRaw) {
            val (f, d) = text.drop(1).split(":", limit = 2)
            IrSignal.raw(f.toInt(), d.split(',').map { it.toInt() })
        } else {
            val (p, a, c) = text.split(':')
            IrProtocol.encode(p, a.toLong(16), c.toLong(16), toggle)
        }
    }.getOrNull()
}

package urc.core.ir

import urc.core.sys.Bytes
import kotlin.math.roundToLong

/** A ready-to-send infrared burst: carrier in Hz and alternating on/off times in microseconds, starting with "on". */
class IrSignal(val frequency: Int, pattern: IntArray) {
    // ConsumerIrManager wants on/off pairs, so an odd list gets a closing pause.
    val pattern: IntArray = if (pattern.size % 2 == 0) pattern else pattern + 20_000

    val durationUs: Long get() = pattern.sumOf { it.toLong() }

    /** Broadlink RM packet body (data type 0x26, ticks of 1/32.84 ms). */
    fun toBroadlink(repeat: Int = 0): ByteArray {
        val out = Bytes()
        for (us in pattern) {
            val ticks = (us * 269.0 / 8192.0).roundToLong().coerceIn(1, 0xFFFF)
            if (ticks < 256) out.write(ticks.toInt()) else {
                out.write(0); out.write((ticks shr 8).toInt()); out.write((ticks and 0xFF).toInt())
            }
        }
        val body = out.done()
        return byteArrayOf(0x26, repeat.toByte(), (body.size and 0xFF).toByte(), (body.size shr 8).toByte()) + body
    }

    companion object {
        fun raw(frequency: Int, values: List<Int>) = IrSignal(frequency, values.toIntArray())

        fun fromBroadlink(bytes: ByteArray): IrSignal? {
            if (bytes.size < 6 || bytes[0].toInt() != 0x26) return null
            val len = (bytes[2].toInt() and 0xFF) or ((bytes[3].toInt() and 0xFF) shl 8)
            val out = ArrayList<Int>()
            var i = 4
            val end = minOf(bytes.size, 4 + len)
            while (i < end) {
                var v = bytes[i++].toInt() and 0xFF
                if (v == 0) {
                    if (i + 1 >= end) break
                    v = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                    i += 2
                }
                out += (v * 8192.0 / 269.0).roundToLong().toInt()
            }
            return if (out.size < 2) null else raw(38_000, out)
        }
    }
}

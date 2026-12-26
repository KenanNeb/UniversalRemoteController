package urc.core.net

import urc.core.ir.IrSignal
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Something in the room that can send infrared: the phone itself or a Wi-Fi box. */
interface IrSender {
    fun send(s: IrSignal)
}

/** Tasmota infrared bridge (cheap ESP8266 boxes). */
class TasmotaIr(private val cfg: DeviceConfig) : IrSender {
    override fun send(s: IrSignal) {
        Http(cfg).use { http ->
            val c = "IRsend 0," + s.pattern.dropLast(1).joinToString(",") // 0 = default 38 kHz carrier
            val cmd = if (s.frequency == 38_000) c else "IRsend ${s.frequency / 1000}," + c.substringAfter(',')
            val r = http.need(http.get("/cm?cmnd=" + java.net.URLEncoder.encode(cmd, "UTF-8"))).json()
            if (r.text("IRSend") != "Done") throw RemoteException(Problem.REFUSED, r.toString().take(80))
        }
    }
}

/** Broadlink RM mini 3, RM Pro and RM4 boxes over the local network, without their cloud. */
class Broadlink(private val cfg: DeviceConfig) : IrSender {
    private val type = cfg["type"]?.toInt() ?: throw RemoteException(Problem.UNSUPPORTED)
    private val mac = cfg["mac"]!!.split(':').map { it.toInt(16).toByte() }.toByteArray()
    private var key = INIT_KEY
    private var id = ByteArray(4)
    private var count = (System.nanoTime().toInt() and 0x7FFF)
    private var ready = false

    private fun aes(mode: Int, data: ByteArray): ByteArray = Cipher.getInstance("AES/CBC/NoPadding")
        .apply { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(IV)) }.doFinal(data)

    private fun sum(b: ByteArray) = b.fold(0xBEAF) { a, x -> a + (x.toInt() and 0xFF) } and 0xFFFF
    private fun ByteArray.put16(at: Int, v: Int) { this[at] = v.toByte(); this[at + 1] = (v shr 8).toByte() }

    private fun exchange(command: Int, payload: ByteArray): ByteArray {
        count = (count + 1) or 0x8000 and 0xFFFF
        val p = ByteArray(0x38)
        MAGIC.copyInto(p)
        p.put16(0x24, type); p.put16(0x26, command); p.put16(0x28, count)
        mac.reversedArray().copyInto(p, 0x2A); id.copyInto(p, 0x30)
        p.put16(0x34, sum(payload))
        val all = p + aes(Cipher.ENCRYPT_MODE, payload.copyOf((payload.size + 15) / 16 * 16))
        all.put16(0x20, sum(all))
        val r = udp(cfg, all, 2500) { it.size >= 0x38 && (it[0x28].toInt() and 255 or ((it[0x29].toInt() and 255) shl 8)) == count }
        val err = (r[0x22].toInt() and 255) or ((r[0x23].toInt() and 255) shl 8)
        if (err != 0) { ready = false; throw RemoteException(if (err == 0xFFF9 || err == 0xFFFF) Problem.NEEDS_PAIRING else Problem.REFUSED, "error ${err.toShort()}") }
        return aes(Cipher.DECRYPT_MODE, r.copyOfRange(0x38, 0x38 + (r.size - 0x38) / 16 * 16))
    }

    private fun login() {
        key = INIT_KEY; id = ByteArray(4)
        val p = ByteArray(0x50)
        for (i in 4 until 0x14) p[i] = 0x31
        p[0x1E] = 1; p[0x2D] = 1
        APP_NAME.toByteArray().copyInto(p, 0x30)
        val r = exchange(0x65, p)
        id = r.copyOf(4); key = r.copyOfRange(4, 0x14); ready = true
    }

    @Synchronized override fun send(s: IrSignal) {
        if (!ready) login()
        val data = s.toBroadlink()
        val body = if (type in NEW_HEADER) ByteArray(6).also { it.put16(0, data.size + 4); it[2] = 2 } + data
        else byteArrayOf(2, 0, 0, 0) + data
        exchange(0x6A, body)
    }

    data class Found(val host: String, val type: Int, val mac: String, val name: String, val locked: Boolean)

    companion object {
        private val MAGIC = "5aa5aa555aa5aa55".bytes()
        private val INIT_KEY = "097628343fe99e23765c1513accf8b02".bytes()
        private val IV = "562e17996d093d28ddb3ba695a2e6f58".bytes()
        private fun String.bytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        // Product numbers as listed by python-broadlink (MIT licence).
        private val OLD_HEADER = setOf(0x2737, 0x278F, 0x27B7, 0x27C2, 0x27C7, 0x27CC, 0x27CD, 0x27D0, 0x27D1, 0x27D3, 0x27DC,
            0x27DE, 0x2712, 0x272A, 0x273D, 0x277C, 0x2783, 0x2787, 0x278B, 0x2797, 0x279D, 0x27A1, 0x27A6, 0x27A9, 0x27C3)
        private val NEW_HEADER = setOf(0x5F36, 0x6507, 0x6508, 0x51DA, 0x5209, 0x520C, 0x520D, 0x5211, 0x5212, 0x5216, 0x521C,
            0x6070, 0x610E, 0x610F, 0x62BC, 0x62BE, 0x6364, 0x648D, 0x6539, 0x653A, 0x520B, 0x5213, 0x5218, 0x6026, 0x6184,
            0x61A2, 0x649B, 0x653C)
        fun isRemote(type: Int) = type in OLD_HEADER || type in NEW_HEADER

        /** Broadcast on the local network; [to] narrows it to one address. */
        fun discover(to: InetAddress = InetAddress.getByName("255.255.255.255"), port: Int = 80, ms: Int = 2500): List<Found> {
            val p = ByteArray(0x30)
            val c = java.util.Calendar.getInstance()
            p[0x0C] = c.get(java.util.Calendar.YEAR).toByte(); p[0x0D] = (c.get(java.util.Calendar.YEAR) shr 8).toByte()
            p[0x26] = 6
            var s = 0xBEAF; for (b in p) s += b.toInt() and 0xFF
            p[0x20] = s.toByte(); p[0x21] = (s shr 8).toByte()
            val out = LinkedHashMap<String, Found>()
            DatagramSocket().use { u ->
                u.broadcast = true
                val end = System.currentTimeMillis() + ms
                runCatching { u.send(DatagramPacket(p, p.size, to, port)) }
                while (true) {
                    val left = (end - System.currentTimeMillis()).toInt()
                    if (left <= 0) break
                    u.soTimeout = left
                    val r = DatagramPacket(ByteArray(1024), 1024)
                    try { u.receive(r) } catch (_: SocketTimeoutException) { break }
                    val d = r.data
                    if (r.length < 0x40 || !Lan.isLocal(r.address)) continue
                    val type = (d[0x34].toInt() and 255) or ((d[0x35].toInt() and 255) shl 8)
                    val mac = (0x3F downTo 0x3A).joinToString(":") { "%02x".format(d[it]) }
                    val name = String(d.copyOfRange(0x40, r.length.coerceAtMost(0x7F))).substringBefore('\u0000')
                    out[mac] = Found(r.address.hostAddress!!, type, mac, name, r.length > 0x7F && d[0x7F].toInt() != 0)
                }
            }
            return out.values.toList()
        }
    }
}

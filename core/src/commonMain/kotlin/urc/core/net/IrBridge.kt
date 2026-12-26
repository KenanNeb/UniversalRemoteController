package urc.core.net

import urc.core.ir.IrSignal
import urc.core.sys.*

/** Something in the room that can send infrared: the phone itself, an adapter plugged into it or a Wi-Fi box. */
interface IrSender {
    fun send(s: IrSignal)
}

/** Tasmota infrared bridge (cheap ESP8266 boxes). */
class TasmotaIr(private val cfg: DeviceConfig) : IrSender {
    override fun send(s: IrSignal) {
        Http(cfg).use { http ->
            val c = "IRsend 0," + s.pattern.dropLast(1).joinToString(",") // 0 = default 38 kHz carrier
            val cmd = if (s.frequency == 38_000) c else "IRsend ${s.frequency / 1000}," + c.substringAfter(',')
            val r = http.need(http.get("/cm?cmnd=" + urlEncode(cmd))).json()
            if (r.text("IRSend") != "Done") throw RemoteException(Problem.REFUSED, r.toString().take(80))
        }
    }
}

/** Broadlink RM mini 3, RM Pro and RM4 boxes over the local network, without their cloud. */
class Broadlink(private val cfg: DeviceConfig) : IrSender {
    private val type = cfg["type"]?.toInt() ?: throw RemoteException(Problem.UNSUPPORTED)
    private val mac = cfg["mac"]!!.replace(":", "").unhex()
    private var key = INIT_KEY
    private var id = ByteArray(4)
    private var count = (Sys.now().toInt() and 0x7FFF)
    private var ready = false
    private val lock = Lock()

    private fun exchange(command: Int, payload: ByteArray): ByteArray {
        count = (count + 1) or 0x8000 and 0xFFFF
        val p = ByteArray(0x38)
        MAGIC.copyInto(p)
        p.put16(0x24, type); p.put16(0x26, command); p.put16(0x28, count)
        mac.reversedArray().copyInto(p, 0x2A); id.copyInto(p, 0x30)
        p.put16(0x34, sum(payload))
        val all = p + Sys.aesCbc(true, key, IV, payload.copyOf((payload.size + 15) / 16 * 16))
        all.put16(0x20, sum(all))
        val r = udp(cfg, all, 2500) { it.size >= 0x38 && it.le16(0x28) == count }
        val err = r.le16(0x22)
        if (err != 0) { ready = false; throw RemoteException(if (err == 0xFFF9 || err == 0xFFFF) Problem.NEEDS_PAIRING else Problem.REFUSED, "error ${err.toShort()}") }
        return Sys.aesCbc(false, key, IV, r.copyOfRange(0x38, 0x38 + (r.size - 0x38) / 16 * 16))
    }

    private fun login() {
        key = INIT_KEY; id = ByteArray(4)
        val p = ByteArray(0x50)
        for (i in 4 until 0x14) p[i] = 0x31
        p[0x1E] = 1; p[0x2D] = 1
        APP_NAME.encodeToByteArray().copyInto(p, 0x30)
        val r = exchange(0x65, p)
        id = r.copyOf(4); key = r.copyOfRange(4, 0x14); ready = true
    }

    override fun send(s: IrSignal) = lock.with {
        if (!ready) login()
        val data = s.toBroadlink()
        val body = if (type in NEW_HEADER) ByteArray(6).also { it.put16(0, data.size + 4); it[2] = 2 } + data
        else byteArrayOf(2, 0, 0, 0) + data
        exchange(0x6A, body)
        Unit
    }

    data class Found(val host: String, val type: Int, val mac: String, val name: String, val locked: Boolean)

    companion object {
        private val MAGIC = "5aa5aa555aa5aa55".unhex()
        private val INIT_KEY = "097628343fe99e23765c1513accf8b02".unhex()
        private val IV = "562e17996d093d28ddb3ba695a2e6f58".unhex()
        private fun sum(b: ByteArray) = b.fold(0xBEAF) { a, x -> a + (x.toInt() and 0xFF) } and 0xFFFF
        private fun ByteArray.put16(at: Int, v: Int) { this[at] = v.toByte(); this[at + 1] = (v shr 8).toByte() }

        // Product numbers as listed by python-broadlink (MIT licence).
        private val OLD_HEADER = setOf(0x2737, 0x278F, 0x27B7, 0x27C2, 0x27C7, 0x27CC, 0x27CD, 0x27D0, 0x27D1, 0x27D3, 0x27DC,
            0x27DE, 0x2712, 0x272A, 0x273D, 0x277C, 0x2783, 0x2787, 0x278B, 0x2797, 0x279D, 0x27A1, 0x27A6, 0x27A9, 0x27C3)
        private val NEW_HEADER = setOf(0x5F36, 0x6507, 0x6508, 0x51DA, 0x5209, 0x520C, 0x520D, 0x5211, 0x5212, 0x5216, 0x521C,
            0x6070, 0x610E, 0x610F, 0x62BC, 0x62BE, 0x6364, 0x648D, 0x6539, 0x653A, 0x520B, 0x5213, 0x5218, 0x6026, 0x6184,
            0x61A2, 0x649B, 0x653C)
        fun isRemote(type: Int) = type in OLD_HEADER || type in NEW_HEADER

        /** Asks everybody on the local network, or each of [to]. */
        fun discover(to: List<String> = listOf("255.255.255.255"), port: Int = 80, ms: Int = 2500): List<Found> {
            val p = ByteArray(0x30)
            p.put16(0x0C, 2026)
            p[0x26] = 6
            p.put16(0x20, sum(p))
            val out = LinkedHashMap<String, Found>()
            Sys.datagram(broadcast = true).use { u ->
                val end = Sys.now() + ms
                for (a in to) runCatching { u.send(p, a, port) }
                while (true) {
                    val left = (end - Sys.now()).toInt()
                    if (left <= 0) break
                    val r = u.receive(left) ?: break
                    val d = r.data
                    if (d.size < 0x40 || !Lan.isLocal(r.host)) continue
                    val mac = (0x3F downTo 0x3A).joinToString(":") { byteArrayOf(d[it]).hex() }
                    val name = d.copyOfRange(0x40, d.size.coerceAtMost(0x7F)).decodeToString().substringBefore('\u0000')
                    out[mac] = Found(r.host, d.le16(0x34), mac, name, d.size > 0x7F && d[0x7F].toInt() != 0)
                }
            }
            return out.values.toList()
        }
    }
}

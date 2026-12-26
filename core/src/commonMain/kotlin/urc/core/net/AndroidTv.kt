package urc.core.net

import urc.core.Key
import urc.core.Key.*
import urc.core.sys.*
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64

/** Just enough protocol buffers for the messages below. */
class Proto {
    private val out = Bytes()
    fun int(field: Int, v: Long): Proto { varint(out, (field shl 3).toLong()); varint(out, v); return this }
    fun int(field: Int, v: Int) = int(field, v.toLong())
    fun bytes(field: Int, v: ByteArray): Proto { varint(out, (field shl 3 or 2).toLong()); varint(out, v.size.toLong()); out.write(v); return this }
    fun text(field: Int, v: String) = bytes(field, v.encodeToByteArray())
    fun msg(field: Int, m: Proto) = bytes(field, m.done())
    fun done(): ByteArray = out.done()

    companion object {
        fun varint(to: Bytes, value: Long) {
            var v = value
            while (v and 0x7F.inv() != 0L) { to.write((v and 0x7F or 0x80).toInt()); v = v ushr 7 }
            to.write(v.toInt())
        }

        /** Field number → last value: Long or ByteArray. */
        fun read(b: ByteArray): Map<Int, Any> {
            val m = LinkedHashMap<Int, Any>()
            var i = 0
            fun next(): Int { if (i >= b.size) throw EndOfStream(); return b.u8(i++) }
            fun take(n: Int): ByteArray { if (n < 0 || n > b.size - i) throw EndOfStream(); i += n; return b.copyOfRange(i - n, i) }
            while (i < b.size) {
                val tag = varint { next() }
                val f = (tag ushr 3).toInt()
                when ((tag and 7).toInt()) {
                    0 -> m[f] = varint { next() }
                    1 -> m[f] = take(8)
                    2 -> m[f] = take(varint { next() }.toInt())
                    5 -> m[f] = take(4)
                    else -> return m
                }
            }
            return m
        }
        inline fun varint(next: () -> Int): Long {
            var r = 0L; var shift = 0
            while (true) {
                val b = next()
                r = r or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0 || shift > 56) return r
                shift += 7
            }
        }
    }
}

private fun tls(cfg: DeviceConfig, port: Int): Wire {
    val a = Lan.check(cfg.host)
    return io { Sys.connect(a, port, 4000, cfg.tls(cfg.identity())) }
}

private fun Wire.sendProto(m: Proto) {
    val b = m.done(); val o = Bytes()
    Proto.varint(o, b.size.toLong())
    write(o.write(b).done())
}
private fun Wire.readProto(): Map<Int, Any> = Proto.read(exactly(Proto.varint { byte() }.toInt()))

/**
 * Android TV / Google TV (Sony, Xiaomi, TCL, Philips, Hisense, Kivi, Chromecast with Google TV, Mi Box, Shield …),
 * version 2 of the protocol the Google Home app uses: pairing on port 6467, keys on 6466, both over TLS with a
 * certificate on each side.
 */
class AndroidTv(private val cfg: DeviceConfig) : MappedRemote<Any>(KEYS) {
    private var sock: Wire? = null
    @Volatile private var dead: RemoteException? = null
    @Volatile private var volume: Pair<Int, Int>? = null
    @Volatile private var started = false

    override fun connect() {
        if (sock != null && dead == null) return
        close()
        if (cfg["paired"] == null) throw RemoteException(Problem.NEEDS_PAIRING)
        // Right after pairing the TV reloads its list of known phones and drops connections for a moment.
        val patience = Sys.now() + (if (justPaired == cfg.host) 12_000 else 0)
        var s: Wire
        while (true) {
            try { s = tls(cfg, cfg.port); break } catch (e: RemoteException) {
                if (e.problem != Problem.UNREACHABLE || Sys.now() > patience) throw e
                Sys.sleep(700)
            }
        }
        justPaired = null
        s.timeoutMs = 0
        sock = s; dead = null; started = false
        Sys.thread("atv-reader") { loop(s) }
        val end = System.currentTimeMillis() + 6000
        while (!started && dead == null && System.currentTimeMillis() < end) Sys.sleep(20)
        dead?.let { throw RemoteException(Problem.NEEDS_PAIRING, it.message, it) }
        if (!started) { close(); throw RemoteException(Problem.UNREACHABLE, "no answer") }
    }

    private fun loop(s: Wire) {
        try {
            while (true) {
                val m = s.readProto()
                when {
                    1 in m -> s.sendProto(Proto().msg(1, Proto().int(1, FEATURES).msg(2,
                        Proto().int(3, 1).text(4, "1").text(5, "atvremote").text(6, "1.0.0"))))
                    2 in m -> s.sendProto(Proto().msg(2, Proto().int(1, FEATURES)))
                    8 in m -> s.sendProto(Proto().msg(9, Proto().int(1, Proto.read(m[8] as ByteArray)[1] as? Long ?: 0L)))
                    40 in m -> started = true
                    50 in m -> Proto.read(m[50] as ByteArray).let {
                        val max = (it[6] as? Long ?: 0L).toInt()
                        volume = (it[7] as? Long ?: 0L).toInt() to max
                    }
                }
            }
        } catch (e: IOException) { if (dead == null) dead = net(e) } catch (e: ClassCastException) {
            dead = RemoteException(Problem.REFUSED, "unexpected message")
        }
    }

    override fun send(v: Any) = io {
        dead?.let { throw it }
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        s.sendProto(if (v is Int) Proto().msg(10, Proto().int(1, v).int(2, 3)) else Proto().msg(90, Proto().text(1, v as String)))
    }

    /** Current and highest volume as the TV reports it. */
    fun volume() = volume

    override fun close() { sock?.let { runCatching { it.close() } }; sock = null }

    companion object {
        const val PAIRING_PORT = 6467
        @Volatile private var justPaired: String? = null
        // ping, keys, power, volume, app links
        private const val FEATURES = 1 or 2 or 32 or 64 or 512

        val KEYCODES: Map<Key, Int> = mapOf(
            POWER to 26, UP to 19, DOWN to 20, LEFT to 21, RIGHT to 22, OK to 23, BACK to 4, HOME to 3, MENU to 82,
            SETTINGS to 176, INFO to 165, GUIDE to 172, SOURCE to 178, VOL_UP to 24, VOL_DOWN to 25, MUTE to 164,
            CH_UP to 166, CH_DOWN to 167, RED to 183, GREEN to 184, YELLOW to 185, BLUE to 186, PLAY to 126, PAUSE to 127,
            PLAY_PAUSE to 85, STOP to 86, NEXT to 87, PREV to 88, REWIND to 89, FORWARD to 90, RECORD to 130,
            SUBTITLE to 175, AUDIO to 222, TELETEXT to 233, SLEEP to 223, HDMI1 to 243, HDMI2 to 244, HDMI3 to 245, HDMI4 to 246,
        ) + Key.digits.mapIndexed { i, k -> k to 7 + i }

        val KEYS: Map<Key, Any> = KEYCODES - SLEEP + mapOf(
            YOUTUBE to "https://www.youtube.com", NETFLIX to "https://www.netflix.com/title", PRIME to "https://app.primevideo.com",
        )

        private fun hello(status: Int = 200) = Proto().int(1, 2).int(2, status)

        /** Makes the TV show its six-character code. */
        fun pair(cfg: DeviceConfig, port: Int = PAIRING_PORT): CodePairing {
            val s = tls(cfg, port)
            fun expect(field: Int): Map<Int, Any> = io {
                val m = s.readProto()
                if (m[2] != 200L) throw RemoteException(if (m[2] == 402L) Problem.WRONG_CODE else Problem.REFUSED, "status ${m[2]}")
                if (field !in m) throw RemoteException(Problem.REFUSED, "unexpected ${m.keys}")
                m
            }
            try {
                io {
                    s.timeoutMs = 10_000
                    s.sendProto(hello().msg(10, Proto().text(1, "atvremote").text(2, APP_NAME)))
                    expect(11)
                    val hex = Proto().int(1, 3).int(2, 6)
                    s.sendProto(hello().msg(20, Proto().msg(1, hex).int(3, 1)))
                    expect(20)
                    s.sendProto(hello().msg(30, Proto().msg(1, hex).int(2, 1)))
                    expect(31)
                }
            } catch (e: IOException) { s.close(); throw e }
            return object : CodePairing {
                override fun finish(code: String) {
                    val c = code.trim().uppercase()
                    if (!Regex("[0-9A-F]{6}").matches(c)) throw RemoteException(Problem.WRONG_CODE)
                    val secret = secret(cfg.identity().cert, s.certificate!!, c)
                        ?: throw RemoteException(Problem.WRONG_CODE)
                    io { s.sendProto(hello().msg(40, Proto().bytes(1, secret))) }
                    expect(41)
                    cfg["paired"] = "1"; justPaired = cfg.host
                    s.close()
                }
                override fun close() = s.close()
            }
        }

        /** The code's first byte is a checksum over both certificates and the other two bytes. */
        internal fun secret(client: ByteArray, server: ByteArray, code: String): ByteArray? {
            val all = Bytes()
            for (c in listOf(client, server)) { val (n, e) = Identity.publicKey(c); all.write(n).write(e) }
            val b = code.unhex()
            all.write(b, 1, 2)
            return Sys.sha256(all.done()).takeIf { it[0] == b[0] }
        }
    }
}

/**
 * Android debug bridge over the network: Fire TV and every Android box or TV whose owner switched on "ADB debugging".
 * The device asks on its screen whether this phone may connect.
 */
class AdbRemote(private val cfg: DeviceConfig, private val acceptMs: Int = 60_000) : MappedRemote<String>(KEYS) {
    private var sock: Wire? = null
    private var local = 0
    private class Msg(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)

    override fun connect() = io {
        sock?.let { if (!it.isClosed) return }
        val id = cfg.identity()
        val s = tcp(cfg)
        try {
            write(s, CNXN, 0x01000000, 4096, "host::urc\u0000".encodeToByteArray())
            var signed = false; var offered = false
            while (true) {
                val m = read(s)
                when (m.cmd) {
                    CNXN -> break
                    AUTH -> if (!signed) { signed = true; write(s, AUTH, 2, 0, sign(id, m.data)) } else if (!offered) {
                        offered = true
                        s.timeoutMs = acceptMs // now the question is on the screen
                        write(s, AUTH, 3, 0, publicKey(id) + 0)
                    } else throw RemoteException(Problem.NEEDS_PAIRING)
                    else -> throw RemoteException(Problem.UNSUPPORTED, "needs newer ADB")
                }
            }
        } catch (e: TimedOut) { s.close(); throw RemoteException(Problem.NEEDS_PAIRING, "not accepted", e)
        } catch (e: IOException) { s.close(); throw e }
        s.timeoutMs = 8000
        sock = s
    }

    override fun send(v: String) { shell(v) }

    fun shell(command: String): String = io {
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        try {
            val my = ++local
            write(s, OPEN, my, 0, "shell:$command\u0000".encodeToByteArray())
            val out = Bytes()
            var peer = 0
            while (true) {
                val m = read(s)
                if (m.a1 != my) continue
                when (m.cmd) {
                    OKAY -> peer = m.a0
                    WRTE -> { out.write(m.data); write(s, OKAY, my, m.a0, ByteArray(0)) }
                    CLSE -> { write(s, CLSE, my, if (peer == 0) m.a0 else peer, ByteArray(0)); break }
                }
            }
            out.done().decodeToString()
        } catch (e: IOException) { close(); throw e }
    }

    override fun close() { sock?.close(); sock = null }

    companion object {
        private fun id4(s: String) = s.reversed().fold(0) { a, c -> a shl 8 or c.code }
        private val CNXN = id4("CNXN"); private val AUTH = id4("AUTH"); private val OPEN = id4("OPEN")
        private val OKAY = id4("OKAY"); private val CLSE = id4("CLSE"); private val WRTE = id4("WRTE")

        val KEYS: Map<Key, String> = AndroidTv.KEYCODES.mapValues { "input keyevent ${it.value}" }

        private fun le(vararg v: Int) = ByteArray(v.size * 4) { (v[it / 4] shr (8 * (it % 4))).toByte() }

        private fun write(s: Wire, cmd: Int, a0: Int, a1: Int, data: ByteArray) {
            val sum = data.sumOf { it.toInt() and 0xFF }
            s.write(le(cmd, a0, a1, data.size, sum, cmd.inv()) + data)
        }

        private fun read(s: Wire): Msg {
            val h = s.exactly(24)
            return Msg(h.le32(0), h.le32(4), h.le32(8), s.exactly(h.le32(12)))
        }

        /** The 20-byte token is signed as if it were a SHA-1 digest. */
        internal fun sign(id: Identity, token: ByteArray): ByteArray = Sys.rsaSign(id.key, token)

        /** Android's own layout for RSA public keys: word count, -1/n mod 2^32, n, 2^4096 mod n, exponent. */
        internal fun publicKey(id: Identity): ByteArray {
            val n = id.modulus
            val raw = Bytes().le(64, 4).le(AdbNumbers.n0inv(n), 4).write(n.reversedArray()).write(AdbNumbers.rr(n))
                .le(id.exponent.fold(0) { a, b -> (a shl 8) or (b.toInt() and 255) }, 4).done()
            return (Base64.encode(raw) + " urc@phone").encodeToByteArray()
        }
    }
}

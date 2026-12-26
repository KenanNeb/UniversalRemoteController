package urc.core.net

import urc.core.Key
import urc.core.Key.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.net.Socket
import java.security.*
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.*
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager

/** Just enough protocol buffers for the messages below. */
class Proto {
    private val out = ByteArrayOutputStream()
    fun int(field: Int, v: Long): Proto { varint((field shl 3).toLong()); varint(v); return this }
    fun int(field: Int, v: Int) = int(field, v.toLong())
    fun bytes(field: Int, v: ByteArray): Proto { varint((field shl 3 or 2).toLong()); varint(v.size.toLong()); out.write(v); return this }
    fun text(field: Int, v: String) = bytes(field, v.toByteArray())
    fun msg(field: Int, m: Proto) = bytes(field, m.done())
    fun done(): ByteArray = out.toByteArray()
    private fun varint(value: Long) {
        var v = value
        while (v and 0x7F.inv() != 0L) { out.write((v and 0x7F or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }

    companion object {
        /** Field number → last value: Long or ByteArray. */
        fun read(b: ByteArray): Map<Int, Any> {
            val m = LinkedHashMap<Int, Any>()
            val s = b.inputStream()
            while (s.available() > 0) {
                val tag = varint(s)
                val f = (tag ushr 3).toInt()
                when ((tag and 7).toInt()) {
                    0 -> m[f] = varint(s)
                    1 -> m[f] = s.exactly(8)
                    2 -> m[f] = s.exactly(varint(s).toInt())
                    5 -> m[f] = s.exactly(4)
                    else -> return m
                }
            }
            return m
        }
        fun varint(s: InputStream): Long {
            var r = 0L; var shift = 0
            while (true) {
                val b = s.read()
                if (b < 0) throw java.io.EOFException()
                r = r or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return r
                shift += 7
            }
        }
    }
}

fun InputStream.exactly(n: Int): ByteArray {
    if (n < 0 || n > 4_000_000) throw java.io.IOException("bad length $n")
    val b = ByteArray(n); var o = 0
    while (o < n) { val r = read(b, o, n - o); if (r < 0) throw java.io.EOFException(); o += r }
    return b
}

/** This phone's own key pair, created on first use and kept with the paired device. */
class Identity(val key: PrivateKey, val cert: X509Certificate) {
    companion object {
        fun of(cfg: DeviceConfig): Identity {
            val k = cfg["privateKey"]; val c = cfg["clientCert"]
            if (k != null && c != null) return Identity(
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(k))),
                parse(Base64.getDecoder().decode(c)))
            val id = create()
            cfg["privateKey"] = Base64.getEncoder().encodeToString(id.key.encoded)
            cfg["clientCert"] = Base64.getEncoder().encodeToString(id.cert.encoded)
            return id
        }

        private fun parse(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        /** Self-signed certificate written by hand, so no crypto library has to be shipped for it. */
        fun create(): Identity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
                val body = parts.fold(ByteArray(0)) { a, b -> a + b }
                val len = if (body.size < 128) byteArrayOf(body.size.toByte())
                else BigInteger.valueOf(body.size.toLong()).toByteArray().dropWhile { it.toInt() == 0 }.toByteArray().let { byteArrayOf((0x80 or it.size).toByte()) + it }
                return byteArrayOf(tag.toByte()) + len + body
            }
            val sha256Rsa = tlv(0x30, tlv(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 1, 1, 0x0B)), tlv(0x05))
            val name = tlv(0x30, tlv(0x31, tlv(0x30, tlv(0x06, byteArrayOf(0x55, 4, 3)), tlv(0x0C, "atvremote".toByteArray()))))
            // Backdated: many TVs lose their clock when unplugged.
            val dates = tlv(0x30, tlv(0x17, "200101000000Z".toByteArray()), tlv(0x17, "491231235959Z".toByteArray()))
            // Basic constraints and an alternative name, as the TV's own phone app has them.
            fun ext(id: Int, critical: Boolean, v: ByteArray) =
                tlv(0x30, tlv(0x06, byteArrayOf(0x55, 0x1D, id.toByte())), if (critical) byteArrayOf(1, 1, -1) else ByteArray(0), tlv(0x04, v))
            val extensions = tlv(0xA3, tlv(0x30,
                ext(0x13, true, tlv(0x30, byteArrayOf(1, 1, -1), byteArrayOf(2, 1, 0))),
                ext(0x11, false, tlv(0x30, tlv(0x82, "atvremote".toByteArray())))))
            val serial = tlv(0x02, BigInteger(63, SecureRandom()).add(BigInteger.ONE).toByteArray())
            val tbs = tlv(0x30, tlv(0xA0, tlv(0x02, byteArrayOf(2))), serial, sha256Rsa, name, dates, name, pair.public.encoded, extensions)
            val sig = Signature.getInstance("SHA256withRSA").apply { initSign(pair.private); update(tbs) }.sign()
            return Identity(pair.private, parse(tlv(0x30, tbs, sha256Rsa, tlv(0x03, byteArrayOf(0), sig))))
        }
    }

    val keyManager = object : X509ExtendedKeyManager() {
        override fun getClientAliases(t: String?, i: Array<Principal>?) = arrayOf("urc")
        override fun chooseClientAlias(t: Array<String>?, i: Array<Principal>?, s: Socket?) = "urc"
        override fun chooseEngineClientAlias(t: Array<String>?, i: Array<Principal>?, e: javax.net.ssl.SSLEngine?) = "urc"
        override fun getServerAliases(t: String?, i: Array<Principal>?): Array<String>? = null
        override fun chooseServerAlias(t: String?, i: Array<Principal>?, s: Socket?): String? = null
        override fun getCertificateChain(a: String?) = arrayOf(cert)
        override fun getPrivateKey(a: String?) = key
    }
}

private fun tls(cfg: DeviceConfig, port: Int): SSLSocket {
    val id = Identity.of(cfg)
    val plain = tcp(DeviceConfig(cfg.host, port))
    return io {
        (PinnedTrust(cfg).context(arrayOf(id.keyManager)).socketFactory.createSocket(plain, cfg.host, port, true) as SSLSocket).apply {
            useClientMode = true; startHandshake()
        }
    }
}

private fun SSLSocket.sendProto(m: Proto) {
    val b = m.done()
    val head = ByteArrayOutputStream()
    var v = b.size
    while (v > 127) { head.write(v and 0x7F or 0x80); v = v shr 7 }
    head.write(v)
    synchronized(this) { outputStream.write(head.toByteArray() + b); outputStream.flush() }
}
private fun SSLSocket.readProto(): Map<Int, Any> = Proto.read(inputStream.exactly(Proto.varint(inputStream).toInt()))

/**
 * Android TV / Google TV (Sony, Xiaomi, TCL, Philips, Hisense, Kivi, Chromecast with Google TV, Mi Box, Shield …),
 * version 2 of the protocol the Google Home app uses: pairing on port 6467, keys on 6466, both over TLS with a
 * certificate on each side.
 */
class AndroidTv(private val cfg: DeviceConfig) : MappedRemote<Any>(KEYS) {
    private var sock: SSLSocket? = null
    private val dead = AtomicReference<RemoteException?>()
    @Volatile private var volume: Pair<Int, Int>? = null
    @Volatile private var started = false

    override fun connect() {
        if (sock != null && dead.get() == null) return
        close()
        if (cfg["paired"] == null) throw RemoteException(Problem.NEEDS_PAIRING)
        // Right after pairing the TV reloads its list of known phones and drops connections for a moment.
        var s: SSLSocket? = null
        for (attempt in 1..5) {
            try { s = tls(cfg, cfg.port); break } catch (e: RemoteException) {
                if (attempt == 5 || e.cause !is javax.net.ssl.SSLException) throw e
                Thread.sleep(700)
            }
        }
        s!!.soTimeout = 0
        sock = s; dead.set(null); started = false
        Thread({ loop(s) }, "atv-reader").apply { isDaemon = true }.start()
        val end = System.currentTimeMillis() + 6000
        while (!started && dead.get() == null && System.currentTimeMillis() < end) Thread.sleep(20)
        dead.get()?.let { throw RemoteException(Problem.NEEDS_PAIRING, it.message, it) }
        if (!started) { close(); throw RemoteException(Problem.UNREACHABLE, "no answer") }
    }

    private fun loop(s: SSLSocket) {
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
        } catch (e: java.io.IOException) { dead.compareAndSet(null, net(e)) } catch (e: ClassCastException) {
            dead.compareAndSet(null, RemoteException(Problem.REFUSED, "unexpected message"))
        }
    }

    override fun send(v: Any) = io {
        dead.get()?.let { throw it }
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        s.sendProto(if (v is Int) Proto().msg(10, Proto().int(1, v).int(2, 3)) else Proto().msg(90, Proto().text(1, v as String)))
    }

    /** Current and highest volume as the TV reports it. */
    fun volume() = volume

    override fun close() { sock?.let { runCatching { it.close() } }; sock = null }

    companion object {
        const val PAIRING_PORT = 6467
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
                    s.soTimeout = 10_000
                    s.sendProto(hello().msg(10, Proto().text(1, "atvremote").text(2, APP_NAME)))
                    expect(11)
                    val hex = Proto().int(1, 3).int(2, 6)
                    s.sendProto(hello().msg(20, Proto().msg(1, hex).int(3, 1)))
                    expect(20)
                    s.sendProto(hello().msg(30, Proto().msg(1, hex).int(2, 1)))
                    expect(31)
                }
            } catch (e: java.io.IOException) { s.close(); throw e }
            return object : CodePairing {
                override fun finish(code: String) {
                    val c = code.trim().uppercase()
                    if (!Regex("[0-9A-F]{6}").matches(c)) throw RemoteException(Problem.WRONG_CODE)
                    val secret = secret(Identity.of(cfg).cert, s.session.peerCertificates[0] as X509Certificate, c)
                        ?: throw RemoteException(Problem.WRONG_CODE)
                    io { s.sendProto(hello().msg(40, Proto().bytes(1, secret))) }
                    expect(41)
                    cfg["paired"] = "1"
                    s.close()
                }
                override fun close() = s.close()
            }
        }

        /** The code's first byte is a checksum over both certificates and the other two bytes. */
        internal fun secret(client: X509Certificate, server: X509Certificate, code: String): ByteArray? {
            val d = MessageDigest.getInstance("SHA-256")
            for (c in listOf(client, server)) {
                val k = c.publicKey as RSAPublicKey
                d.update(k.modulus.unsigned()); d.update(k.publicExponent.unsigned())
            }
            val b = code.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            d.update(b, 1, 2)
            return d.digest().takeIf { it[0] == b[0] }
        }

        private fun BigInteger.unsigned() = toByteArray().let { if (it[0].toInt() == 0 && it.size > 1) it.copyOfRange(1, it.size) else it }
    }
}

/**
 * Android debug bridge over the network: Fire TV and every Android box or TV whose owner switched on "ADB debugging".
 * The device asks on its screen whether this phone may connect.
 */
class AdbRemote(private val cfg: DeviceConfig, private val acceptMs: Int = 60_000) : MappedRemote<String>(KEYS) {
    private var sock: Socket? = null
    private var local = 0
    private class Msg(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)

    override fun connect() = io {
        sock?.let { if (!it.isClosed) return }
        val id = Identity.of(cfg)
        val s = tcp(cfg)
        try {
            write(s, CNXN, 0x01000000, 4096, "host::urc\u0000".toByteArray())
            var signed = false; var offered = false
            while (true) {
                val m = read(s)
                when (m.cmd) {
                    CNXN -> break
                    AUTH -> if (!signed) { signed = true; write(s, AUTH, 2, 0, sign(id.key, m.data)) } else if (!offered) {
                        offered = true
                        s.soTimeout = acceptMs // now the question is on the screen
                        write(s, AUTH, 3, 0, publicKey(id) + 0)
                    } else throw RemoteException(Problem.NEEDS_PAIRING)
                    else -> throw RemoteException(Problem.UNSUPPORTED, "needs newer ADB")
                }
            }
        } catch (e: java.net.SocketTimeoutException) { s.close(); throw RemoteException(Problem.NEEDS_PAIRING, "not accepted", e)
        } catch (e: java.io.IOException) { s.close(); throw e }
        s.soTimeout = 8000
        sock = s
    }

    override fun send(v: String) { shell(v) }

    fun shell(command: String): String = io {
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        try {
            val my = ++local
            write(s, OPEN, my, 0, "shell:$command\u0000".toByteArray())
            val out = ByteArrayOutputStream()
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
            out.toString("UTF-8")
        } catch (e: java.io.IOException) { close(); throw e }
    }

    override fun close() { sock?.close(); sock = null }

    companion object {
        private fun id4(s: String) = s.reversed().fold(0) { a, c -> a shl 8 or c.code }
        private val CNXN = id4("CNXN"); private val AUTH = id4("AUTH"); private val OPEN = id4("OPEN")
        private val OKAY = id4("OKAY"); private val CLSE = id4("CLSE"); private val WRTE = id4("WRTE")

        val KEYS: Map<Key, String> = AndroidTv.KEYCODES.mapValues { "input keyevent ${it.value}" }

        private fun le(vararg v: Int) = ByteArray(v.size * 4) { (v[it / 4] shr (8 * (it % 4))).toByte() }

        private fun write(s: Socket, cmd: Int, a0: Int, a1: Int, data: ByteArray) {
            val sum = data.sumOf { it.toInt() and 0xFF }
            s.getOutputStream().apply { write(le(cmd, a0, a1, data.size, sum, cmd.inv()) + data); flush() }
        }

        private fun read(s: Socket): Msg {
            val i = s.getInputStream(); val h = i.exactly(24)
            fun at(n: Int) = (0..3).fold(0) { a, k -> a or ((h[n * 4 + k].toInt() and 0xFF) shl (8 * k)) }
            return Msg(at(0), at(1), at(2), i.exactly(at(3)))
        }

        /** The 20-byte token is signed as if it were a SHA-1 digest. */
        internal fun sign(key: PrivateKey, token: ByteArray): ByteArray {
            val prefix = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E, 0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14)
            return Signature.getInstance("NONEwithRSA").apply { initSign(key); update(prefix + token) }.sign()
        }

        /** Android's own layout for RSA public keys: word count, -1/n mod 2^32, n, 2^4096 mod n, exponent. */
        internal fun publicKey(id: Identity): ByteArray {
            val pub = id.cert.publicKey as RSAPublicKey
            val n = pub.modulus; val w = BigInteger.ONE.shiftLeft(32)
            fun little(v: BigInteger): ByteArray {
                val be = v.toByteArray(); return ByteArray(256) { i -> if (i < be.size) be[be.size - 1 - i] else 0 }
            }
            val n0inv = w.subtract(n.mod(w).modInverse(w)).toInt()
            val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
            val raw = le(64, n0inv) + little(n) + little(rr) + le(pub.publicExponent.toInt())
            return (Base64.getEncoder().encodeToString(raw) + " urc@phone").toByteArray()
        }
    }
}

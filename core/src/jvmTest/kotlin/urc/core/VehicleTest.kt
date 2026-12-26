package urc.core

import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import urc.core.ir.IrSignal
import urc.core.net.*
import urc.core.sys.*
import java.net.*
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.*
import kotlin.concurrent.thread
import kotlin.test.*

private const val HOST = "127.0.0.1"

/** Vehicles and vacuums, played by small stand-ins written from the published descriptions. */
class VehicleTest {
    private val cleanup = ArrayList<() -> Unit>()
    @AfterTest fun stop() = cleanup.asReversed().forEach { runCatching { it() } }

    private fun udp(answer: (ByteArray) -> ByteArray?): Int {
        val s = DatagramSocket(0, InetAddress.getByName(HOST)); cleanup += { s.close() }
        thread(isDaemon = true) { runCatching { while (true) { val p = DatagramPacket(ByteArray(2048), 2048); s.receive(p)
            answer(p.data.copyOf(p.length))?.let { s.send(DatagramPacket(it, it.size, p.socketAddress)) } } } }
        return s.localPort
    }

    @Test fun `tello speaks the published text commands`() {
        val got = LinkedBlockingQueue<String>()
        val port = udp { val t = String(it); got += t; when { t == "battery?" -> "87\r\n"; t.startsWith("rc") -> null; t == "land" -> "error Motor stop"; else -> "ok" }?.toByteArray() }
        Tello(DeviceConfig(HOST, port)).use { v ->
            v.connect(); assertEquals(87, v.battery); v.act(Act.TAKE_OFF)
            v.drive(Motion(x = -1f, y = 0.5f, turn = 0.25f, lift = 1f)); v.drive(Motion.REST)
            assertEquals(Problem.REFUSED, assertFailsWith<RemoteException> { v.act(Act.LAND) }.problem)
        }
        val all = got.toList()
        assertEquals(listOf("command", "battery?", "takeoff", "battery?", "rc -100 50 100 25", "rc 0 0 0 0", "land"), all)
        val quiet = udp { null }
        assertEquals(Problem.UNREACHABLE, assertFailsWith<RemoteException> { Tello(DeviceConfig(HOST, quiet)).connect() }.problem)
    }

    @Test fun `helicopter frame`() {
        fun bytes(s: IrSignal): List<Int> {
            assertEquals(listOf(2000, 2000), s.pattern.take(2)); assertEquals(68, s.pattern.size)
            return (0 until 4).map { b -> (0 until 8).fold(0) { a, i -> assertEquals(300, s.pattern[2 + 2 * (b * 8 + i)]); (a shl 1) or (if (s.pattern[3 + 2 * (b * 8 + i)] == 700) 1 else 0) } }
        }
        assertEquals(listOf(63, 63, 0, 63), bytes(Syma.signal(Motion.REST, 0)))
        assertEquals(listOf(127, 0, 127 + 128, 63), bytes(Syma.signal(Motion(turn = 1f, y = -1f, lift = 1f), 1)))
        assertEquals(120_000, Syma.signal(Motion.REST, 0).durationUs)
        // Pushing the rotor stick below zero must never start it.
        assertEquals(0, bytes(Syma.signal(Motion(lift = -1f), 0))[2])
    }

    @Test fun `lego infrared`() {
        assertEquals(listOf(0, 1, 7, 15, 9), listOf(0f, 0.14f, 1f, -0.14f, -1f).map { LegoIr.step(it) })
        val p = LegoIr.signal(7, 9, 2).pattern
        val word = (0 until 16).fold(0) { a, i -> (a shl 1) or (if (p[3 + 2 * i] == 553) 1 else 0) }
        assertEquals(0x5, word shr 12) // combo mode, channel 2
        assertEquals(9, word shr 8 and 15); assertEquals(7, word shr 4 and 15)
        assertEquals(0xF, (word shr 12) xor (word shr 8 and 15) xor (word shr 4 and 15) xor (word and 15))
    }

    private class FakeBle(vararg has: String) : Ble, BleLink {
        override val characteristics = has.toSet(); override var isOpen = false; val got = ArrayList<Pair<String, String>>()
        override fun scan(ms: Int, on: (BleFound) -> Unit) = on(BleFound("1", "SM-1234", emptyList()))
        override fun connect(id: String): BleLink { isOpen = true; return this }
        override fun write(characteristic: String, data: ByteArray, sure: Boolean) { got += characteristic to data.hex() }
        override fun close() { isOpen = false }
    }

    @Test fun `bluetooth toys`() {
        val lego = FakeBle(BleIds.LEGO_DATA)
        LegoHub(lego, "1").use { it.connect(); it.drive(Motion(y = 1f)); it.drive(Motion.REST); it.drive(Motion.REST); it.act(Act.LIGHT) }
        assertEquals(listOf("08008100115100" + "9c", "08008101115100" + "64", "0800810011510000", "0800810111510000", "0800813211510001"), lego.got.map { it.second }.take(5))

        val car = FakeBle(BleIds.HM10_DATA)
        SerialCar(car, "1").use { it.connect(); it.drive(Motion(y = 1f)); it.drive(Motion(x = 0.7f, y = 0.7f)); it.drive(Motion.REST); it.drive(Motion.REST) }
        assertEquals("qF7IS" + "S", car.got.joinToString("") { String(it.second.unhex()) })

        val ball = FakeBle(BleIds.SPHERO_DATA, BleIds.SPHERO_UNLOCK)
        Sphero(ball, "1", "SM-1234").use { it.connect(); it.drive(Motion(x = 1f)); it.drive(Motion.REST) }
        assertEquals("usetheforce...band", String(ball.got[0].second.unhex()))
        // 8D, flags, device 13 command 0D number 0, check byte = FF minus the sum, D8
        assertEquals("8d0a130d00d5d8", ball.got[1].second)
        assertEquals("8d0a160701c8005a00" + "%02x".format(0xFF - (0x0A + 0x16 + 7 + 1 + 200 + 90 and 255)) + "d8", ball.got[2].second)
        assertTrue(ball.got[3].second.startsWith("8d0a16070200005a00"))
        // Bytes that mark start, end and escape may not appear inside.
        assertEquals("8d" + "0a" + "ab05" + "ab50" + "ab23" + "%02x".format(0xFF - (0x0A + 0x8D + 0xD8 + 0xAB and 255)) + "d8", Sphero.packet(0x8D, 0xD8, 0xAB, null).hex())

        assertEquals(Toy.LEGO_HUB, BleIds.toy(BleFound("", "x", listOf(BleIds.LEGO)))); assertEquals(Toy.SPHERO, BleIds.toy(BleFound("", "SB-1", emptyList())))
        assertEquals(Toy.SERIAL, BleIds.toy(BleFound("", "HMSoft", emptyList()))); assertNull(BleIds.toy(BleFound("", "Watch", emptyList())))
    }

    // ------------------------------------------------------------ vacuums

    @Test fun valetudo() {
        val log = LinkedBlockingQueue<String>()
        val s = MockWebServer().apply { dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse {
            log += "${request.method} ${request.path} ${request.body.readUtf8()}"
            return MockResponse().setBody(if (request.path!!.endsWith("presets")) """["low","medium","max"]""" else "{}") } }; start(InetAddress.getByName(HOST), 0) }
        cleanup += { s.shutdown() }
        Valetudo(DeviceConfig(HOST, s.port)).use { it.connect(); log.clear(); it.press(Key.PLAY); it.press(Key.DOCK); it.press(Key.SPEED); it.press(Key.FIND) }
        assertEquals(listOf("""BasicControlCapability {"action":"start"}""", """BasicControlCapability {"action":"home"}""", """FanSpeedControlCapability/preset {"name":"medium"}""", """LocateCapability {"action":"locate"}"""),
            log.map { it.removePrefix("PUT /api/v2/robot/capabilities/") })
    }

    @Test fun `xiaomi vacuum old and new`() {
        val token = "00112233445566778899aabbccddeeff"
        fun md5(vararg b: ByteArray) = java.security.MessageDigest.getInstance("MD5").digest(b.fold(ByteArray(0)) { x, y -> x + y })
        val t = token.unhex(); val key = md5(t); val iv = md5(key, t)
        fun aes(mode: Int, d: ByteArray) = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(mode, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv)) }.doFinal(d)
        for (old in listOf(true, false)) {
            val got = CopyOnWriteArrayList<String>()
            val port = udp { r ->
                if (r.size == 32) return@udp ("2131002000000000" + "0a0b0c0d" + "00001000").unhex() + ByteArray(16)
                assertContentEquals(md5(r.copyOf(16), t, r.copyOfRange(32, r.size)), r.copyOfRange(16, 32)); assertEquals("0a0b0c0d", r.copyOfRange(8, 12).hex())
                val o = Json.parseToJsonElement(String(aes(2, r.copyOfRange(32, r.size)))); got += o.text("method")!! + o.at("params")
                val a = if (!old && o.text("method") != "action") """{"id":${o.text("id")},"error":{"code":-32601,"message":"no"}}""" else """{"id":${o.text("id")},"result":${if (old) "[\"ok\"]" else "{\"code\":0}"}}"""
                val b = aes(1, a.toByteArray()); val h = "2131".unhex() + byteArrayOf(((32 + b.size) shr 8).toByte(), (32 + b.size).toByte()) + r.copyOfRange(4, 16)
                h + md5(h, t, b) + b
            }
            MiVacuum(DeviceConfig(HOST, port, mapOf("token" to token))).use { it.connect(); it.press(Key.PLAY); it.press(Key.DOCK) }
            assertEquals(if (old) listOf("get_status[]", "app_start[]", "app_charge[]") else listOf("get_status[]", """action{"did":"call-2-1","siid":2,"aiid":1,"in":[]}""", """action{"did":"call-3-1","siid":3,"aiid":1,"in":[]}"""), got.toList())
        }
        assertEquals(Problem.NEEDS_PAIRING, assertFailsWith<RemoteException> { MiVacuum(DeviceConfig(HOST, 1)) }.problem)
        assertEquals(Problem.WRONG_CODE, assertFailsWith<RemoteException> { MiVacuum(DeviceConfig(HOST, 1, mapOf("token" to "abc"))) }.problem)
    }

    @Test fun `roomba gives its password once and takes commands`() {
        val id = Identity.create()
        val cert = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(id.cert.inputStream())
        val ks = KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("k", Sys.privateKey(id.key), CharArray(0), arrayOf(cert)) }
        val tls = SSLContext.getInstance("TLS").apply { init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, CharArray(0)) }.keyManagers, null, null) }
        val ss = tls.serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName(HOST)); cleanup += { ss.close() }
        val got = LinkedBlockingQueue<String>()
        thread(isDaemon = true) { runCatching { while (true) { val c = ss.accept(); thread(isDaemon = true) { runCatching {
            val i = java.io.DataInputStream(c.getInputStream()); val o = c.getOutputStream()
            while (true) {
                val k = i.readUnsignedByte(); var n = 0; var s = 0
                while (true) { val x = i.readUnsignedByte(); n = n or ((x and 127) shl s); s += 7; if (x < 128) break }
                val b = ByteArray(n).also { i.readFully(it) }
                when (k) {
                    0xF0 -> { assertEquals("efcc3b2900", b.hex()); val p = ":1:1500000000:secret".toByteArray(); o.write("f0".unhex() + (p.size + 5).toByte() + "efcc3b2900".unhex() + p); o.flush() }
                    0x10 -> {
                        val str = { at: Int -> String(b, at + 2, b.be16(at)) }
                        assertEquals("MQTT", str(0)); val user = str(10); val a = str(12 + user.length); val pw = str(14 + 2 * user.length); assertEquals(user, a)
                        val ok = user == "BLID77" && pw == ":1:1500000000:secret"; o.write((if (ok) "20020000" else "20020005").unhex()); o.flush() }
                    0x30 -> { val len = b.be16(0); got += String(b, 2, len) + " " + Json.parseToJsonElement(String(b, 2 + len, b.size - 2 - len)).text("command") }
                }
            }
        } } } } }
        val info = udp { if (String(it) == "irobotmcs") """{"ver":"3","hostname":"iRobot-BLID77","robotname":"Dorita"}""".toByteArray() else null }
        val cfg = DeviceConfig(HOST, ss.localPort)
        assertEquals("BLID77" to "Dorita", Roomba.info(HOST, info))
        assertEquals(Problem.NEEDS_PAIRING, assertFailsWith<RemoteException> { Roomba(cfg).connect() }.problem)
        Roomba.pair(cfg, info).finish("")
        assertEquals(":1:1500000000:secret", cfg["password"])
        Roomba(cfg).use { it.connect(); it.press(Key.PLAY); it.press(Key.DOCK) }
        assertEquals("cmd start", got.poll(3, TimeUnit.SECONDS)); assertEquals("cmd dock", got.poll(3, TimeUnit.SECONDS))
        val wrong = DeviceConfig(HOST, ss.localPort, mapOf("blid" to "BLID77", "password" to "x"))
        assertEquals(Problem.NEEDS_PAIRING, assertFailsWith<RemoteException> { Roomba(wrong).connect() }.problem)
    }

    @Test fun `every toy can be opened`() {
        assertEquals(Toy.entries.size, Toy.entries.map { it.id }.distinct().size)
        for (t in Toy.entries) t.open(Reach(DeviceConfig("192.168.10.1", 1), { null }, FakeBle())).close()
    }
}

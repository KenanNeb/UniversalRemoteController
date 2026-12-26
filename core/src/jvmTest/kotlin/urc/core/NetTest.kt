package urc.core

import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.*
import urc.core.net.*
import urc.core.sys.*
import urc.core.sys.Lock
import urc.core.sys.IOException
import java.net.*
import java.security.KeyStore
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.*
import kotlin.concurrent.thread
import kotlin.test.*

private const val HOST = "127.0.0.1"
private fun x509(id: Identity) = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(id.cert.inputStream()) as java.security.cert.X509Certificate
private fun java.io.InputStream.exactly(n: Int) = readNBytes(n).also { if (it.size < n) throw java.io.EOFException() }

/** Devices are played by small servers written from the protocol descriptions, not from the app's own code. */
class NetTest {
    private val cleanup = ArrayList<() -> Unit>()
    @AfterTest fun stop() = cleanup.asReversed().forEach { runCatching { it() } }

    private fun serverTls(id: Identity = Identity.create(), trustAll: Boolean = false): SSLContext {
        val ks = KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("k", Sys.privateKey(id.key), CharArray(0), arrayOf(x509(id))) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, CharArray(0)) }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {}
            override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
        }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, if (trustAll) arrayOf(tm) else null, null) }
    }

    private fun web(tls: SSLContext? = null, answer: (RecordedRequest) -> MockResponse) = MockWebServer().apply {
        if (tls != null) useHttps(tls.socketFactory, false)
        dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = answer(request) }
        start(InetAddress.getByName(HOST), 0)
        cleanup += { shutdown() }
    }

    private fun problem(p: Problem, block: () -> Unit) = assertEquals(p, assertFailsWith<RemoteException> { block() }.problem)

    // ------------------------------------------------------------ safety

    @Test fun `public addresses are refused`() {
        problem(Problem.NOT_LOCAL) { Lan.check("8.8.8.8") }
        problem(Problem.NOT_LOCAL) { Http(DeviceConfig("1.1.1.1", 80)) }
        problem(Problem.NOT_LOCAL) { tcp(DeviceConfig("93.184.216.34", 23)) }
        for (ok in listOf("192.168.1.5", "10.0.0.2", "172.16.4.4", "169.254.1.1", "fd12::1")) Lan.check(ok)
    }

    @Test fun `a changed certificate stops the connection`() {
        val cfg = DeviceConfig(HOST, web(serverTls()) { MockResponse().setBody("one") }.port)
        assertEquals("one", Http(cfg, "https").get("/").body)
        val other = web(serverTls()) { MockResponse().setBody("two") }
        problem(Problem.CHANGED_DEVICE) { Http(DeviceConfig(HOST, other.port, cfg.creds), "https").get("/") }
    }

    // ------------------------------------------------------------ televisions

    @Test fun `samsung hands out a token and takes keys`() {
        val got = LinkedBlockingQueue<String>(); val paths = CopyOnWriteArrayList<String>()
        val s = web(serverTls()) { r ->
            paths += r.path!!
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"event":"ms.channel.connect","data":{"id":"x","token":"12345678"}}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) { got += text }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            })
        }
        // MockWebServer picks its own port, so the secure variant is chosen by a port-forwarding stand-in.
        val cfg = DeviceConfig(HOST, forward(8002, s.port) ?: return)
        SamsungTizen(cfg).use { it.connect(); it.press(Key.VOL_UP); val m = Json.parseToJsonElement(got.poll(3, TimeUnit.SECONDS)!!)
            assertEquals("ms.remote.control", m.text("method")); assertEquals("KEY_VOLUP", m.text("params", "DataOfCmd"))
            assertEquals("SendRemoteKey", m.text("params", "TypeOfRemote")) }
        assertEquals("12345678", cfg["token"])
        SamsungTizen(cfg).use { it.connect() }
        assertTrue("token=12345678" in paths.last())
        assertTrue("name=VW5pdmVyc2FsIFB1bHQ%3D" in paths.last(), paths.last())
    }

    @Test fun `samsung refusal is reported as missing permission`() {
        val s = web { MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"event":"ms.channel.unauthorized"}""") }
        }) }
        problem(Problem.NEEDS_PAIRING) { SamsungTizen(DeviceConfig(HOST, s.port)).use { it.connect() } }
    }

    private fun forward(port: Int, to: Int): Int? {
        val ss = try { ServerSocket(port, 50, InetAddress.getByName(HOST)) } catch (e: BindException) { return null }
        cleanup += { ss.close() }
        thread(isDaemon = true) { runCatching { while (true) { val a = ss.accept(); val b = Socket(HOST, to)
            thread(isDaemon = true) { runCatching { a.getInputStream().copyTo(b.getOutputStream()) }; runCatching { b.close() } }
            thread(isDaemon = true) { runCatching { b.getInputStream().copyTo(a.getOutputStream()) }; runCatching { a.close() } }
        } } }
        return port
    }

    @Test fun `old samsung protocol`() {
        // Frames as described for the 2010-2013 sets: zero byte, sender, payload; answers in the same shape.
        val got = LinkedBlockingQueue<ByteArray>()
        val ss = ServerSocket(0, 5, InetAddress.getByName(HOST)); cleanup += { ss.close() }
        thread(isDaemon = true) { runCatching {
            val c = ss.accept(); val i = java.io.DataInputStream(c.getInputStream())
            fun part(): ByteArray { val n = i.readUnsignedByte() or (i.readUnsignedByte() shl 8); return ByteArray(n).also { i.readFully(it) } }
            fun reply(vararg b: Int) = c.getOutputStream().write(byteArrayOf(0, 2, 0, 'T'.code.toByte(), 'V'.code.toByte(), b.size.toByte(), 0) + b.map { it.toByte() })
            i.readByte(); part(); val hello = part(); assertEquals(0x64, hello[0].toInt())
            reply(0x0A, 0, 2, 0, 0, 0) // "waiting for the person"
            reply(0x64, 0, 1, 0)
            while (true) { i.readByte(); part(); got += part() }
        } }
        SamsungLegacy(DeviceConfig(HOST, ss.localPort)).use { it.connect(); it.press(Key.MUTE)
            val p = got.poll(3, TimeUnit.SECONDS)!!
            assertEquals("KEY_MUTE", String(java.util.Base64.getDecoder().decode(String(p, 5, p.size - 5)))) }
    }

    @Test fun `lg registers, keeps the key and uses the button socket`() {
        val buttons = LinkedBlockingQueue<String>(); val requests = LinkedBlockingQueue<String>(); val registered = CopyOnWriteArrayList<String?>()
        val s = web { r ->
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (r.path!!.startsWith("/resources")) { buttons += text; return }
                    val o = Json.parseToJsonElement(text); val id = o.text("id")
                    if (o.text("type") == "register") {
                        registered += o.text("payload", "client-key")
                        webSocket.send("""{"type":"response","id":"$id","payload":{"pairingType":"PROMPT","returnValue":true}}""")
                        webSocket.send("""{"type":"registered","id":"$id","payload":{"client-key":"abc"}}""")
                    } else {
                        val uri = o.text("uri")!!; requests += uri
                        val p = if ("getPointerInputSocket" in uri) """{"socketPath":"ws://evil.example:9/resources/77/netinput.pointer.sock"}"""
                        else if ("getinfo" in uri) """{"wifiInfo":{"macAddress":"aa:bb:cc:dd:ee:ff"}}""" else "{}"
                        webSocket.send("""{"type":"response","id":"$id","payload":$p}""")
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            })
        }
        val cfg = DeviceConfig(HOST, s.port)
        LgWebOs(cfg).use {
            it.connect(); it.press(Key.OK); it.press(Key.VOL_DOWN)
            assertEquals("type:button\nname:ENTER\n\n", buttons.poll(3, TimeUnit.SECONDS))
            assertEquals("type:button\nname:VOLUMEDOWN\n\n", buttons.poll(3, TimeUnit.SECONDS))
            it.press(Key.POWER)
            assertTrue("ssap://system/turnOff" in requests)
        }
        assertEquals("abc", cfg["key"]); assertEquals("aa:bb:cc:dd:ee:ff", cfg["mac"])
        LgWebOs(cfg).use { it.connect() }
        assertEquals(listOf(null, "abc"), registered.toList())
    }

    @Test fun `sony pairs with a code and sends ircc`() {
        val s = web { r ->
            val auth = r.getHeader("Authorization")
            when {
                r.path == "/sony/accessControl" && auth == Credentials.basic("", "4321") || r.path == "/sony/accessControl" && r.getHeader("Cookie") == "auth=zz" ->
                    MockResponse().setBody("""{"result":[],"id":1}""").addHeader("Set-Cookie", "auth=zz; Path=/sony/; Max-Age=1209600")
                r.path == "/sony/accessControl" -> MockResponse().setResponseCode(401)
                r.path == "/sony/ircc" && r.getHeader("Cookie") == "auth=zz" && "<IRCCCode>AAAAAQAAAAEAAAAVAw==</IRCCCode>" in r.body.readUtf8() -> MockResponse()
                else -> MockResponse().setResponseCode(500)
            }
        }
        val cfg = DeviceConfig(HOST, s.port)
        problem(Problem.NEEDS_PAIRING) { SonyBravia(cfg).connect() }
        problem(Problem.WRONG_CODE) { SonyBravia.pair(cfg).finish("0000") }
        SonyBravia.pair(cfg).use { it.finish("4321") }
        SonyBravia(cfg).use { it.connect(); it.press(Key.POWER) }
        assertEquals("AAAAAgAAAJcAAAAjAw==", SonyBravia.KEYS[Key.BACK]) // documented "Return" code
        assertEquals("AAAAAgAAABoAAABaAw==", SonyBravia.KEYS[Key.HDMI1])
    }

    @Test fun `simple http televisions`() {
        val log = LinkedBlockingQueue<String>()
        val s = web { r -> val body = r.body.readUtf8(); log += "${r.method} ${r.path} $body"
            if (r.path!!.startsWith("/6/") || r.path!!.startsWith("/5/")) MockResponse().setResponseCode(404) else MockResponse().setBody("{}") }
        val cfg = DeviceConfig(HOST, s.port)
        fun last(): String { var l = ""; while (true) l = log.poll() ?: return l }
        Roku(cfg).use { it.connect(); it.press(Key.OK); assertEquals("POST /keypress/Select ", last()); it.press(Key.NETFLIX); assertEquals("POST /launch/12 ", last()) }
        PhilipsJointSpace(cfg).use { it.connect(); it.press(Key.VOL_UP); assertEquals("""POST /1/input/key {"key":"VolumeUp"}""", last()) }
        PanasonicViera(cfg).use { it.connect(); it.press(Key.N5); assertTrue("<X_KeyEvent>NRC_D5-ONOFF</X_KeyEvent>" in last()) }
        problem(Problem.UNSUPPORTED) { Roku(cfg).press(Key.TELETEXT) }
    }

    @Test fun `vizio pairs and sends keys`() {
        val s = web(serverTls()) { r -> val b = r.body.readUtf8()
            MockResponse().setBody(when (r.path) {
                "/pairing/start" -> """{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"CHALLENGE_TYPE":1,"PAIRING_REQ_TOKEN":77}}"""
                "/pairing/pair" -> if ("\"RESPONSE_VALUE\":\"1234\"" in b && "\"PAIRING_REQ_TOKEN\":77" in b) """{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"AUTH_TOKEN":"tok"}}""" else """{"STATUS":{"RESULT":"PAIRING_DENIED"}}"""
                "/key_command/" -> if (r.getHeader("AUTH") == "tok" && "\"CODESET\":5,\"CODE\":1" in b) """{"STATUS":{"RESULT":"SUCCESS"}}""" else """{"STATUS":{"RESULT":"FAILURE"}}"""
                else -> """{"STATUS":{"RESULT":"SUCCESS"}}"""
            }) }
        val cfg = DeviceConfig(HOST, s.port)
        problem(Problem.WRONG_CODE) { VizioSmartCast.pair(cfg).finish("9999") }
        VizioSmartCast.pair(cfg).use { it.finish("1234") }
        VizioSmartCast(cfg).use { it.connect(); it.press(Key.VOL_UP) }
    }

    // ------------------------------------------------------------ Android TV

    @Test fun `our certificate is valid`() {
        val id = Identity.create()
        val c = x509(id)
        c.verify(c.publicKey); c.checkValidity()
        assertEquals(3, c.version); assertEquals(0, c.basicConstraints); assertEquals("atvremote", c.subjectAlternativeNames.single()[1])
        val k = c.publicKey as RSAPublicKey
        assertEquals(k.modulus, java.math.BigInteger(1, id.modulus)); assertEquals(k.publicExponent, java.math.BigInteger(1, id.exponent))
        val cfg = DeviceConfig(HOST, 1)
        assertContentEquals(cfg.identity().cert, cfg.identity().cert)
    }

    /** Plays the TV's side of pairing and of the key channel. */
    private inner class FakeTv {
        val tv = Identity.create(); val keys = LinkedBlockingQueue<Pair<Long, Long>>(); val links = LinkedBlockingQueue<String>()
        var code = ""; val shown = LinkedBlockingQueue<String>()
        private fun listen(serve: (SSLSocket) -> Unit): Int {
            val ss = serverTls(tv, trustAll = true).serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName(HOST)) as SSLServerSocket
            ss.needClientAuth = true; cleanup += { ss.close() }
            thread(isDaemon = true) { runCatching { while (true) { val c = ss.accept() as SSLSocket; thread(isDaemon = true) { runCatching { serve(c) } } } } }
            return ss.localPort
        }
        private fun SSLSocket.put(p: Proto) { val b = p.done(); outputStream.write(byteArrayOf(b.size.toByte()) + b); outputStream.flush() }
        private fun SSLSocket.take() = Proto.read(inputStream.exactly(Proto.varint { inputStream.read().also { if (it < 0) throw java.io.EOFException() } }.toInt()))
        private fun ok() = Proto().int(1, 2).int(2, 200)
        private fun mag(k: RSAPublicKey) = listOf(k.modulus, k.publicExponent).map { n -> n.toString(16).let { if (it.length % 2 == 1) "0$it" else it }.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }

        val pairingPort = listen { c ->
            assertNotNull(c.take()[10]); c.put(ok().msg(11, Proto()))
            assertNotNull(c.take()[20]); c.put(ok().msg(20, Proto().int(3, 2)))
            assertNotNull(c.take()[30])
            val d = MessageDigest.getInstance("SHA-256")
            val nonce = byteArrayOf(0x4F, 0xA1.toByte())
            for (k in listOf(c.session.peerCertificates[0].publicKey, x509(tv).publicKey)) mag(k as RSAPublicKey).forEach(d::update)
            d.update(nonce); val hash = d.digest()
            code = (byteArrayOf(hash[0]) + nonce).hex().uppercase(); shown += code
            c.put(ok().msg(31, Proto()))
            val secret = Proto.read(c.take()[40] as ByteArray)[1] as ByteArray
            c.put(if (secret.contentEquals(hash)) ok().msg(41, Proto().bytes(1, secret)) else Proto().int(1, 2).int(2, 402))
        }
        val remotePort = listen { c ->
            c.put(Proto().msg(1, Proto().int(1, 639).msg(2, Proto().text(1, "TV").text(2, "Test"))))
            assertNotNull(c.take()[1]); c.put(Proto().msg(2, Proto().int(1, 1)))
            assertNotNull(c.take()[2]); c.put(Proto().msg(40, Proto().int(1, 1)))
            c.put(Proto().msg(8, Proto().int(1, 5)))
            while (true) { val m = c.take()
                (m[10] as? ByteArray)?.let { val k = Proto.read(it); keys += (k[1] as Long) to (k[2] as Long) }
                (m[90] as? ByteArray)?.let { links += String(Proto.read(it)[1] as ByteArray) }
                (m[9] as? ByteArray)?.let { assertEquals(5L, Proto.read(it)[1]); keys += -1L to 0L }
            }
        }
    }

    @Test fun `android tv pairs by code and takes keys`() {
        val tv = FakeTv(); val cfg = DeviceConfig(HOST, tv.remotePort)
        problem(Problem.NEEDS_PAIRING) { AndroidTv(cfg).connect() }
        AndroidTv.pair(cfg, tv.pairingPort).use { p -> val c = tv.shown.poll(3, TimeUnit.SECONDS)!!
            problem(Problem.WRONG_CODE) { p.finish(if (c[5] == '0') c.dropLast(1) + "1" else c.dropLast(1) + "0") }
            p.finish(c.lowercase()) }
        AndroidTv(cfg).use { it.connect(); it.press(Key.VOL_UP); it.press(Key.YOUTUBE)
            val got = listOf(tv.keys.poll(3, TimeUnit.SECONDS), tv.keys.poll(3, TimeUnit.SECONDS))
            assertEquals(setOf<Any?>(-1L to 0L, 24L to 3L), got.toSet()) // ping answered, key pressed
            assertEquals("https://www.youtube.com", tv.links.poll(3, TimeUnit.SECONDS)) }
    }

    @Test fun `adb signature and key format`() {
        val id = Identity.create(); val pub = x509(id).publicKey as RSAPublicKey
        val token = ByteArray(20) { it.toByte() }
        val plain = java.math.BigInteger(1, AdbRemote.sign(id, token)).modPow(pub.publicExponent, pub.modulus).toByteArray()
        assertContentEquals(token, plain.copyOfRange(plain.size - 20, plain.size))
        val raw = java.util.Base64.getDecoder().decode(String(AdbRemote.publicKey(id)).substringBefore(' '))
        assertEquals(524, raw.size)
        assertEquals(pub.modulus, java.math.BigInteger(1, raw.copyOfRange(8, 264).reversedArray()))
        val one = java.math.BigInteger.ONE; val w = one.shiftLeft(32)
        assertEquals(w.subtract(pub.modulus.mod(w).modInverse(w)).toInt(), raw.le32(4))
        assertEquals(one.shiftLeft(4096).mod(pub.modulus), java.math.BigInteger(1, raw.copyOfRange(264, 520).reversedArray()))
        assertEquals(65537, raw.le32(520))
    }

    // ------------------------------------------------------------ sound

    @Test fun `upnp volume and playback`() {
        var volume = 30; val actions = CopyOnWriteArrayList<String>()
        val s = web { r -> val b = r.body.readUtf8(); val a = r.getHeader("SOAPACTION")!!.substringAfter('#').trim('"'); actions += r.path + " " + a
            Regex("<DesiredVolume>(\\d+)").find(b)?.let { volume = it.groupValues[1].toInt() }
            MockResponse().setBody("<x><CurrentVolume>$volume</CurrentVolume><CurrentMute>0</CurrentMute></x>") }
        val r = UpnpRenderer(DeviceConfig(HOST, s.port, mapOf("volume" to "/rc", "play" to "/av")))
        r.connect(); r.press(Key.VOL_UP); assertEquals(32, volume); r.level!!.set(55); assertEquals(55, r.level!!.get())
        r.press(Key.MUTE); r.press(Key.PLAY); assertTrue("/rc SetMute" in actions && "/av Play" in actions)
    }

    @Test fun `yamaha kodi and enigma2`() {
        val log = LinkedBlockingQueue<String>()
        val s = web { r -> val b = r.body.readUtf8(); log += r.path + b
            MockResponse().setBody(when { "jsonrpc" in r.path!! -> if ("Ping" in b) """{"id":1,"result":"pong"}""" else """{"id":1,"result":"OK"}"""
                else -> """{"response_code":0,"max_volume":161,"volume":80,"mute":false}""" }) }
        val cfg = DeviceConfig(HOST, s.port)
        fun last(): String { var l = ""; while (true) l = log.poll() ?: return l }
        YamahaMusicCast(cfg).use { it.connect(); assertEquals(49, it.level!!.get()); it.press(Key.MUTE); assertTrue(last().endsWith("setMute?enable=true"))
            it.level!!.set(50); assertTrue(last().endsWith("volume=80")) }
        Kodi(cfg).use { it.connect(); it.press(Key.UP); assertTrue("Input.Up" in last()); it.press(Key.N7); assertTrue("number7" in last()) }
        Enigma2(cfg).use { it.connect(); it.press(Key.N1); assertEquals("/api/remotecontrol?command=2", last()) }
    }

    @Test fun `denon and onkyo`() {
        val lines = LinkedBlockingQueue<String>()
        val ss = ServerSocket(0, 5, InetAddress.getByName(HOST)); cleanup += { ss.close() }
        thread(isDaemon = true) { runCatching { val c = ss.accept(); val b = StringBuilder()
            while (true) { val x = c.getInputStream().read(); if (x < 0) break; if (x != 13) { b.append(x.toChar()); continue }
                val l = b.toString(); b.clear(); lines += l
                when (l) { "PW?" -> c.getOutputStream().write("PWON\r".toByteArray()); "MV?" -> c.getOutputStream().write("MV455\rMVMAX 98\r".toByteArray()) } } } }
        DenonMarantz(DeviceConfig(HOST, ss.localPort)).use { it.connect(); it.press(Key.VOL_UP); assertEquals("MVUP", lines.poll(2, TimeUnit.SECONDS))
            it.press(Key.POWER); assertEquals("PW?", lines.poll(2, TimeUnit.SECONDS)); assertEquals("PWSTANDBY", lines.poll(2, TimeUnit.SECONDS))
            assertEquals(45, it.level!!.get()) }
        val on = ServerSocket(0, 5, InetAddress.getByName(HOST)); cleanup += { on.close() }
        thread(isDaemon = true) { runCatching { val c = on.accept(); while (true) { val h = c.getInputStream().exactly(16); val t = String(c.getInputStream().exactly(h[11].toInt())).trim(); lines += t
            if (t == "!1PWRQSTN") c.getOutputStream().write("ISCP".toByteArray() + byteArrayOf(0, 0, 0, 16, 0, 0, 0, 10, 1, 0, 0, 0) + "!1PWR00\u001a\r\n".toByteArray()) } } }
        lines.clear()
        OnkyoIscp(DeviceConfig(HOST, on.localPort)).use { it.connect(); it.press(Key.POWER)
            assertEquals("!1PWRQSTN", lines.poll(2, TimeUnit.SECONDS)); assertEquals("!1PWR01", lines.poll(2, TimeUnit.SECONDS)) }
    }

    // ------------------------------------------------------------ light

    @Test fun `http lamps`() {
        val log = LinkedBlockingQueue<String>(); var pressed = false
        val s = web { r -> val b = r.body.readUtf8(); val p = r.path!!; log += "${r.method} $p $b"
            MockResponse().setBody(when {
                p == "/api" -> if (pressed) """[{"success":{"username":"u1"}}]""" else """[{"error":{"type":101,"description":"link button not pressed"}}]"""
                p == "/api/u1/groups/0" -> """{"state":{"any_on":true},"action":{"bri":127}}"""
                p.startsWith("/api/u1") -> """[{"success":{}}]"""
                p == "/shelly" -> """{"type":"SHSW-1","mac":"X","auth":false}"""
                p == "/light/0" -> return@web MockResponse().setResponseCode(404)
                p.startsWith("/relay/0") -> """{"ison":false}"""
                "Dimmer" in p -> """{"Dimmer":40}"""
                else -> """{"POWER":"OFF"}"""
            }) }
        val cfg = DeviceConfig(HOST, s.port)
        fun last(): String { var l = ""; while (true) l = log.poll() ?: return l }
        problem(Problem.NEEDS_PAIRING) { HueBridge.pair(cfg).finish("") }
        pressed = true; HueBridge.pair(cfg).use { it.finish("") }
        HueBridge(cfg).use { it.connect(); it.press(Key.POWER); assertEquals("""PUT /api/u1/groups/0/action {"on":false}""", last()); assertEquals(50, it.level!!.get()) }
        Shelly(cfg).use { it.connect(); assertNull(it.level); it.press(Key.POWER); assertEquals("GET /relay/0?turn=on ", last()) }
        Tasmota(cfg).use { it.connect(); it.press(Key.BRIGHT_UP); assertEquals("GET /cm?cmnd=Dimmer+50 ", last()); it.press(Key.POWER); assertEquals("GET /cm?cmnd=Power+ON ", last()) }
    }

    private fun udpServer(answer: (ByteArray) -> ByteArray?): Int {
        val s = DatagramSocket(0, InetAddress.getByName(HOST)); cleanup += { s.close() }
        thread(isDaemon = true) { runCatching { while (true) { val p = DatagramPacket(ByteArray(2048), 2048); s.receive(p)
            answer(p.data.copyOf(p.length))?.let { s.send(DatagramPacket(it, it.size, p.socketAddress)) } } } }
        return s.localPort
    }

    @Test fun `udp and tcp lamps`() {
        val got = LinkedBlockingQueue<String>()
        val port = udpServer { val t = String(it); got += t
            (if ("getPilot" in t) """{"method":"getPilot","result":{"state":true,"dimming":70}}""" else """{"method":"setPilot","result":{"success":true}}""").toByteArray() }
        Wiz(DeviceConfig(HOST, port)).use { it.connect(); it.press(Key.POWER); it.press(Key.BRIGHT_DOWN); it.color(0xFF8000) }
        val all = got.toList(); assertTrue(all.any { "\"state\":false" in it } && all.any { "\"dimming\":60" in it } && all.any { "\"r\":255,\"g\":128,\"b\":0" in it }, all.toString())

        // LIFX documents its packets byte by byte: size, type at 32, payload from 36.
        var level = 32768
        val lifx = udpServer { r ->
            val type = r[32].toInt() and 255
            assertEquals(r.size, (r[0].toInt() and 255)); assertEquals(0x34, r[3].toInt())
            fun head(t: Int, n: Int) = ByteArray(36 + n).also { it[0] = (36 + n).toByte(); it[3] = 0x34; it[32] = t.toByte() }
            when (type) { 101 -> head(107, 52).also { it[40] = level.toByte(); it[41] = (level shr 8).toByte(); it[46] = -1; it[47] = -1 }
                102 -> { level = (r[41].toInt() and 255) or ((r[42].toInt() and 255) shl 8); head(45, 0) }
                117 -> head(45, 0); else -> null } }
        Lifx(DeviceConfig(HOST, lifx)).use { it.connect(); assertEquals(50, it.level!!.get()); it.level!!.set(80); assertEquals(52428, level); it.press(Key.POWER_OFF) }

        val ss = ServerSocket(0, 5, InetAddress.getByName(HOST)); cleanup += { ss.close() }; got.clear()
        thread(isDaemon = true) { runCatching { while (true) { val c = ss.accept(); val l = c.getInputStream().bufferedReader().readLine(); got += l
            c.getOutputStream().write(("""{"method":"props","params":{"power":"on"}}""" + "\r\n" + (if ("get_prop" in l) """{"id":1,"result":["on"]}""" else """{"id":1,"result":["ok"]}""") + "\r\n").toByteArray()) } } }
        Yeelight(DeviceConfig(HOST, ss.localPort)).use { it.connect(); it.press(Key.POWER) }
        assertTrue(got.any { """"method":"set_power","params":["off","smooth",300]""" in it }, got.toString())
    }

    // ------------------------------------------------------------ discovery

    @Test fun `neighbour list and parsers`() {
        val h = Lan.hosts("192.168.1.20", 24)
        assertEquals(253, h.size); assertTrue("192.168.1.1" in h && "192.168.1.20" !in h)
        assertEquals(253, Lan.hosts("10.1.2.3", 8).size)
        assertTrue(Lan.hosts("8.8.8.8", 24).isEmpty())
        // An mDNS answer with name compression: PTR, then SRV.
        val svc = Dns.query("_androidtvremote2._tcp.local")
        assertEquals(12 + 30 + 4, svc.size)
        val name = svc.copyOfRange(12, 42)
        val head = byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 1)
        val inst = byteArrayOf(5) + "Salon".toByteArray() + byteArrayOf(0xC0.toByte(), 12)
        val ptr = name + byteArrayOf(0, 12, 0, 1, 0, 0, 0, 10, 0, inst.size.toByte()) + inst
        val at = head.size + name.size + 10
        val srv = byteArrayOf(0xC0.toByte(), at.toByte(), 0, 33, 0, 1, 0, 0, 0, 10, 0, 9, 0, 0, 0, 0, 0x19, 0x42, 1, 'x'.code.toByte(), 0)
        val r = Dns.parse(head + ptr + srv)
        assertEquals("_androidtvremote2._tcp.local" to "Salon._androidtvremote2._tcp.local", r.pointers.single())
        assertEquals(6466, r.ports.values.single())
    }

    @Test fun `upnp description leads to a volume control`() {
        lateinit var s: MockWebServer
        s = web { MockResponse().setBody("""<root><device><friendlyName>Salon &amp; TV</friendlyName><manufacturer>Acme</manufacturer><serviceList>
            <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/av/ctl</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>rc/ctl</controlURL></service></serviceList></device></root>""") }
        val found = CopyOnWriteArrayList<Found>()
        Discovery.describe(HOST, mapOf("location" to "http://127.0.0.1:${s.port}/d/desc.xml")) { found += it }
        val f = found.single()
        assertEquals("Salon & TV", f.name); assertEquals(mapOf("volume" to "/d/rc/ctl", "play" to "/av/ctl"), f.creds)
        // A description on another machine is ignored.
        Discovery.describe(HOST, mapOf("location" to "http://192.168.1.9/desc.xml")) { fail() }
    }

    @Test fun `tasmota bridge sends raw infrared`() {
        var path = ""
        val s = web { path = java.net.URLDecoder.decode(it.path!!, "UTF-8"); MockResponse().setBody("""{"IRSend":"Done"}""") }
        TasmotaIr(DeviceConfig(HOST, s.port)).send(urc.core.ir.IrProtocol.encode("NEC", 4, 8)!!)
        assertTrue(path.startsWith("/cm?cmnd=IRsend 0,9000,4500,560,560,"), path)
    }

    @Test fun `driver table is complete`() {
        assertEquals(Driver.entries.size, Driver.entries.map { it.id }.distinct().size)
        for (d in Driver.entries) assertEquals(d.pairing == Pairing.CODE_ON_SCREEN || d.pairing == Pairing.PRESS_BUTTON, d.pair != null, d.name)
    }
}

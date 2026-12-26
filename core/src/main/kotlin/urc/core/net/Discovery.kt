package urc.core.net

import java.io.ByteArrayOutputStream
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A device seen on the network. [port] is where its driver should connect. */
data class Found(val driver: Driver, val host: String, val port: Int, val name: String, val creds: Map<String, String> = emptyMap()) {
    val id get() = "${driver.id}@$host:$port"
}

/** Finds devices in the person's own network with three gentle methods: SSDP, mDNS and a look at a few known ports. */
object Discovery {
    /** Blocks for about [ms] and calls [onFound] from several threads, at most once per device. */
    fun run(local: Inet4Address?, prefix: Int, ms: Int = 6000, onFound: (Found) -> Unit) {
        val seen = ConcurrentHashMap<String, Boolean>()
        val report = { f: Found -> if (seen.putIfAbsent(f.id, true) == null) onFound(f) }
        val pool = Executors.newFixedThreadPool(40)
        pool.execute { runCatching { ssdp(ms, "239.255.255.250", 1900, listOf("ssdp:all", "roku:ecp",
            "urn:schemas-upnp-org:device:MediaRenderer:1", "urn:lge-com:service:webos-second-screen:1",
            "urn:schemas-sony-com:service:ScalarWebAPI:1")) { a, h -> pool.execute { runCatching { describe(a, h, report) } } } } }
        pool.execute { runCatching { ssdp(ms, "239.255.255.250", 1982, listOf("wifi_bulb")) { a, h ->
            if (h["location"].orEmpty().startsWith("yeelight://"))
                report(Found(Driver.YEELIGHT, a.hostAddress!!, 55443, h["name"].orEmpty().ifEmpty { "Yeelight ${h["model"].orEmpty()}".trim() }))
        } } }
        pool.execute { runCatching { mdns(ms) { service, a, port, name ->
            when {
                service.startsWith("_androidtvremote2.") -> report(Found(Driver.ANDROID_TV, a, port, name))
                service.startsWith("_hue.") -> report(Found(Driver.HUE, a, 80, name))
                service.startsWith("_shelly.") -> report(Found(Driver.SHELLY, a, 80, name))
                service.startsWith("_xbmc-jsonrpc-h.") -> report(Found(Driver.KODI, a, port, name))
            }
        } } }
        for ((driver, q) in listOf(
            Driver.WIZ to """{"method":"getSystemConfig","params":{}}""".toByteArray(),
            Driver.LIFX to byteArrayOf(36, 0, 0, 0x34, 'u'.code.toByte(), 'r'.code.toByte(), 'c'.code.toByte(), '1'.code.toByte()) + ByteArray(24) + byteArrayOf(2, 0, 0, 0),
            Driver.ONKYO to OnkyoIscp.packet("ECNQSTN", 'x'),
        )) pool.execute { runCatching { broadcast(driver.port, q, ms) { a, r ->
            val text = String(r, Charsets.ISO_8859_1)
            when (driver) {
                Driver.WIZ -> if ("moduleName" in text) report(Found(driver, a, driver.port, "WiZ " + Regex("\"moduleName\":\"([^\"]*)").find(text)?.groupValues?.get(1).orEmpty()))
                Driver.LIFX -> if (r.size >= 36 && r[32].toInt() == 3) report(Found(driver, a, driver.port, "LIFX"))
                else -> Regex("ECN([^/]+)/(\\d{5})").find(text)?.let { report(Found(driver, a, it.groupValues[2].toInt(), it.groupValues[1])) }
            }
        } } }
        if (local != null) for (h in hosts(local, prefix)) pool.execute { runCatching { probe(h, report) } }
        // Tasks started by answers also have to finish, so the pool is only closed after the listening time.
        Thread.sleep(ms.toLong() + 300)
        pool.shutdown()
        pool.awaitTermination(4, TimeUnit.SECONDS)
        pool.shutdownNow()
    }

    /** Neighbours of this phone; large networks are cut down to the 254 addresses around it. */
    fun hosts(local: Inet4Address, prefix: Int): List<String> {
        if (!Lan.isLocal(local)) return emptyList()
        val p = prefix.coerceIn(24, 30)
        val ip = local.address.fold(0) { a, b -> a shl 8 or (b.toInt() and 255) }
        val mask = -1 shl (32 - p)
        return (((ip and mask) + 1) until ((ip and mask) or mask.inv())).filter { it != ip }
            .map { "${it ushr 24}.${it shr 16 and 255}.${it shr 8 and 255}.${it and 255}" }
    }

    private fun isOpen(host: String, port: Int, ms: Int = 700) =
        runCatching { Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress(host, port), ms) }; true }.getOrDefault(false)

    private fun web(host: String, port: Int, path: String): String? = runCatching {
        Http(DeviceConfig(host, port), timeoutMs = 1500).use { h -> h.get(path).takeIf { it.ok }?.body }
    }.getOrNull()

    /** Ports that belong to one kind of device, for those that stay silent on multicast. */
    internal fun probe(host: String, report: (Found) -> Unit) {
        if (isOpen(host, 6466)) report(Found(Driver.ANDROID_TV, host, 6466, "Android TV"))
        if (isOpen(host, 8001)) web(host, 8001, "/api/v2/")?.let { samsung(host, it, report) }
        if (isOpen(host, 3000) && isOpen(host, 3001)) report(Found(Driver.LG, host, 3001, "LG webOS TV"))
        if (isOpen(host, 8060)) web(host, 8060, "/query/device-info")?.let { report(Found(Driver.ROKU, host, 8060, xml(it, "user-device-name") ?: "Roku")) }
        if (isOpen(host, 1925)) web(host, 1925, "/1/system")?.let { report(Found(Driver.PHILIPS, host, 1925, "Philips TV")) }
        if (isOpen(host, 55000)) report(if (web(host, 55000, "/nrc/ddd.xml") != null) Found(Driver.PANASONIC, host, 55000, "Panasonic Viera")
            else Found(Driver.SAMSUNG_OLD, host, 55000, "Samsung TV"))
        if (isOpen(host, 7345)) report(Found(Driver.VIZIO, host, 7345, "Vizio"))
        if (isOpen(host, 5555)) report(Found(Driver.ADB, host, 5555, "Android (ADB)"))
        if (isOpen(host, 55443)) report(Found(Driver.YEELIGHT, host, 55443, "Yeelight"))
        if (isOpen(host, 60128)) report(Found(Driver.ONKYO, host, 60128, "Onkyo / Pioneer"))
        if (isOpen(host, 80)) {
            web(host, 80, "/shelly")?.takeIf { "\"mac\"" in it }?.let { report(Found(Driver.SHELLY, host, 80, "Shelly")) }
            web(host, 80, "/cm?cmnd=Status")?.takeIf { "FriendlyName" in it }?.let {
                report(Found(Driver.TASMOTA, host, 80, Regex("\"FriendlyName\":\\[\"([^\"]*)").find(it)?.groupValues?.get(1) ?: "Tasmota"))
            }
            web(host, 80, "/YamahaExtendedControl/v1/system/getDeviceInfo")?.takeIf { "model_name" in it }?.let {
                report(Found(Driver.YAMAHA, host, 80, "Yamaha " + Regex("\"model_name\":\"([^\"]*)").find(it)?.groupValues?.get(1).orEmpty()))
            }
            web(host, 80, "/api/statusinfo")?.takeIf { "inStandby" in it }?.let { report(Found(Driver.ENIGMA2, host, 80, "Enigma2")) }
        }
    }

    private fun samsung(host: String, info: String, report: (Found) -> Unit) {
        if ("\"device\"" !in info) return
        val name = Regex("\"name\"\\s*:\\s*\"([^\"]*)").find(info)?.groupValues?.get(1) ?: "Samsung TV"
        val mac = Regex("\"wifiMac\"\\s*:\\s*\"([0-9a-fA-F:]{17})").find(info)?.groupValues?.get(1)
        val secure = Regex("\"TokenAuthSupport\"\\s*:\\s*\"true").containsMatchIn(info)
        report(Found(Driver.SAMSUNG, host, if (secure) 8002 else 8001, name.replace("&quot;", "\""), mac?.let { mapOf("mac" to it) }.orEmpty()))
    }

    private fun xml(s: String, tag: String) =
        Regex("<$tag>([^<]*)</$tag>").find(s)?.groupValues?.get(1)?.replace("&amp;", "&")?.replace("&apos;", "'")?.replace("&quot;", "\"")

    /** Reads the description a UPnP device points to. The address must be the sender's own. */
    internal fun describe(from: InetAddress, headers: Map<String, String>, report: (Found) -> Unit) {
        val host = from.hostAddress!!
        val u = runCatching { URI(headers["location"] ?: return) }.getOrNull() ?: return
        if (u.scheme != "http" || u.host != host) return
        if (headers["st"] == "roku:ecp") {
            web(host, 8060, "/query/device-info")?.let { report(Found(Driver.ROKU, host, 8060, xml(it, "user-device-name") ?: "Roku")) }
            return
        }
        val port = if (u.port > 0) u.port else 80
        val body = web(host, port, u.rawPath.ifEmpty { "/" } + (u.rawQuery?.let { "?$it" } ?: "")) ?: return
        val name = xml(body, "friendlyName") ?: host
        val maker = (xml(body, "manufacturer") ?: "").lowercase()
        if ("webos-second-screen" in body || (maker.startsWith("lg") && isOpen(host, 3001))) report(Found(Driver.LG, host, 3001, name))
        if ("samsung" in maker && isOpen(host, 8001)) web(host, 8001, "/api/v2/")?.let { samsung(host, it, report) }
        if ("ScalarWebAPI" in body && "sony" in maker) report(Found(Driver.SONY, host, 80, name))
        if ("philips hue bridge" in body.lowercase()) { report(Found(Driver.HUE, host, 80, name)); return }
        if (("denon" in maker || "marantz" in maker) && isOpen(host, 23)) report(Found(Driver.DENON, host, 23, name))
        fun control(service: String): String? = body.split("<service>").drop(1).firstOrNull { "service:$service:" in it.substringBefore("</service>") }
            ?.let { xml(it, "controlURL") }?.let { c ->
                val r = URI("http://$host:$port").resolve(u.resolve(c))
                if (r.host == host) r.rawPath + (r.rawQuery?.let { "?$it" } ?: "") else null
            }
        val v = control("RenderingControl"); val p = control("AVTransport")
        if (v != null || p != null) report(Found(Driver.UPNP, host, port, name, buildMap {
            v?.let { put("volume", it) }; p?.let { put("play", it) }
        }))
    }

    private fun ssdp(ms: Int, group: String, port: Int, targets: List<String>, on: (InetAddress, Map<String, String>) -> Unit) {
        DatagramSocket().use { s ->
            val a = InetAddress.getByName(group)
            for (t in targets) {
                val q = "M-SEARCH * HTTP/1.1\r\nHOST: $group:$port\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $t\r\n\r\n".toByteArray()
                repeat(2) { s.send(DatagramPacket(q, q.size, a, port)) }
            }
            val done = HashSet<String>()
            receive(s, ms) { p ->
                val h = headers(String(p.data, 0, p.length))
                if (Lan.isLocal(p.address) && done.add(p.address.hostAddress + h["location"])) on(p.address, h)
            }
        }
    }

    internal fun headers(text: String): Map<String, String> = text.lineSequence().mapNotNull {
        val i = it.indexOf(':'); if (i < 0) null else it.substring(0, i).trim().lowercase() to it.substring(i + 1).trim()
    }.toMap()

    private fun broadcast(port: Int, q: ByteArray, ms: Int, on: (String, ByteArray) -> Unit) {
        DatagramSocket().use { s ->
            s.broadcast = true
            repeat(2) { s.send(DatagramPacket(q, q.size, InetAddress.getByName("255.255.255.255"), port)) }
            receive(s, ms) { if (Lan.isLocal(it.address)) on(it.address.hostAddress!!, it.data.copyOf(it.length)) }
        }
    }

    private fun receive(s: DatagramSocket, ms: Int, on: (DatagramPacket) -> Unit) {
        val end = System.currentTimeMillis() + ms
        while (true) {
            val left = (end - System.currentTimeMillis()).toInt()
            if (left <= 0) return
            s.soTimeout = left
            val p = DatagramPacket(ByteArray(9000), 9000)
            try { s.receive(p) } catch (_: SocketTimeoutException) { return }
            runCatching { on(p) }
        }
    }

    private fun mdns(ms: Int, on: (String, String, Int, String) -> Unit) {
        val services = listOf("_androidtvremote2._tcp.local", "_hue._tcp.local", "_shelly._tcp.local", "_xbmc-jsonrpc-h._tcp.local")
        DatagramSocket().use { s ->
            val g = InetAddress.getByName("224.0.0.251")
            for (n in services) { val q = Dns.query(n); repeat(2) { s.send(DatagramPacket(q, q.size, g, 5353)) } }
            receive(s, ms) { p ->
                if (!Lan.isLocal(p.address)) return@receive
                val r = Dns.parse(p.data.copyOf(p.length))
                for ((service, instance) in r.pointers) {
                    val port = r.ports[instance] ?: continue
                    on(service, p.address.hostAddress!!, port, instance.removeSuffix(".$service"))
                }
            }
        }
    }
}

/** The few parts of DNS that service discovery needs. */
internal object Dns {
    class Records(val pointers: List<Pair<String, String>>, val ports: Map<String, Int>)

    /** One PTR question that asks for a direct answer, so no multicast membership is needed. */
    fun query(name: String): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (l in name.split('.')) { o.write(l.length); o.write(l.toByteArray()) }
        o.write(byteArrayOf(0, 0, 12, 0x80.toByte(), 1))
        return o.toByteArray()
    }

    fun parse(b: ByteArray): Records {
        var i = 12
        fun u8(at: Int) = b[at].toInt() and 255
        fun u16(at: Int) = u8(at) shl 8 or u8(at + 1)
        fun name(start: Int): Pair<String, Int> {
            val parts = ArrayList<String>(); var p = start; var end = -1; var hops = 0
            while (true) {
                val n = u8(p)
                if (n == 0) { p++; break }
                if (n >= 0xC0) { if (end < 0) end = p + 2; p = u16(p) and 0x3FFF; if (++hops > 20) break; continue }
                parts += String(b, p + 1, n); p += 1 + n
            }
            return parts.joinToString(".") to (if (end >= 0) end else p)
        }
        val pointers = ArrayList<Pair<String, String>>(); val ports = HashMap<String, Int>()
        repeat(u16(4)) { i = name(i).second + 4 }
        repeat(u16(6) + u16(8) + u16(10)) {
            val (n, at) = name(i)
            val type = u16(at); val len = u16(at + 8); val data = at + 10
            if (type == 12) pointers += n to name(data).first
            if (type == 33) ports[n] = u16(data + 4)
            i = data + len
        }
        return Records(pointers, ports)
    }
}

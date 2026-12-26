package urc.core.net

import urc.core.sys.*

/** A device seen on the network. [port] is where its driver should connect. */
data class Found(val driver: Driver, val host: String, val port: Int, val name: String, val creds: Map<String, String> = emptyMap()) {
    val id get() = "${driver.id}@$host:$port"
}

/** Finds devices in the person's own network with three gentle methods: SSDP, mDNS and a look at a few known ports. */
object Discovery {
    /**
     * Blocks for about [ms] and calls [onFound] from several threads, at most once per device.
     * Without [everybody] (an iPhone app may not send to all at once) each neighbour is asked on its own.
     */
    fun run(local: String?, prefix: Int, everybody: Boolean = true, ms: Int = 8000, onFound: (Found) -> Unit) {
        val seen = HashSet<String>(); val lock = Lock()
        val report = { f: Found -> if (lock.with { seen.add(f.id) }) onFound(f) }
        val near = if (local == null) emptyList() else Lan.hosts(local, prefix)
        fun to(group: String) = if (everybody) listOf(group) else near
        val end = Sys.now() + ms
        val jobs = Inbox<() -> Unit>()
        var running = 0
        fun start(name: String, block: () -> Unit) {
            lock.with { running++ }
            Sys.thread(name) { try { runCatching(block) } finally { lock.with { running-- } } }
        }
        // Looking closely at a device that answered takes a few requests; a handful of workers share that.
        repeat(12) { start("look") { while (true) { val j = jobs.poll(200); if (j != null) runCatching(j) else if (Sys.now() > end) break } } }

        start("ssdp") { ssdp(ms, to("239.255.255.250"), 1900, listOf("ssdp:all", "roku:ecp",
            "urn:schemas-upnp-org:device:MediaRenderer:1", "urn:lge-com:service:webos-second-screen:1",
            "urn:schemas-sony-com:service:ScalarWebAPI:1").let { if (everybody) it else it.take(1) }) { a, h -> jobs.put { describe(a, h, report) } } }
        start("yeelight") { ssdp(ms, to("239.255.255.250"), 1982, listOf("wifi_bulb")) { a, h ->
            if (h["location"].orEmpty().startsWith("yeelight://"))
                report(Found(Driver.YEELIGHT, a, 55443, h["name"].orEmpty().ifEmpty { "Yeelight ${h["model"].orEmpty()}".trim() }))
        } }
        start("mdns") { mdns(ms, to("224.0.0.251")) { service, a, port, name ->
            when {
                service.startsWith("_androidtvremote2.") -> report(Found(Driver.ANDROID_TV, a, port, name))
                service.startsWith("_hue.") -> report(Found(Driver.HUE, a, 80, name))
                service.startsWith("_shelly.") -> report(Found(Driver.SHELLY, a, 80, name))
                service.startsWith("_valetudo.") -> report(Found(Driver.VALETUDO, a, 80, name))
                service.startsWith("_xbmc-jsonrpc-h.") -> report(Found(Driver.KODI, a, port, name))
            }
        } }
        for ((driver, q) in listOf(
            Driver.WIZ to """{"method":"getSystemConfig","params":{}}""".encodeToByteArray(),
            Driver.LIFX to byteArrayOf(36, 0, 0, 0x34) + "urc1".encodeToByteArray() + ByteArray(24) + byteArrayOf(2, 0, 0, 0),
            Driver.ONKYO to OnkyoIscp.packet("ECNQSTN", 'x'),
            Driver.ROOMBA to "irobotmcs".encodeToByteArray(),
            Driver.MI_VACUUM to "21310020".unhex() + ByteArray(28) { -1 },
        )) start("broadcast") { broadcast(if (driver == Driver.ROOMBA) 5678 else driver.port, to("255.255.255.255"), q, ms) { a, r ->
            val text = r.latin()
            when (driver) {
                Driver.WIZ -> if ("moduleName" in text) report(Found(driver, a, driver.port, "WiZ " + Regex("\"moduleName\":\"([^\"]*)").find(text)?.groupValues?.get(1).orEmpty()))
                Driver.LIFX -> if (r.size >= 36 && r[32].toInt() == 3) report(Found(driver, a, driver.port, "LIFX"))
                Driver.ROOMBA -> Roomba.info(text)?.let { (id, name) -> report(Found(driver, a, driver.port, name, mapOf("blid" to id))) }
                // Any Xiaomi device answers this, so it may also be a lamp or a plug.
                Driver.MI_VACUUM -> if (r.size == 32 && r.be16(0) == 0x2131) report(Found(driver, a, driver.port, "Xiaomi"))
                else -> Regex("ECN([^/]+)/(\\d{5})").find(text)?.let { report(Found(driver, a, it.groupValues[2].toInt(), it.groupValues[1])) }
            }
        } }
        start("ports") { Sys.openPorts(near, PORTS, 700) { h, p -> jobs.put { probe(h, p, report) } } }

        val last = end + 4000
        while (Sys.now() < last && lock.with { running } > 0) Sys.sleep(50)
    }

    /** Ports that belong to one kind of device, for those that stay silent when everybody is asked. */
    internal val PORTS = listOf(6466, 8001, 3001, 8060, 1925, 55000, 7345, 5555, 55443, 60128, 80)

    private fun isOpen(host: String, port: Int, ms: Int = 700) =
        try { Sys.connect(host, port, ms).close(); true } catch (_: IOException) { false }

    private fun web(host: String, port: Int, path: String): String? = runCatching {
        Http(DeviceConfig(host, port), timeoutMs = 1500).use { h -> h.get(path).takeIf { it.ok }?.body }
    }.getOrNull()

    internal fun probe(host: String, port: Int, report: (Found) -> Unit) {
        when (port) {
            6466 -> report(Found(Driver.ANDROID_TV, host, port, "Android TV"))
            8001 -> web(host, port, "/api/v2/")?.let { samsung(host, it, report) }
            3001 -> if (isOpen(host, 3000)) report(Found(Driver.LG, host, port, "LG webOS TV"))
            8060 -> web(host, port, "/query/device-info")?.let { report(Found(Driver.ROKU, host, port, xml(it, "user-device-name") ?: "Roku")) }
            1925 -> web(host, port, "/1/system")?.let { report(Found(Driver.PHILIPS, host, port, "Philips TV")) }
            55000 -> report(if (web(host, port, "/nrc/ddd.xml") != null) Found(Driver.PANASONIC, host, port, "Panasonic Viera")
                else Found(Driver.SAMSUNG_OLD, host, port, "Samsung TV"))
            7345 -> report(Found(Driver.VIZIO, host, port, "Vizio"))
            5555 -> report(Found(Driver.ADB, host, port, "Android (ADB)"))
            55443 -> report(Found(Driver.YEELIGHT, host, port, "Yeelight"))
            60128 -> report(Found(Driver.ONKYO, host, port, "Onkyo / Pioneer"))
            80 -> {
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
    internal fun describe(host: String, headers: Map<String, String>, report: (Found) -> Unit) {
        val u = Url.of(headers["location"] ?: return) ?: return
        if (u.host != host) return
        if (headers["st"] == "roku:ecp") {
            web(host, 8060, "/query/device-info")?.let { report(Found(Driver.ROKU, host, 8060, xml(it, "user-device-name") ?: "Roku")) }
            return
        }
        val port = u.port
        val body = web(host, port, u.path) ?: return
        val name = xml(body, "friendlyName") ?: host
        val maker = (xml(body, "manufacturer") ?: "").lowercase()
        if ("webos-second-screen" in body || (maker.startsWith("lg") && isOpen(host, 3001))) report(Found(Driver.LG, host, 3001, name))
        if ("samsung" in maker && isOpen(host, 8001)) web(host, 8001, "/api/v2/")?.let { samsung(host, it, report) }
        if ("ScalarWebAPI" in body && "sony" in maker) report(Found(Driver.SONY, host, 80, name))
        if ("philips hue bridge" in body.lowercase()) { report(Found(Driver.HUE, host, 80, name)); return }
        if (("denon" in maker || "marantz" in maker) && isOpen(host, 23)) report(Found(Driver.DENON, host, 23, name))
        fun control(service: String): String? = body.split("<service>").drop(1).firstOrNull { "service:$service:" in it.substringBefore("</service>") }
            ?.let { xml(it, "controlURL") }?.let { u.resolve(it) }?.takeIf { it.host == host }?.path
        val v = control("RenderingControl"); val p = control("AVTransport")
        if (v != null || p != null) report(Found(Driver.UPNP, host, port, name, buildMap {
            v?.let { put("volume", it) }; p?.let { put("play", it) }
        }))
    }

    private fun ssdp(ms: Int, to: List<String>, port: Int, targets: List<String>, on: (String, Map<String, String>) -> Unit) {
        Sys.datagram().use { s ->
            repeat(2) { for (t in targets) {
                val q = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:$port\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $t\r\n\r\n".encodeToByteArray()
                for (a in to) runCatching { s.send(q, a, port) }
            } }
            val done = HashSet<String>()
            receive(s, ms) { p ->
                val h = headers(p.data.decodeToString())
                if (done.add(p.host + h["location"])) on(p.host, h)
            }
        }
    }

    internal fun headers(text: String): Map<String, String> = text.lineSequence().mapNotNull {
        val i = it.indexOf(':'); if (i < 0) null else it.substring(0, i).trim().lowercase() to it.substring(i + 1).trim()
    }.toMap()

    private fun broadcast(port: Int, to: List<String>, q: ByteArray, ms: Int, on: (String, ByteArray) -> Unit) {
        Sys.datagram(broadcast = true).use { s ->
            repeat(2) { for (a in to) runCatching { s.send(q, a, port) } }
            receive(s, ms) { on(it.host, it.data) }
        }
    }

    private fun receive(s: Datagram, ms: Int, on: (Packet) -> Unit) {
        val end = Sys.now() + ms
        while (true) {
            val left = (end - Sys.now()).toInt()
            if (left <= 0) return
            val p = s.receive(left) ?: return
            if (Lan.isLocal(p.host)) runCatching { on(p) }
        }
    }

    private fun mdns(ms: Int, to: List<String>, on: (String, String, Int, String) -> Unit) {
        val services = listOf("_androidtvremote2._tcp.local", "_hue._tcp.local", "_shelly._tcp.local", "_valetudo._tcp.local", "_xbmc-jsonrpc-h._tcp.local")
        Sys.datagram().use { s ->
            repeat(2) { for (n in services) for (a in to) runCatching { s.send(Dns.query(n), a, 5353) } }
            receive(s, ms) { p ->
                val r = Dns.parse(p.data)
                for ((service, instance) in r.pointers) on(service, p.host, r.ports[instance] ?: continue, instance.removeSuffix(".$service"))
            }
        }
    }
}

/** An http address taken apart. */
internal class Url(val host: String, val port: Int, val path: String) {
    /** Follows a link found in the document at this address. */
    fun resolve(link: String): Url? = when {
        link.startsWith("http://") -> of(link)
        "://" in link || link.startsWith("//") -> null
        link.startsWith("/") -> Url(host, port, link)
        else -> Url(host, port, path.substringBefore('?').substringBeforeLast('/') + "/" + link)
    }
    companion object {
        fun of(s: String): Url? {
            val m = Regex("http://([0-9A-Za-z.\\-]+)(?::(\\d{1,5}))?(/[^\\s#]*)?").matchEntire(s.trim()) ?: return null
            return Url(m.groupValues[1], m.groupValues[2].toIntOrNull() ?: 80, m.groupValues[3].ifEmpty { "/" })
        }
    }
}

/** The few parts of DNS that service discovery needs. */
internal object Dns {
    class Records(val pointers: List<Pair<String, String>>, val ports: Map<String, Int>)

    /** One PTR question that asks for a direct answer, so no multicast membership is needed. */
    fun query(name: String): ByteArray {
        val o = Bytes()
        o.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (l in name.split('.')) { o.write(l.length); o.write(l.encodeToByteArray()) }
        o.write(byteArrayOf(0, 0, 12, 0x80.toByte(), 1))
        return o.done()
    }

    fun parse(b: ByteArray): Records {
        var i = 12
        fun u8(at: Int) = b.u8(at)
        fun u16(at: Int) = b.be16(at)
        fun name(start: Int): Pair<String, Int> {
            val parts = ArrayList<String>(); var p = start; var end = -1; var hops = 0
            while (true) {
                val n = u8(p)
                if (n == 0) { p++; break }
                if (n >= 0xC0) { if (end < 0) end = p + 2; p = u16(p) and 0x3FFF; if (++hops > 20) break; continue }
                parts += b.decodeToString(p + 1, p + 1 + n); p += 1 + n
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

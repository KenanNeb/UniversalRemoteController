package urc.core.net

import kotlinx.serialization.json.*
import urc.core.Key
import urc.core.Key.*
import java.net.Socket

/** Kodi media centre: JSON-RPC over its web server ("Allow remote control via HTTP"). */
class Kodi(private val cfg: DeviceConfig) : Remote {
    private val http = Http(cfg)
    override val keys: Set<Key> = INPUT.keys + ACTION.keys + setOf(POWER, PLAY_PAUSE, STOP)

    private fun rpc(method: String, params: JsonObject? = null): JsonElement? {
        val auth = cfg["user"]?.takeIf { it.isNotEmpty() }?.let { mapOf("Authorization" to okhttp3.Credentials.basic(it, cfg["password"].orEmpty())) }.orEmpty()
        val r = http.need(http.post("/jsonrpc", buildJsonObject {
            put("jsonrpc", "2.0"); put("id", 1); put("method", method); if (params != null) put("params", params)
        }.toString(), headers = auth))
        val o = r.json()
        o.at("error")?.let { throw RemoteException(Problem.REFUSED, o.text("error", "message")) }
        return o.at("result")
    }

    override fun connect() { if ((rpc("JSONRPC.Ping") as? JsonPrimitive)?.content != "pong") throw RemoteException(Problem.UNSUPPORTED) }

    private fun action(a: String) = rpc("Input.ExecuteAction", buildJsonObject { put("action", a) })

    override fun press(key: Key) {
        when (key) {
            in INPUT -> rpc("Input.${INPUT[key]}")
            in ACTION -> action(ACTION.getValue(key))
            POWER -> rpc("Input.ShowOSD").also { rpc("GUI.ActivateWindow", buildJsonObject { put("window", "shutdownmenu") }) }
            PLAY_PAUSE -> action("playpause")
            STOP -> action("stop")
            else -> throw RemoteException(Problem.UNSUPPORTED, key.name)
        }
    }

    override val level = Level(Level.Kind.VOLUME,
        get = { rpc("Application.GetProperties", buildJsonObject { putJsonArray("properties") { add("volume") } }).text("volume")?.toInt() },
        set = { rpc("Application.SetVolume", buildJsonObject { put("volume", it.coerceIn(0, 100)) }) })

    override fun close() = http.close()

    companion object {
        private val INPUT = mapOf(UP to "Up", DOWN to "Down", LEFT to "Left", RIGHT to "Right", OK to "Select", BACK to "Back",
            HOME to "Home", MENU to "ContextMenu", INFO to "Info")
        private val ACTION = mapOf(VOL_UP to "volumeup", VOL_DOWN to "volumedown", MUTE to "mute", NEXT to "skipnext",
            PREV to "skipprevious", FORWARD to "stepforward", REWIND to "stepback", SUBTITLE to "showsubtitles", AUDIO to "audionextlanguage",
            ASPECT to "aspectratio", SETTINGS to "osd", EXIT to "fullscreen") + Key.digits.mapIndexed { i, k -> k to "number$i" }
    }
}

/** Satellite receivers with Enigma2 (Dreambox, VU+, Zgemma, Octagon …) through OpenWebif. */
class Enigma2(private val cfg: DeviceConfig) : MappedRemote<Int>(KEYS) {
    private val http = Http(cfg)
    private fun auth() = cfg["user"]?.takeIf { it.isNotEmpty() }?.let { mapOf("Authorization" to okhttp3.Credentials.basic(it, cfg["password"].orEmpty())) }.orEmpty()
    override fun connect() { http.need(http.get("/api/statusinfo", auth())) }
    override fun send(v: Int) { http.need(http.get("/api/remotecontrol?command=$v", auth())) }
    override fun close() = http.close()

    companion object {
        /** Linux input event numbers. */
        val KEYS: Map<Key, Int> = mapOf(
            POWER to 116, UP to 103, DOWN to 108, LEFT to 105, RIGHT to 106, OK to 352, BACK to 174, EXIT to 174, MENU to 139,
            INFO to 358, GUIDE to 365, VOL_UP to 115, VOL_DOWN to 114, MUTE to 113, CH_UP to 402, CH_DOWN to 403, RED to 398,
            GREEN to 399, YELLOW to 400, BLUE to 401, PLAY to 207, PAUSE to 119, STOP to 128, REWIND to 168, FORWARD to 208,
            RECORD to 167, TELETEXT to 388, AUDIO to 392, SUBTITLE to 370, N0 to 11,
        ) + Key.digits.drop(1).mapIndexed { i, k -> k to 2 + i }
    }
}

/** Any UPnP/DLNA player: most smart TVs, network speakers and receivers (Sonos, Bose, HEOS, soundbars …). */
class UpnpRenderer(cfg: DeviceConfig) : Remote {
    private val http = Http(cfg)
    private val volumeUrl = cfg["volume"]
    private val playUrl = cfg["play"]
    private var last: Int? = null

    override val keys: Set<Key> = buildSet {
        if (volumeUrl != null) addAll(listOf(VOL_UP, VOL_DOWN, MUTE))
        if (playUrl != null) addAll(listOf(PLAY, PAUSE, STOP, NEXT, PREV))
    }

    private fun soap(path: String, service: String, action: String, args: String): String {
        val urn = "urn:schemas-upnp-org:service:$service:1"
        val r = http.post(path, """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$urn"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>""",
            "text/xml; charset=utf-8", mapOf("SOAPACTION" to "\"$urn#$action\""))
        return http.need(r).body
    }

    private fun value(xml: String, tag: String) = Regex("<$tag>([^<]*)</$tag>").find(xml)?.groupValues?.get(1)
    private fun master(action: String, more: String = "") =
        soap(volumeUrl ?: throw RemoteException(Problem.UNSUPPORTED), "RenderingControl", action, "<Channel>Master</Channel>$more")
    private fun volume() = value(master("GetVolume"), "CurrentVolume")?.toIntOrNull()
    private fun volume(v: Int) { master("SetVolume", "<DesiredVolume>${v.coerceIn(0, 100)}</DesiredVolume>"); last = v }

    override fun connect() { if (volumeUrl != null) last = volume() }

    override fun press(key: Key) {
        val av = playUrl
        when (key) {
            VOL_UP -> volume((volume() ?: 0) + 2)
            VOL_DOWN -> volume((volume() ?: 0) - 2)
            MUTE -> {
                val on = value(master("GetMute"), "CurrentMute").let { it == "1" || it.equals("true", true) }
                master("SetMute", "<DesiredMute>${if (on) 0 else 1}</DesiredMute>")
            }
            PLAY -> soap(av!!, "AVTransport", "Play", "<Speed>1</Speed>")
            PAUSE -> soap(av!!, "AVTransport", "Pause", "")
            STOP -> soap(av!!, "AVTransport", "Stop", "")
            NEXT -> soap(av!!, "AVTransport", "Next", "")
            PREV -> soap(av!!, "AVTransport", "Previous", "")
            else -> throw RemoteException(Problem.UNSUPPORTED, key.name)
        }
    }

    override val level = if (volumeUrl != null) Level(Level.Kind.VOLUME, { volume() }, { volume(it) }) else null
    override fun close() = http.close()
}

/** Yamaha MusicCast receivers, soundbars and speakers. */
class YamahaMusicCast(cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private val http = Http(cfg)
    private var max = 100

    private fun call(path: String): JsonElement {
        val o = http.need(http.get("/YamahaExtendedControl/v1/$path")).json()
        if (o.text("response_code") != "0") throw RemoteException(Problem.REFUSED, "code ${o.text("response_code")}")
        return o
    }
    override fun connect() { max = call("main/getStatus").text("max_volume")?.toIntOrNull() ?: 100 }
    override fun send(v: String) {
        call(if (v == "MUTE") "main/setMute?enable=${call("main/getStatus").text("mute") != "true"}" else v)
    }
    override val level = Level(Level.Kind.VOLUME,
        { call("main/getStatus").text("volume")?.toIntOrNull()?.let { it * 100 / max } },
        { call("main/setVolume?volume=${it.coerceIn(0, 100) * max / 100}") })
    override fun close() = http.close()

    companion object {
        val KEYS: Map<Key, String> = mapOf(
            POWER to "main/setPower?power=toggle", POWER_ON to "main/setPower?power=on", POWER_OFF to "main/setPower?power=standby",
            VOL_UP to "main/setVolume?volume=up&step=2", VOL_DOWN to "main/setVolume?volume=down&step=2", MUTE to "MUTE",
            PLAY_PAUSE to "netusb/setPlayback?playback=play_pause", STOP to "netusb/setPlayback?playback=stop",
            NEXT to "netusb/setPlayback?playback=next", PREV to "netusb/setPlayback?playback=previous",
            HDMI1 to "main/setInput?input=hdmi1", HDMI2 to "main/setInput?input=hdmi2", HDMI3 to "main/setInput?input=hdmi3",
            HDMI4 to "main/setInput?input=hdmi4", BLUETOOTH to "main/setInput?input=bluetooth",
        )
    }
}

/** Line-based control of Denon and Marantz receivers (port 23). Only one program at a time may be connected. */
class DenonMarantz(private val cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private var sock: Socket? = null

    override fun connect() { if (sock?.isClosed != false) sock = tcp(cfg) }

    private fun line(s: String) = io {
        val o = sock ?: throw RemoteException(Problem.UNREACHABLE)
        o.getOutputStream().apply { write("$s\r".toByteArray()); flush() }
    }

    /** Asks for a state and returns the first matching answer. */
    private fun ask(question: String, prefix: String): String? = io {
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        val i = s.getInputStream()
        while (i.available() > 0) i.read()
        line(question)
        s.soTimeout = 1500
        val b = StringBuilder()
        try {
            while (true) {
                val c = i.read()
                if (c < 0) throw java.io.EOFException()
                if (c == '\r'.code) { if (b.startsWith(prefix)) return b.removePrefix(prefix).toString(); b.clear() } else b.append(c.toChar())
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (e: java.net.SocketTimeoutException) { null }
    }

    override fun send(v: String) {
        when (v) {
            "PW" -> line(if (ask("PW?", "PW") == "ON") "PWSTANDBY" else "PWON")
            "MU" -> line(if (ask("MU?", "MU") == "ON") "MUOFF" else "MUON")
            else -> line(v)
        }
    }

    override val level = Level(Level.Kind.VOLUME,
        { ask("MV?", "MV")?.takeIf { it.firstOrNull()?.isDigit() == true }?.take(2)?.toInt()?.coerceAtMost(98)?.let { it * 100 / 98 } },
        { line("MV%02d".format(it.coerceIn(0, 100) * 98 / 100)) })

    override fun close() { sock?.close(); sock = null }

    companion object {
        val KEYS: Map<Key, String> = mapOf(
            POWER to "PW", POWER_ON to "PWON", POWER_OFF to "PWSTANDBY", VOL_UP to "MVUP", VOL_DOWN to "MVDOWN", MUTE to "MU",
            UP to "MNCUP", DOWN to "MNCDN", LEFT to "MNCLT", RIGHT to "MNCRT", OK to "MNENT", BACK to "MNRTN", SETTINGS to "MNOPT",
            INFO to "MNINF", MENU to "MNMEN ON", EXIT to "MNMEN OFF", BLUETOOTH to "SIBT",
        )
    }
}

/** Onkyo, Integra and newer Pioneer receivers: eISCP on port 60128. */
class OnkyoIscp(private val cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private var sock: Socket? = null
    override fun connect() { if (sock?.isClosed != false) sock = tcp(cfg) }

    override fun send(v: String) = io {
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        val i = s.getInputStream()
        while (i.available() > 0) i.read() // the receiver reports every change; nobody reads that here
        if (v == "PWR") {
            s.getOutputStream().write(packet("PWRQSTN"))
            val on = answer(s, "PWR") == "01"
            s.getOutputStream().write(packet(if (on) "PWR00" else "PWR01"))
        } else s.getOutputStream().write(packet(v))
        s.getOutputStream().flush()
    }

    private fun answer(s: Socket, cmd: String): String? {
        s.soTimeout = 2000
        try {
            repeat(20) {
                val h = s.getInputStream().exactly(16)
                val n = (8..11).fold(0) { a, k -> a shl 8 or (h[k].toInt() and 0xFF) }
                val t = String(s.getInputStream().exactly(n), Charsets.ISO_8859_1)
                if (t.startsWith("!1$cmd")) return t.drop(5).takeWhile { it.isLetterOrDigit() }
            }
        } catch (_: java.net.SocketTimeoutException) {}
        return null
    }

    override fun close() { sock?.close(); sock = null }

    companion object {
        fun packet(cmd: String, unit: Char = '1'): ByteArray {
            val d = "!$unit$cmd\r\n".toByteArray()
            return "ISCP".toByteArray() + byteArrayOf(0, 0, 0, 16, 0, 0, 0, d.size.toByte(), 1, 0, 0, 0) + d
        }
        val KEYS: Map<Key, String> = mapOf(
            POWER to "PWR", POWER_ON to "PWR01", POWER_OFF to "PWR00", VOL_UP to "MVLUP", VOL_DOWN to "MVLDOWN", MUTE to "AMTTG",
            SOURCE to "SLIUP", UP to "OSDUP", DOWN to "OSDDOWN", LEFT to "OSDLEFT", RIGHT to "OSDRIGHT", OK to "OSDENTER",
            BACK to "OSDEXIT", HOME to "OSDHOME", MENU to "OSDMENU", PLAY to "NTCPLAY", PAUSE to "NTCPAUSE", STOP to "NTCSTOP",
            NEXT to "NTCTRUP", PREV to "NTCTRDN",
        )
    }
}

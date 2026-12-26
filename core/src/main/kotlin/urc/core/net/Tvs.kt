package urc.core.net

import kotlinx.serialization.json.*
import urc.core.Key
import urc.core.Key.*
import java.net.Socket
import java.net.URLEncoder
import java.util.Base64

const val APP_NAME = "Universal Pult"
private fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
private fun digits(f: (Int) -> String) = Key.digits.mapIndexed { i, k -> k to f(i) }

/** Samsung sets from 2016 on (Tizen). Port 8002 asks for permission on the TV once and hands out a token. */
class SamsungTizen(private val cfg: DeviceConfig, private val acceptMs: Long = 40_000) : MappedRemote<String>(KEYS) {
    private val http = Http(cfg, if (cfg.port == 8002) "https" else "http")
    private var ws: Socket2? = null

    override fun connect() {
        if (ws?.open == true) return
        val name = URLEncoder.encode(b64(APP_NAME.toByteArray()), "UTF-8")
        val token = cfg["token"]?.let { "&token=$it" }.orEmpty()
        val s = Socket2(http, "/api/v2/channels/samsung.remote.control?name=$name$token")
        val end = System.currentTimeMillis() + acceptMs
        while (true) {
            val left = end - System.currentTimeMillis()
            val m = (if (left > 0) s.read(left) else null) ?: run { s.close(); throw RemoteException(Problem.NEEDS_PAIRING) }
            val o = Json.parseToJsonElement(m)
            when (o.text("event")) {
                "ms.channel.connect" -> { o.text("data", "token")?.let { cfg["token"] = it }; ws = s; return }
                "ms.channel.unauthorized", "ms.channel.timeOut" -> { s.close(); throw RemoteException(Problem.NEEDS_PAIRING) }
            }
        }
    }

    override fun send(v: String) {
        val s = ws ?: throw RemoteException(Problem.UNREACHABLE)
        s.drain()
        s.send(buildJsonObject {
            put("method", "ms.remote.control")
            putJsonObject("params") {
                put("Cmd", "Click"); put("DataOfCmd", v); put("Option", "false"); put("TypeOfRemote", "SendRemoteKey")
            }
        }.toString())
    }

    override fun close() { ws?.close(); http.close() }

    companion object {
        val KEYS: Map<Key, String> = mapOf(
            POWER to "KEY_POWER", SOURCE to "KEY_SOURCE", UP to "KEY_UP", DOWN to "KEY_DOWN", LEFT to "KEY_LEFT",
            RIGHT to "KEY_RIGHT", OK to "KEY_ENTER", BACK to "KEY_RETURN", EXIT to "KEY_EXIT", HOME to "KEY_HOME",
            MENU to "KEY_MENU", SETTINGS to "KEY_TOOLS", INFO to "KEY_INFO", GUIDE to "KEY_GUIDE", VOL_UP to "KEY_VOLUP",
            VOL_DOWN to "KEY_VOLDOWN", MUTE to "KEY_MUTE", CH_UP to "KEY_CHUP", CH_DOWN to "KEY_CHDOWN",
            RED to "KEY_RED", GREEN to "KEY_GREEN", YELLOW to "KEY_YELLOW", BLUE to "KEY_BLUE", PLAY to "KEY_PLAY",
            PAUSE to "KEY_PAUSE", STOP to "KEY_STOP", REWIND to "KEY_REWIND", FORWARD to "KEY_FF", RECORD to "KEY_REC",
            TELETEXT to "KEY_TTX_MIX", SUBTITLE to "KEY_CAPTION", ASPECT to "KEY_ASPECT", SLEEP to "KEY_SLEEP",
        ) + digits { "KEY_$it" }
    }
}

/** Samsung sets of roughly 2010 to 2013: a small binary protocol on port 55000. */
class SamsungLegacy(private val cfg: DeviceConfig) : MappedRemote<String>(SamsungTizen.KEYS) {
    private var sock: Socket? = null

    private fun str(s: ByteArray) = byteArrayOf(s.size.toByte(), (s.size shr 8).toByte()) + s
    private fun str64(s: String) = str(b64(s.toByteArray()).toByteArray())
    private fun packet(payload: ByteArray) = byteArrayOf(0) + str("urc.app".toByteArray()) + str(payload)

    override fun connect() = io {
        if (sock?.isClosed == false) return
        val s = tcp(cfg)
        s.soTimeout = 40_000
        s.getOutputStream().write(packet(byteArrayOf(0x64, 0) + str64("Android") + str64(cfg["id"] ?: APP_NAME) + str64(APP_NAME)))
        while (true) {
            val r = read(s)
            if (r.contentEquals(byteArrayOf(0x64, 0, 1, 0))) break
            if (r.isEmpty() || r[0].toInt() == 0x65 || r.contentEquals(byteArrayOf(0x64, 0, 0, 0))) {
                s.close(); throw RemoteException(Problem.NEEDS_PAIRING)
            }
        }
        s.soTimeout = 4000
        sock = s
    }

    private fun read(s: Socket): ByteArray {
        val d = java.io.DataInputStream(s.getInputStream())
        d.readByte()
        fun len() = d.readUnsignedByte() or (d.readUnsignedByte() shl 8)
        d.readFully(ByteArray(len()))
        return ByteArray(len()).also { d.readFully(it) }
    }

    override fun send(v: String) = io {
        val s = sock ?: throw RemoteException(Problem.UNREACHABLE)
        s.getOutputStream().write(packet(byteArrayOf(0, 0, 0) + str64(v)))
    }

    override fun close() { sock?.close(); sock = null }
}

/** LG webOS sets (2014 on). The TV shows a question once and then returns a client key. */
class LgWebOs(private val cfg: DeviceConfig, private val acceptMs: Long = 60_000) : Remote {
    private val http = Http(cfg, if (cfg.port == 3001) "https" else "http")
    private var ws: Socket2? = null
    private var input: Socket2? = null
    private var id = 0

    override val keys: Set<Key> = BUTTONS.keys + setOf(POWER, POWER_OFF, HDMI1, HDMI2, HDMI3, HDMI4, YOUTUBE, PRIME)

    override fun connect() {
        if (ws?.open == true && input?.open == true) return
        close0()
        val s = Socket2(http, "/")
        val reg = Json.parseToJsonElement(LgManifest.JSON).jsonObject
        val payload = JsonObject(reg + (cfg["key"]?.let { mapOf("client-key" to JsonPrimitive(it)) } ?: emptyMap()))
        s.send(buildJsonObject { put("type", "register"); put("id", "register_0"); put("payload", payload) }.toString())
        val end = System.currentTimeMillis() + acceptMs
        while (true) {
            val left = end - System.currentTimeMillis()
            val m = (if (left > 0) s.read(left) else null) ?: run { s.close(); throw RemoteException(Problem.NEEDS_PAIRING) }
            val o = Json.parseToJsonElement(m)
            if (o.text("type") == "registered") { o.text("payload", "client-key")?.let { cfg["key"] = it }; break }
            if (o.text("type") == "error") { s.close(); throw RemoteException(Problem.NEEDS_PAIRING, o.text("error")) }
        }
        ws = s
        runCatching {
            // Lets a switched-off TV be woken later.
            (request("com.webos.service.connectionmanager/getinfo") ?: return@runCatching).let {
                (it.text("wiredInfo", "macAddress") ?: it.text("wifiInfo", "macAddress"))?.let { mac -> cfg["mac"] = mac }
            }
        }
        // Arrow keys go through a second socket whose address the TV gives out. Only its path is used, so that
        // the reply cannot send us to another machine.
        val path = request("com.webos.service.networkinput/getPointerInputSocket").text("socketPath")
            ?: throw RemoteException(Problem.REFUSED)
        val p = path.substringAfter("://").let { "/" + it.substringAfter('/', "") }
        input = Socket2(http, p)
    }

    private fun request(uri: String, payload: JsonObject? = null): JsonElement? {
        val s = ws ?: throw RemoteException(Problem.UNREACHABLE)
        val my = "r${++id}"
        s.send(buildJsonObject {
            put("id", my); put("type", "request"); put("uri", "ssap://$uri"); if (payload != null) put("payload", payload)
        }.toString())
        val end = System.currentTimeMillis() + 4000
        while (true) {
            val o = Json.parseToJsonElement(s.read(maxOf(1, end - System.currentTimeMillis())) ?: return null)
            if (o.text("id") == my) return if (o.text("type") == "error") throw RemoteException(Problem.REFUSED, o.text("error")) else o.at("payload")
        }
    }

    override fun press(key: Key) {
        when (key) {
            POWER, POWER_OFF -> request("system/turnOff")
            HDMI1, HDMI2, HDMI3, HDMI4 ->
                request("tv/switchInput", buildJsonObject { put("inputId", "HDMI_" + key.name.last()) })
            YOUTUBE -> request("system.launcher/launch", buildJsonObject { put("id", "youtube.leanback.v4") })
            PRIME -> request("system.launcher/launch", buildJsonObject { put("id", "amazon") })
            else -> {
                val b = BUTTONS[key] ?: throw RemoteException(Problem.UNSUPPORTED, key.name)
                val s = input ?: throw RemoteException(Problem.UNREACHABLE)
                s.drain()
                s.send("type:button\nname:$b\n\n")
            }
        }
    }

    private fun close0() { input?.close(); ws?.close(); input = null; ws = null }
    override fun close() { close0(); http.close() }

    companion object {
        val BUTTONS: Map<Key, String> = mapOf(
            UP to "UP", DOWN to "DOWN", LEFT to "LEFT", RIGHT to "RIGHT", OK to "ENTER", BACK to "BACK", EXIT to "EXIT",
            HOME to "HOME", MENU to "MENU", SETTINGS to "QMENU", INFO to "INFO", GUIDE to "GUIDE", SOURCE to "INPUT_HUB",
            VOL_UP to "VOLUMEUP", VOL_DOWN to "VOLUMEDOWN", MUTE to "MUTE", CH_UP to "CHANNELUP", CH_DOWN to "CHANNELDOWN",
            RED to "RED", GREEN to "GREEN", YELLOW to "YELLOW", BLUE to "BLUE", PLAY to "PLAY", PAUSE to "PAUSE",
            STOP to "STOP", REWIND to "REWIND", FORWARD to "FASTFORWARD", RECORD to "RECORD", NETFLIX to "NETFLIX",
            APPS to "MYAPPS", TELETEXT to "TELETEXT", SUBTITLE to "CC", ASPECT to "ASPECT_RATIO", AUDIO to "SAP",
        ) + digits { "$it" }
    }
}

/** Roku players and Roku TVs: documented External Control Protocol, no pairing. */
class Roku(cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private val http = Http(cfg)
    override fun connect() { http.need(http.get("/query/device-info")) }
    override fun send(v: String) { http.need(http.post(v)) }
    override fun close() = http.close()

    companion object {
        val KEYS: Map<Key, String> = mapOf(
            POWER to "Power", UP to "Up", DOWN to "Down", LEFT to "Left", RIGHT to "Right", OK to "Select", BACK to "Back",
            HOME to "Home", SETTINGS to "Info", VOL_UP to "VolumeUp", VOL_DOWN to "VolumeDown", MUTE to "VolumeMute",
            CH_UP to "ChannelUp", CH_DOWN to "ChannelDown", PLAY_PAUSE to "Play", REWIND to "Rev", FORWARD to "Fwd",
            HDMI1 to "InputHDMI1", HDMI2 to "InputHDMI2", HDMI3 to "InputHDMI3", HDMI4 to "InputHDMI4",
        ).mapValues { "/keypress/${it.value}" } + mapOf(
            NETFLIX to "/launch/12", YOUTUBE to "/launch/837", PRIME to "/launch/13",
        ) + digits { "/keypress/Lit_$it" }
    }
}

/** Sony Bravia (2013 on): the TV shows a four-digit code; keys are the infrared codes wrapped in base64. */
class SonyBravia(private val cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private val http = Http(cfg)

    private fun auth(): Map<String, String> = cfg["psk"]?.let { mapOf("X-Auth-PSK" to it) }
        ?: cfg["cookie"]?.let { mapOf("Cookie" to it) } ?: emptyMap()

    override fun connect() {
        if (auth().isEmpty()) throw RemoteException(Problem.NEEDS_PAIRING)
        // The cookie lasts two weeks; the TV renews it for a known client.
        val r = register(http, id(cfg), auth())
        if (r.code == 401 || r.code == 403) { if (cfg["psk"] == null) throw RemoteException(Problem.NEEDS_PAIRING) } else cookie(r)
    }

    private fun cookie(r: Http.Reply) = keep(cfg, r)

    override fun send(v: String) {
        val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:X_SendIRCC xmlns:u="urn:schemas-sony-com:service:IRCC:1"><IRCCCode>$v</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>"""
        http.need(http.post("/sony/ircc", body, "text/xml; charset=UTF-8",
            auth() + ("SOAPACTION" to "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\"")))
    }

    override fun close() = http.close()

    companion object {
        private fun id(cfg: DeviceConfig) = cfg["id"] ?: ("urc:" + java.util.UUID.randomUUID()).also { cfg["id"] = it }
        private fun register(http: Http, id: String, headers: Map<String, String>): Http.Reply =
            http.post("/sony/accessControl", buildJsonObject {
                put("method", "actRegister"); put("id", 1); put("version", "1.0")
                putJsonArray("params") {
                    addJsonObject { put("clientid", id); put("nickname", APP_NAME); put("level", "private") }
                    addJsonArray { addJsonObject { put("value", "yes"); put("function", "WOL") } }
                }
            }.toString(), headers = headers)
        private fun keep(cfg: DeviceConfig, r: Http.Reply) {
            r.headers.values("Set-Cookie").firstOrNull { it.startsWith("auth=") }?.let { cfg["cookie"] = it.substringBefore(';') }
        }

        fun pair(cfg: DeviceConfig): CodePairing {
            val http = Http(cfg)
            val id = id(cfg)
            val r = register(http, id, emptyMap()) // makes the code appear
            if (r.ok) keep(cfg, r)
            return object : CodePairing {
                override fun finish(code: String) {
                    val a = register(http, id, mapOf("Authorization" to "Basic " + b64(":${code.trim()}".toByteArray())))
                    keep(cfg, a)
                    if (!a.ok || cfg["cookie"] == null) throw RemoteException(Problem.WRONG_CODE)
                }
                override fun close() = http.close()
            }
        }

        private fun ircc(category: Int, device: Int, command: Int) =
            b64(byteArrayOf(0, 0, 0, category.toByte(), 0, 0, 0, device.toByte(), 0, 0, 0, command.toByte(), 3))
        val KEYS: Map<Key, String> = (mapOf(
            POWER to 0x15, POWER_ON to 0x2E, POWER_OFF to 0x2F, SOURCE to 0x25, VOL_UP to 0x12, VOL_DOWN to 0x13, MUTE to 0x14,
            CH_UP to 0x10, CH_DOWN to 0x11, UP to 0x74, DOWN to 0x75, LEFT to 0x34, RIGHT to 0x33, OK to 0x65, HOME to 0x60,
            INFO to 0x3A, N0 to 9,
        ) + Key.digits.drop(1).mapIndexed { i, k -> k to i }).mapValues { ircc(1, 1, it.value) } + mapOf(
            BACK to 0x23, SETTINGS to 0x36, RED to 0x25, GREEN to 0x26, YELLOW to 0x27, BLUE to 0x24, PLAY to 0x1A,
            PAUSE to 0x19, STOP to 0x18, REWIND to 0x1B, FORWARD to 0x1C, SUBTITLE to 0x28,
        ).mapValues { ircc(2, 0x97, it.value) } + mapOf(
            HDMI1 to ircc(2, 0x1A, 0x5A), HDMI2 to ircc(2, 0x1A, 0x5B), HDMI3 to ircc(2, 0x1A, 0x5C), HDMI4 to ircc(2, 0x1A, 0x5D),
            GUIDE to ircc(2, 0xA4, 0x5B), NETFLIX to ircc(2, 0x1A, 0x7C),
        )
    }
}

/** Philips sets with the open JointSpace interface (roughly 2010 to 2015, port 1925). */
class PhilipsJointSpace(cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private val http = Http(cfg)
    private var version = 1

    override fun connect() {
        for (v in listOf(6, 5, 1)) {
            val r = http.get("/$v/system")
            if (r.ok) { version = v; return }
        }
        throw RemoteException(Problem.UNSUPPORTED)
    }

    override fun send(v: String) { http.need(http.post("/$version/input/key", """{"key":"$v"}""")) }
    override fun close() = http.close()

    companion object {
        val KEYS: Map<Key, String> = mapOf(
            POWER to "Standby", SOURCE to "Source", UP to "CursorUp", DOWN to "CursorDown", LEFT to "CursorLeft",
            RIGHT to "CursorRight", OK to "Confirm", BACK to "Back", HOME to "Home", SETTINGS to "Options", INFO to "Info",
            VOL_UP to "VolumeUp", VOL_DOWN to "VolumeDown", MUTE to "Mute", CH_UP to "ChannelStepUp",
            CH_DOWN to "ChannelStepDown", RED to "RedColour", GREEN to "GreenColour", YELLOW to "YellowColour",
            BLUE to "BlueColour", PLAY_PAUSE to "PlayPause", PLAY to "Play", PAUSE to "Pause", STOP to "Stop",
            REWIND to "Rewind", FORWARD to "FastForward", RECORD to "Record", SUBTITLE to "Subtitle", TELETEXT to "Teletext",
        ) + digits { "Digit$it" }
    }
}

/** Panasonic Viera sets that take remote keys without encryption (most models before 2018). */
class PanasonicViera(cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private val http = Http(cfg)
    override fun connect() { http.need(http.get("/nrc/ddd.xml")) }
    override fun send(v: String) {
        val urn = "urn:panasonic-com:service:p00NetworkControl:1"
        val body = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:X_SendKey xmlns:u="$urn"><X_KeyEvent>NRC_$v-ONOFF</X_KeyEvent></u:X_SendKey></s:Body></s:Envelope>"""
        http.need(http.post("/nrc/control_0", body, "text/xml; charset=utf-8", mapOf("SOAPACTION" to "\"$urn#X_SendKey\"")))
    }
    override fun close() = http.close()

    companion object {
        val KEYS: Map<Key, String> = mapOf(
            POWER to "POWER", SOURCE to "CHG_INPUT", UP to "UP", DOWN to "DOWN", LEFT to "LEFT", RIGHT to "RIGHT", OK to "ENTER",
            BACK to "RETURN", EXIT to "CANCEL", HOME to "HOME", MENU to "MENU", SETTINGS to "SUBMENU", INFO to "INFO",
            GUIDE to "EPG", VOL_UP to "VOLUP", VOL_DOWN to "VOLDOWN", MUTE to "MUTE", CH_UP to "CH_UP", CH_DOWN to "CH_DOWN",
            RED to "RED", GREEN to "GREEN", YELLOW to "YELLOW", BLUE to "BLUE", PLAY to "PLAY", PAUSE to "PAUSE", STOP to "STOP",
            REWIND to "REW", FORWARD to "FF", PREV to "SKIP_PREV", NEXT to "SKIP_NEXT", RECORD to "REC", APPS to "APPS",
            SUBTITLE to "STTL", TELETEXT to "TEXT", ASPECT to "ASPECT", HDMI1 to "HDMI1", HDMI2 to "HDMI2", HDMI3 to "HDMI3",
            HDMI4 to "HDMI4", SLEEP to "OFFTIMER",
        ) + digits { "D$it" }
    }
}

/** Vizio SmartCast: code on the screen, then a token. */
class VizioSmartCast(private val cfg: DeviceConfig) : MappedRemote<Pair<Int, Int>>(KEYS) {
    private val http = Http(cfg, "https")
    override fun connect() {
        if (cfg["token"] == null) throw RemoteException(Problem.NEEDS_PAIRING)
        http.need(http.get("/state/device/power_mode", mapOf("AUTH" to cfg["token"]!!)))
    }

    override fun send(v: Pair<Int, Int>) {
        val r = http.need(http.call("PUT", "/key_command/",
            """{"KEYLIST":[{"CODESET":${v.first},"CODE":${v.second},"ACTION":"KEYPRESS"}]}""", headers = mapOf("AUTH" to (cfg["token"] ?: ""))))
        status(r)
    }

    override fun close() = http.close()

    companion object {
        private fun status(r: Http.Reply): JsonElement {
            val o = r.json()
            when (o.text("STATUS", "RESULT")?.uppercase()) {
                "SUCCESS" -> return o
                "PAIRING_DENIED", "CHALLENGE_INCORRECT" -> throw RemoteException(Problem.WRONG_CODE)
                "REQUIRES_PAIRING" -> throw RemoteException(Problem.NEEDS_PAIRING)
                else -> throw RemoteException(Problem.REFUSED, o.text("STATUS", "DETAIL"))
            }
        }

        fun pair(cfg: DeviceConfig): CodePairing {
            val http = Http(cfg, "https")
            val id = cfg["id"] ?: java.util.UUID.randomUUID().toString().also { cfg["id"] = it }
            val o = status(http.need(http.call("PUT", "/pairing/start", """{"DEVICE_ID":"$id","DEVICE_NAME":"$APP_NAME"}""")))
            val type = o.text("ITEM", "CHALLENGE_TYPE"); val token = o.text("ITEM", "PAIRING_REQ_TOKEN")
            return object : CodePairing {
                override fun finish(code: String) {
                    val digits = code.filter { it.isDigit() }
                    val a = status(http.need(http.call("PUT", "/pairing/pair",
                        """{"DEVICE_ID":"$id","CHALLENGE_TYPE":$type,"PAIRING_REQ_TOKEN":$token,"RESPONSE_VALUE":"$digits"}""")))
                    cfg["token"] = a.text("ITEM", "AUTH_TOKEN") ?: throw RemoteException(Problem.WRONG_CODE)
                }
                override fun close() = http.close()
            }
        }

        val KEYS: Map<Key, Pair<Int, Int>> = mapOf(
            FORWARD to (2 to 0), REWIND to (2 to 1), PAUSE to (2 to 2), PLAY to (2 to 3), DOWN to (3 to 0), LEFT to (3 to 1),
            OK to (3 to 2), RIGHT to (3 to 7), UP to (3 to 8), BACK to (4 to 0), SUBTITLE to (4 to 4), INFO to (4 to 6),
            MENU to (4 to 8), HOME to (4 to 15), VOL_DOWN to (5 to 0), VOL_UP to (5 to 1), MUTE to (5 to 4), ASPECT to (6 to 2),
            SOURCE to (7 to 1), CH_DOWN to (8 to 0), CH_UP to (8 to 1), EXIT to (9 to 0), POWER_OFF to (11 to 0),
            POWER_ON to (11 to 1), POWER to (11 to 2),
        )
    }
}

/** The registration request LG published with its Connect SDK (Apache License 2.0). */
private object LgManifest {
    val JSON: String by lazy { LgWebOs::class.java.getResourceAsStream("/lg-webos-register.json")!!.bufferedReader().readText() }
}

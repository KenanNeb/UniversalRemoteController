package urc.core.net

import kotlinx.serialization.json.*
import urc.core.Key
import urc.core.Key.*
import urc.core.sys.*

/** Robot vacuums freed from their maker's cloud with Valetudo (many Roborock, Dreame, Xiaomi, Viomi models). */
class Valetudo(cfg: DeviceConfig) : MappedRemote<Pair<String, String>>(KEYS) {
    private val http = Http(cfg)
    private val auth = cfg["user"]?.takeIf { it.isNotEmpty() }?.let { Http.basic(it, cfg["password"].orEmpty()) }.orEmpty()
    private var speeds = emptyList<String>()
    private var speed = 0
    private fun path(c: String) = "/api/v2/robot/capabilities/$c"

    override fun connect() {
        http.need(http.get("/api/v2/robot", auth))
        speeds = runCatching { (http.get(path("FanSpeedControlCapability") + "/presets", auth).takeIf { it.ok }?.json() as? JsonArray)?.map { (it as JsonPrimitive).content } }.getOrNull().orEmpty()
    }
    override fun send(v: Pair<String, String>) {
        if (v.first == "FAN") {
            if (speeds.isEmpty()) throw RemoteException(Problem.UNSUPPORTED)
            speed = (speed + 1) % speeds.size
            http.need(http.call("PUT", path("FanSpeedControlCapability") + "/preset", """{"name":"${speeds[speed]}"}""", headers = auth))
        } else http.need(http.call("PUT", path(v.first), """{"action":"${v.second}"}""", headers = auth))
    }
    override fun close() = http.close()

    companion object {
        private const val BASIC = "BasicControlCapability"
        val KEYS: Map<Key, Pair<String, String>> = mapOf(PLAY to (BASIC to "start"), PAUSE to (BASIC to "pause"), STOP to (BASIC to "stop"),
            DOCK to (BASIC to "home"), FIND to ("LocateCapability" to "locate"), SPEED to ("FAN" to ""))
    }
}

/**
 * Xiaomi and Roborock vacuums over the home network. They need their 32-digit token, which the owner can read out of
 * their own Xiaomi account; the app cannot guess it.
 */
class MiVacuum(private val cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private val token = (cfg["token"] ?: throw RemoteException(Problem.NEEDS_PAIRING)).let {
        if (!Regex("[0-9a-fA-F]{32}").matches(it)) throw RemoteException(Problem.WRONG_CODE); it.unhex() }
    private val key = Sys.md5(token)
    private val iv = Sys.md5(key + token)
    private var device = ByteArray(4)
    private var offset = 0L
    private var ready = false
    private var id = (Sys.now() % 9000).toInt() + 1
    private var speed = 0

    private fun head(size: Int, unknown: Int, device: ByteArray, stamp: Int) =
        Bytes().be(0x2131, 2).be(size, 2).be(unknown, 4).write(device).be(stamp, 4)

    private fun hello() {
        val r = udp(cfg, Bytes().be(0x2131, 2).be(32, 2).write(ByteArray(28) { -1 }).done(), 2000) { it.size == 32 && it.be16(0) == 0x2131 }
        device = r.copyOfRange(8, 12)
        offset = (r.be16(12).toLong() shl 16 or r.be16(14).toLong()) - Sys.now() / 1000
        ready = true
    }

    private fun call(method: String, params: JsonElement = JsonArray(emptyList())): JsonElement? {
        if (!ready) hello()
        val my = ++id
        val text = buildJsonObject { put("id", my); put("method", method); put("params", params) }.toString().encodeToByteArray()
        val pad = 16 - text.size % 16
        val body = Sys.aesCbc(true, key, iv, text + ByteArray(pad) { pad.toByte() })
        val h = head(32 + body.size, 0, device, (Sys.now() / 1000 + offset).toInt()).done()
        var answer: JsonElement? = null
        try {
            udp(cfg, h + Sys.md5(h + token + body) + body, 2500) { r -> answer = open(r)?.takeIf { it.text("id") == "$my" }; answer != null }
        } catch (e: RemoteException) { ready = false; throw e }
        answer.at("error")?.let { throw RemoteException(if (answer.text("error", "code") in setOf("-32601", "-9999", "-10000")) Problem.UNSUPPORTED else Problem.REFUSED, answer.text("error", "message")) }
        return answer.at("result")
    }

    private fun open(r: ByteArray): JsonElement? {
        if (r.size < 48 || (r.size - 32) % 16 != 0) return null
        val b = r.copyOfRange(32, r.size)
        if (!Sys.md5(r.copyOf(16) + token + b).contentEquals(r.copyOfRange(16, 32))) return null
        val t = Sys.aesCbc(false, key, iv, b)
        val text = t.copyOf((t.size - (t.last().toInt() and 31)).coerceIn(0, t.size)).decodeToString().trimEnd('\u0000')
        return runCatching { Json.parseToJsonElement(text) }.getOrNull()
    }

    private var modern = false
    override fun connect() {
        hello()
        modern = try { call("get_status"); false } catch (e: RemoteException) { if (e.problem == Problem.UNREACHABLE) throw e; true }
    }

    override fun send(v: String) {
        if (!modern) {
            if (v == "fan") { speed = (speed + 1) % 4; call("set_custom_mode", buildJsonArray { add(101 + speed) }) } else call(v)
            return
        }
        // Newer models are described by service and action numbers; vacuums share these.
        val (service, action) = when (v) { "app_start" -> 2 to 1; "app_stop", "app_pause" -> 2 to 2; "app_charge" -> 3 to 1; else -> throw RemoteException(Problem.UNSUPPORTED) }
        val r = call("action", buildJsonObject { put("did", "call-$service-$action"); put("siid", service); put("aiid", action); putJsonArray("in") {} })
        r.text("code")?.takeIf { it != "0" }?.let { throw RemoteException(Problem.REFUSED, "code $it") }
    }

    companion object {
        val KEYS: Map<Key, String> = mapOf(PLAY to "app_start", PAUSE to "app_pause", STOP to "app_stop", DOCK to "app_charge", FIND to "find_me", SPEED to "fan")
    }
}

/** iRobot Roomba and Braava with Wi-Fi, without the cloud. Only one program at a time may be connected. */
class Roomba(private val cfg: DeviceConfig) : MappedRemote<String>(KEYS) {
    private var wire: Wire? = null

    override fun connect() {
        val user = cfg["blid"]; val password = cfg["password"]
        if (user == null || password == null) throw RemoteException(Problem.NEEDS_PAIRING)
        wire?.let { if (!it.isClosed) return }
        io {
            val w = Sys.connect(Lan.check(cfg.host), cfg.port, 6000, cfg.tls())
            fun text(b: Bytes, s: String) { val d = s.encodeToByteArray(); b.be(d.size, 2).write(d) }
            val b = Bytes(); text(b, "MQTT"); b.write(4).write(0xC2).be(60, 2); text(b, user); text(b, user); text(b, password)
            w.write(packet(0x10, b.done()))
            val r = try { w.exactly(4) } catch (e: IOException) { w.close(); throw e }
            if (r.u8(0) != 0x20 || r.u8(3) != 0) { w.close(); throw RemoteException(if (r.u8(3) in 4..5) Problem.NEEDS_PAIRING else Problem.REFUSED, "code ${r.u8(3)}") }
            wire = w
            Sys.thread("roomba") { // it reports its state all the time; only the connection matters here
                try { w.timeoutMs = 25_000; while (true) try { val k = w.byte(); var n = 0; var s = 0; while (true) { val x = w.byte(); n = n or ((x and 127) shl s); s += 7; if (x < 128) break }; w.exactly(n); if (k == 0) break }
                    catch (_: TimedOut) { w.write(byteArrayOf(0xC0.toByte(), 0)) } } catch (_: IOException) { runCatching { w.close() } }
            }
        }
    }

    override fun send(v: String) = io {
        val w = wire?.takeIf { !it.isClosed } ?: throw RemoteException(Problem.UNREACHABLE)
        val b = Bytes().be(3, 2).write("cmd".encodeToByteArray())
        b.write("""{"command":"$v","time":${Sys.now() / 1000},"initiator":"localApp"}""".encodeToByteArray())
        w.write(packet(0x30, b.done()))
    }

    override fun close() { wire?.let { runCatching { it.write(byteArrayOf(0xE0.toByte(), 0)) }; runCatching { it.close() } }; wire = null }

    companion object {
        val KEYS: Map<Key, String> = mapOf(PLAY to "start", PAUSE to "pause", STOP to "stop", DOCK to "dock", FIND to "find")

        internal fun packet(kind: Int, body: ByteArray): ByteArray {
            val o = Bytes().write(kind); var n = body.size
            do { val x = n and 127; n = n shr 7; o.write(if (n > 0) x or 128 else x) } while (n > 0)
            return o.write(body).done()
        }

        /** What a robot says about itself: its name and the id that is also its user name. */
        fun info(host: String, port: Int = 5678): Pair<String, String>? = runCatching {
            udp(DeviceConfig(host, port), "irobotmcs".encodeToByteArray(), 1200) { it.isNotEmpty() && it[0] == '{'.code.toByte() }
        }.getOrNull()?.let { info(it.decodeToString()) }
        internal fun info(text: String): Pair<String, String>? {
            val o = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            val id = o.text("hostname")?.takeIf { it.startsWith("Roomba-") || it.startsWith("iRobot-") }?.substringAfter('-') ?: o.text("robotid") ?: return null
            return id to (o.text("robotname") ?: "Roomba")
        }

        /** Works while the robot's Wi-Fi light blinks, after its HOME button was held for about two seconds. */
        fun pair(cfg: DeviceConfig, infoPort: Int = 5678): CodePairing = object : CodePairing {
            override fun finish(code: String) {
                val blid = cfg["blid"] ?: info(cfg.host, infoPort)?.first ?: throw RemoteException(Problem.UNREACHABLE)
                val answer = io {
                    Sys.connect(Lan.check(cfg.host), cfg.port, 6000, cfg.tls()).use { w ->
                        w.write("f005efcc3b2900".unhex())
                        try { val h = w.exactly(2); h + w.exactly(h.u8(1)) } catch (_: IOException) { ByteArray(0) }
                    }
                }
                if (answer.size < 9) throw RemoteException(Problem.NEEDS_PAIRING, "not in pairing mode")
                cfg["blid"] = blid; cfg["password"] = answer.copyOfRange(7, answer.size).decodeToString().trimEnd('\u0000')
            }
        }
    }
}

package urc.core.net

import kotlinx.serialization.json.*
import urc.core.Key
import urc.core.Key.*
import urc.core.sys.*
import kotlin.math.max
import kotlin.math.min

private val LAMP = setOf(POWER, POWER_ON, POWER_OFF, BRIGHT_UP, BRIGHT_DOWN)

private fun rgb(c: Int) = Triple(c shr 16 and 255, c shr 8 and 255, c and 255)

/** Hue 0–360, saturation 0–1, value 0–1. */
internal fun hsv(c: Int): Triple<Double, Double, Double> {
    val (r, g, b) = rgb(c).toList().map { it / 255.0 }
    val hi = max(r, max(g, b)); val lo = min(r, min(g, b)); val d = hi - lo
    val h = when { d == 0.0 -> 0.0; hi == r -> 60 * ((g - b) / d % 6); hi == g -> 60 * ((b - r) / d + 2); else -> 60 * ((r - g) / d + 4) }
    return Triple((h + 360) % 360, if (hi == 0.0) 0.0 else d / hi, hi)
}

/** Lamps share one behaviour; a subclass only says how to read and change them. */
abstract class Lamp : Remote {
    protected abstract fun isOn(): Boolean
    protected abstract fun power(on: Boolean)
    protected open fun brightness(): Int? = null
    protected open fun brightness(v: Int) {}
    override val keys: Set<Key> = LAMP
    override fun press(key: Key) = when (key) {
        POWER -> power(!isOn())
        POWER_ON -> power(true)
        POWER_OFF -> power(false)
        BRIGHT_UP -> brightness(((brightness() ?: 50) + 10).coerceAtMost(100))
        BRIGHT_DOWN -> brightness(((brightness() ?: 50) - 10).coerceAtLeast(1))
        else -> throw RemoteException(Problem.UNSUPPORTED, key.name)
    }
    override val level: Level? get() = Level(Level.Kind.BRIGHTNESS, { brightness() }, { brightness(it.coerceIn(1, 100)) })
}

/** Yeelight and Xiaomi lamps with "LAN control" switched on in their app. */
class Yeelight(private val cfg: DeviceConfig) : Lamp() {
    private fun call(method: String, vararg params: Any): JsonElement? = io {
        tcp(cfg).use { s ->
            val line = buildJsonObject {
                put("id", 1); put("method", method)
                putJsonArray("params") { params.forEach { if (it is Int) add(it) else add(it.toString()) } }
            }.toString() + "\r\n"
            s.write(line.encodeToByteArray())
            while (true) {
                val o = Json.parseToJsonElement(s.line())
                if (o.text("id") != "1") continue
                o.at("error")?.let { throw RemoteException(Problem.REFUSED, o.text("error", "message")) }
                return o.at("result")
            }
            @Suppress("UNREACHABLE_CODE") null
        }
    }
    private fun prop(p: String) = ((call("get_prop", p) as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content
    override fun connect() { prop("power") }
    override fun isOn() = prop("power") == "on"
    override fun power(on: Boolean) { call("set_power", if (on) "on" else "off", "smooth", 300) }
    override fun brightness() = prop("bright")?.toIntOrNull()
    override fun brightness(v: Int) { call("set_bright", v, "smooth", 300) }
    override val color = { c: Int -> call("set_rgb", c and 0xFFFFFF, "smooth", 300); Unit }
}

/** WiZ (Philips, Trio …) lamps with "Allow local communication" on. */
class Wiz(private val cfg: DeviceConfig) : Lamp() {
    private fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement? {
        val q = buildJsonObject { put("method", method); put("params", params) }.toString().encodeToByteArray()
        val o = Json.parseToJsonElement(udp(cfg, q).decodeToString())
        o.at("error")?.let { throw RemoteException(Problem.REFUSED, o.text("error", "message")) }
        return o.at("result")
    }
    private fun set(f: JsonObjectBuilder.() -> Unit) { call("setPilot", buildJsonObject(f)) }
    override fun connect() { call("getPilot") }
    override fun isOn() = call("getPilot").text("state") == "true"
    override fun power(on: Boolean) = set { put("state", on) }
    override fun brightness() = call("getPilot").text("dimming")?.toIntOrNull()
    override fun brightness(v: Int) = set { put("dimming", v.coerceAtLeast(10)) }
    override val color = { c: Int -> val (r, g, b) = rgb(c); set { put("r", r); put("g", g); put("b", b) } }
}

/** LIFX lamps: small binary packets over UDP. */
class Lifx(private val cfg: DeviceConfig) : Lamp() {
    private var seq = 0
    private fun packet(type: Int, payload: ByteArray, wantReply: Boolean): ByteArray = Bytes()
        .le(36 + payload.size, 2).le(1024 or 0x1000 or 0x2000, 2).le(0x75726331, 4)
        .le(0L, 8).le(0L, 6).write(if (wantReply) 1 else 2).write(++seq)
        .le(0L, 8).le(type, 2).le(0, 2).write(payload).done()
    private fun type(r: ByteArray) = if (r.size < 36) -1 else r.le16(32)
    private fun state(): ByteArray = udp(cfg, packet(101, ByteArray(0), true)) { type(it) == 107 && it.size >= 48 }
    private fun set(type: Int, payload: ByteArray) { udp(cfg, packet(type, payload, false)) { type(it) == 45 } }
    private fun hsbk(h: Int, s: Int, b: Int, k: Int) = set(102, Bytes().write(0).le(h, 2).le(s, 2).le(b, 2).le(k, 2).le(300, 4).done())

    override fun connect() { state() }
    override fun isOn() = state().le16(46) != 0
    override fun power(on: Boolean) = set(117, Bytes().le(if (on) 65535 else 0, 2).le(300, 4).done())
    override fun brightness() = state().le16(40) * 100 / 65535
    override fun brightness(v: Int) { val s = state(); hsbk(s.le16(36), s.le16(38), v * 65535 / 100, s.le16(42)) }
    override val color = { c: Int -> val (h, s, _) = hsv(c); hsbk((h / 360 * 65535).toInt(), (s * 65535).toInt(), state().le16(40).coerceAtLeast(6553), 3500) }
}

/** Philips Hue bridge: controls all lamps of the bridge together. Needs one press of the bridge's button. */
class HueBridge(private val cfg: DeviceConfig) : Lamp() {
    private val http = Http(cfg, if (cfg.port == 443) "https" else "http")
    private fun checked(r: Http.Reply): JsonElement {
        val o = http.need(r).json()
        ((o as? JsonArray)?.firstOrNull().at("error"))?.let {
            throw RemoteException(if (it.text("type") == "1") Problem.NEEDS_PAIRING else Problem.REFUSED, it.text("description"))
        }
        return o
    }
    private fun user() = cfg["user"] ?: throw RemoteException(Problem.NEEDS_PAIRING)
    private fun group() = checked(http.get("/api/${user()}/groups/0"))
    private fun set(json: String) { checked(http.call("PUT", "/api/${user()}/groups/0/action", json)) }
    override fun connect() { group() }
    override fun isOn() = group().text("state", "any_on") == "true"
    override fun power(on: Boolean) = set("""{"on":$on}""")
    override fun brightness() = group().text("action", "bri")?.toIntOrNull()?.let { it * 100 / 254 }
    override fun brightness(v: Int) = set("""{"on":true,"bri":${(v * 254 / 100).coerceAtLeast(1)}}""")
    override val color = { c: Int -> val (h, s, _) = hsv(c); set("""{"on":true,"hue":${(h / 360 * 65535).toInt()},"sat":${(s * 254).toInt()}}""") }
    override fun close() = http.close()

    companion object {
        /** Succeeds only within 30 seconds of someone pressing the round button on the bridge. */
        fun pair(cfg: DeviceConfig): CodePairing {
            val http = Http(cfg, if (cfg.port == 443) "https" else "http")
            return object : CodePairing {
                override fun finish(code: String) {
                    val o = (http.need(http.post("/api", """{"devicetype":"universal_pult#phone"}""")).json() as? JsonArray)?.firstOrNull()
                    cfg["user"] = o.text("success", "username") ?: throw RemoteException(Problem.NEEDS_PAIRING, o.text("error", "description"))
                }
                override fun close() = http.close()
            }
        }
    }
}

/** Plugs, relays and lamps with Tasmota firmware. */
class Tasmota(private val cfg: DeviceConfig) : Lamp() {
    private val http = Http(cfg)
    private var dims = false
    private fun cmd(c: String): JsonElement {
        val auth = cfg["password"]?.takeIf { it.isNotEmpty() }?.let { "&user=admin&password=" + urlEncode(it) }.orEmpty()
        val o = http.need(http.get("/cm?cmnd=" + urlEncode(c) + auth)).json()
        if (o.at("WARNING") != null) throw RemoteException(Problem.NEEDS_PAIRING)
        return o
    }
    override fun connect() { dims = cmd("Dimmer").at("Dimmer") != null }
    override fun isOn() = ((cmd("Power") as JsonObject).values.first() as JsonPrimitive).content == "ON"
    override fun power(on: Boolean) { cmd("Power " + if (on) "ON" else "OFF") }
    override fun brightness() = cmd("Dimmer").text("Dimmer")?.toIntOrNull()
    override fun brightness(v: Int) { cmd("Dimmer $v") }
    override val keys: Set<Key> get() = if (dims) LAMP else setOf(POWER, POWER_ON, POWER_OFF)
    override val level get() = if (dims) super.level else null
    override val color get() = if (dims) { c: Int -> cmd("Color " + (c and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')); Unit } else null
    override fun close() = http.close()
}

/** Shelly relays and dimmers, first generation and the newer RPC ones. */
class Shelly(cfg: DeviceConfig) : Lamp() {
    private val http = Http(cfg)
    private var gen = 1
    private var light = false
    private fun get(p: String) = http.need(http.get(p)).json()

    override fun connect() {
        val i = get("/shelly")
        if (i.text("auth") == "true" || i.text("auth_en") == "true") throw RemoteException(Problem.NEEDS_PAIRING)
        gen = i.text("gen")?.toIntOrNull() ?: 1
        light = if (gen == 1) http.get("/light/0").ok else http.get("/rpc/Light.GetStatus?id=0").ok
    }
    override fun isOn() = when {
        gen == 1 -> get(if (light) "/light/0" else "/relay/0").text("ison") == "true"
        else -> get("/rpc/${if (light) "Light" else "Switch"}.GetStatus?id=0").text("output") == "true"
    }
    override fun power(on: Boolean) {
        if (gen == 1) get("/${if (light) "light" else "relay"}/0?turn=${if (on) "on" else "off"}")
        else http.need(http.get("/rpc/${if (light) "Light" else "Switch"}.Set?id=0&on=$on"))
    }
    override fun brightness() = (if (gen == 1) get("/light/0") else get("/rpc/Light.GetStatus?id=0")).text("brightness")?.toDoubleOrNull()?.toInt()
    override fun brightness(v: Int) { if (gen == 1) get("/light/0?turn=on&brightness=$v") else http.need(http.get("/rpc/Light.Set?id=0&on=true&brightness=$v")) }
    override val keys: Set<Key> get() = if (light) LAMP else setOf(POWER, POWER_ON, POWER_OFF)
    override val level get() = if (light) super.level else null
    override fun close() = http.close()
}

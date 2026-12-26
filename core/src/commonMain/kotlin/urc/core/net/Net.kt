package urc.core.net

import kotlinx.serialization.json.*
import urc.core.Key
import urc.core.sys.*
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64

enum class Problem { UNREACHABLE, REFUSED, NEEDS_PAIRING, WRONG_CODE, NOT_LOCAL, CHANGED_DEVICE, UNSUPPORTED }

class RemoteException(val problem: Problem, detail: String? = null, cause: Throwable? = null) :
    IOException("$problem${if (detail != null) ": $detail" else ""}", cause)

/** Where a device is and what it handed out while pairing. [save] is called whenever a secret changes. */
class DeviceConfig(
    val host: String,
    val port: Int,
    creds: Map<String, String> = emptyMap(),
    private val save: (Map<String, String>) -> Unit = {},
) {
    private val lock = Lock()
    private val store = LinkedHashMap(creds)
    val creds: Map<String, String> get() = lock.with { store.toMap() }
    operator fun get(k: String): String? = lock.with { store[k] }
    operator fun set(k: String, v: String) {
        lock.with { if (store[k] == v) return; store[k] = v }
        save(creds)
    }
    fun identity() = Identity.of({ this[it] }, { k, v -> this[k] = v })
    /**
     * TVs use certificates they made themselves, so nobody can vouch for them. The first certificate seen while
     * pairing is remembered, and a different one later stops the connection.
     */
    fun tls(own: Identity? = null) = Tls(own) { cert ->
        val print = Sys.sha256(cert).hex()
        val known = this["cert"]
        if (known == null) this["cert"] = print
        known == null || known == print
    }
}

/** A live connection to one device. All calls block and belong on a background thread. */
interface Remote : AutoCloseable {
    val keys: Set<Key>
    /** Opens the connection; for devices that ask on their own screen this waits for the person to accept. */
    fun connect() {}
    /** Must be called after [connect]; throws [RemoteException] when the device does not take the key. */
    fun press(key: Key)
    /** Brightness or volume, 0–100, when the device has one. */
    val level: Level? get() = null
    /** Colour as 0xRRGGBB, for lamps that have it. */
    val color: ((Int) -> Unit)? get() = null
    override fun close() {}
}

class Level(val kind: Kind, val get: () -> Int?, val set: (Int) -> Unit) { enum class Kind { VOLUME, BRIGHTNESS } }

/** Device answered with a code on its screen; [finish] sends that code and stores what the device returns. */
interface CodePairing : AutoCloseable {
    fun finish(code: String)
    override fun close() {}
}

object Lan {
    /** The app talks to the person's own network only, never to a public address. Returns the address in numbers. */
    fun check(host: String): String {
        val a = if (v4(host) != null || ':' in host) host else Sys.resolve(host) ?: throw RemoteException(Problem.UNREACHABLE, host)
        if (!isLocal(a)) throw RemoteException(Problem.NOT_LOCAL, host)
        return a
    }

    fun v4(a: String): Int? {
        val p = a.split('.')
        if (p.size != 4) return null
        return p.fold(0) { n, x -> val v = x.toIntOrNull()?.takeIf { it in 0..255 && x.length <= 3 } ?: return null; (n shl 8) or v }
    }
    fun text(ip: Int) = "${ip ushr 24}.${ip shr 16 and 255}.${ip shr 8 and 255}.${ip and 255}"

    fun isLocal(a: String): Boolean {
        val n = v4(a)
        if (n == null) {
            val s = a.lowercase()
            if (s.startsWith("::ffff:")) return isLocal(s.removePrefix("::ffff:"))
            val first = s.substringBefore(':').toIntOrNull(16) ?: 0
            return s == "::1" || s == "0:0:0:0:0:0:0:1" || first and 0xFE00 == 0xFC00 || first and 0xFFC0 == 0xFE80
        }
        val x = n ushr 24; val y = n shr 16 and 255
        return x == 10 || x == 127 || (x == 192 && y == 168) || (x == 172 && y in 16..31) || (x == 169 && y == 254)
    }

    /** Neighbours of this phone; large networks are cut down to the 254 addresses around it. */
    fun hosts(local: String, prefix: Int): List<String> {
        val ip = v4(local) ?: return emptyList()
        if (!isLocal(local)) return emptyList()
        val mask = -1 shl (32 - prefix.coerceIn(24, 30))
        return (((ip and mask) + 1) until ((ip and mask) or mask.inv())).filter { it != ip }.map { text(it) }
    }

    /** [last] is the device's last address: phones that may not send to everybody can still try that one. */
    fun wake(mac: String, last: String? = null) {
        val m = mac.split(':', '-').map { it.toInt(16).toByte() }.toByteArray()
        require(m.size == 6)
        val packet = ByteArray(6) { -1 } + ByteArray(96) { m[it % 6] }
        Sys.datagram(broadcast = true).use { s ->
            for (to in listOfNotNull("255.255.255.255", last)) repeat(3) { runCatching { s.send(packet, to, 9) } }
        }
    }
}

/** Plain HTTP(S) calls to one device, one after another over the same connection as long as the device keeps it. */
class Http(private val cfg: DeviceConfig, val scheme: String = "http", private val timeoutMs: Int = 4000) : AutoCloseable {
    private val ip = Lan.check(cfg.host)
    private val lock = Lock()
    private var wire: Wire? = null

    init { require(scheme == "http" || scheme == "https") }

    internal fun open(): Wire = Sys.connect(ip, cfg.port, timeoutMs, if (scheme == "https") cfg.tls() else null)
    internal val hostHeader get() = (if (':' in cfg.host) "[${cfg.host}]" else cfg.host) + ":${cfg.port}"

    class Reply(val code: Int, val body: String, val headers: List<Pair<String, String>>) {
        val ok get() = code in 200..299
        fun json(): JsonElement = try { Json.parseToJsonElement(body) } catch (e: IllegalArgumentException) { throw RemoteException(Problem.REFUSED, "not JSON", e) }
        fun header(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
        fun all(name: String) = headers.filter { it.first.equals(name, true) }.map { it.second }
    }

    fun call(
        method: String, path: String, body: String? = null, type: String = "application/json",
        headers: Map<String, String> = emptyMap(),
    ): Reply {
        val data = body?.encodeToByteArray() ?: ByteArray(0)
        val head = buildString {
            append("$method $path HTTP/1.1\r\nHost: $hostHeader\r\nAccept: */*\r\n")
            if (body != null) append("Content-Type: $type\r\n")
            if (body != null || method == "POST" || method == "PUT") append("Content-Length: ${data.size}\r\n")
            for ((k, v) in headers) append("$k: $v\r\n")
            append("\r\n")
        }
        require(path.startsWith("/") && head.count { it == '\n' } == headers.size + 4 + (if (body != null) 2 else if (method == "POST" || method == "PUT") 1 else 0))
        val out = head.encodeToByteArray() + data
        return io { lock.with { exchange(out) } }
    }

    private fun exchange(out: ByteArray): Reply {
        while (true) {
            val old = wire
            val w = old ?: open().also { wire = it }
            try {
                w.write(out)
                val (r, last) = reply(w, w.line())
                if (last) drop()
                return r
            } catch (e: TimedOut) { drop(); throw e
            } catch (e: IOException) {
                drop()
                if (old == null) throw e // a connection kept from the last call may be gone; a fresh one may not
            }
        }
    }

    private fun drop() { wire?.let { runCatching { it.close() } }; wire = null }

    /** The answer, and whether the connection ends with it. */
    private fun reply(w: Wire, first: String): Pair<Reply, Boolean> {
        var status = first; var code: Int
        var headers: List<Pair<String, String>>
        while (true) {
            code = Regex("HTTP/1\\.\\d (\\d{3}).*").matchEntire(status)?.groupValues?.get(1)?.toInt() ?: throw IOException("not HTTP", null)
            headers = headers(w)
            if (code != 100) break
            status = w.line()
        }
        fun h(n: String) = headers.firstOrNull { it.first.equals(n, true) }?.second
        var last = h("Connection").equals("close", true) || first.startsWith("HTTP/1.0")
        val length = h("Content-Length")?.trim()?.toIntOrNull()
        val b = when {
            code == 204 || code == 304 -> ByteArray(0)
            h("Transfer-Encoding").orEmpty().contains("chunked", true) -> {
                val o = Bytes()
                while (true) {
                    val n = w.line().substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("bad chunk", null)
                    if (n == 0) { headers(w); break }
                    if (o.size + n > MAX) throw IOException("too long", null)
                    o.write(w.exactly(n)); w.line()
                }
                o.done()
            }
            length != null -> w.exactly(length)
            else -> {
                last = true
                val o = Bytes(); val buf = ByteArray(8192)
                while (o.size < MAX) o.write(buf, 0, try { w.read(buf, 0, buf.size) } catch (_: EndOfStream) { break })
                o.done()
            }
        }
        return Reply(code, b.decodeToString(), headers) to last
    }

    fun get(path: String, headers: Map<String, String> = emptyMap()) = call("GET", path, headers = headers)
    fun post(path: String, body: String? = null, type: String = "application/json", headers: Map<String, String> = emptyMap()) =
        call("POST", path, body, type, headers)

    /** Throws unless the device said yes. */
    fun need(r: Reply): Reply {
        if (r.code == 401 || r.code == 403) throw RemoteException(Problem.NEEDS_PAIRING, "HTTP ${r.code}")
        if (!r.ok) throw RemoteException(Problem.REFUSED, "HTTP ${r.code}")
        return r
    }

    override fun close() = drop()

    companion object {
        private const val MAX = 4_000_000
        internal fun headers(w: Wire): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            while (true) {
                val l = w.line()
                if (l.isEmpty()) return out
                if (out.size > 200) throw IOException("too many headers", null)
                l.indexOf(':').takeIf { it > 0 }?.let { out += l.substring(0, it).trim() to l.substring(it + 1).trim() }
            }
        }
        fun basic(user: String, password: String) = mapOf("Authorization" to "Basic " + Base64.encode("$user:$password".encodeToByteArray()))
    }
}

fun net(e: IOException): RemoteException = when (e) {
    is RemoteException -> e
    is NotAccepted -> RemoteException(Problem.CHANGED_DEVICE, e.message, e)
    else -> RemoteException(Problem.UNREACHABLE, e.message, e)
}

/** WebSocket with blocking reads (RFC 6455). */
class Socket2(http: Http, path: String) : AutoCloseable {
    private val inbox = Inbox<Any>()
    private val sending = Lock()
    private val wire: Wire
    @Volatile var open = false; private set

    init {
        val w = try { http.open() } catch (e: IOException) { throw net(e) }
        try {
            val key = Base64.encode(Sys.random(16))
            w.write("GET $path HTTP/1.1\r\nHost: ${http.hostHeader}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n".encodeToByteArray())
            val code = w.line().split(' ').getOrNull(1)?.toIntOrNull()
            val h = Http.headers(w)
            if (code in 401..403) throw RemoteException(Problem.NEEDS_PAIRING)
            val want = Base64.encode(Sys.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encodeToByteArray()))
            if (code != 101 || h.firstOrNull { it.first.equals("Sec-WebSocket-Accept", true) }?.second != want) throw RemoteException(Problem.REFUSED, "HTTP $code")
        } catch (e: IOException) { runCatching { w.close() }; throw net(e) }
        wire = w; open = true
        Sys.thread("websocket") { loop() }
    }

    private fun loop() {
        try {
            val text = Bytes()
            var asked = false
            while (true) {
                wire.timeoutMs = 20_000
                // A quiet connection is asked whether it is still there; a second silence means it is not.
                val a = try { wire.byte() } catch (e: TimedOut) { if (asked) throw e; asked = true; frame(9, ByteArray(0)); continue }
                asked = false
                wire.timeoutMs = 10_000
                val b = wire.byte()
                val n = when (val s = b and 127) { 126 -> wire.exactly(2).be16(0).toLong(); 127 -> wire.exactly(8).fold(0L) { x, y -> (x shl 8) or (y.toLong() and 255) }; else -> s.toLong() }
                if (n > 4_000_000 || text.size > 4_000_000) throw IOException("message too long", null)
                val mask = if (b and 128 != 0) wire.exactly(4) else null
                val data = wire.exactly(n.toInt())
                if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                when (a and 15) {
                    0, 1, 2 -> { text.write(data); if (a and 128 != 0) { inbox.put(text.done().decodeToString()); text.clear() } }
                    8 -> { runCatching { frame(8, data.copyOf(minOf(2, data.size))) }; throw IOException("closed", null) }
                    9 -> frame(10, data)
                }
            }
        } catch (e: IOException) { open = false; inbox.put(net(e)); runCatching { wire.close() } }
    }

    private fun frame(kind: Int, data: ByteArray) {
        val o = Bytes().write(0x80 or kind)
        when { data.size < 126 -> o.write(0x80 or data.size); data.size < 65_536 -> o.write(0x80 or 126).be(data.size, 2); else -> o.write(0x80 or 127).be(data.size.toLong(), 8) }
        val m = Sys.random(4); o.write(m)
        o.write(ByteArray(data.size) { (data[it].toInt() xor m[it % 4].toInt()).toByte() })
        sending.with { wire.write(o.done()) }
    }

    /** Next message, or null after [ms]. */
    fun read(ms: Long): String? = when (val m = inbox.poll(ms)) {
        null -> null
        is RemoteException -> { inbox.put(m); throw m }
        else -> m as String
    }

    fun send(text: String) {
        if (!open) throw RemoteException(Problem.UNREACHABLE, "socket closed")
        io { frame(1, text.encodeToByteArray()) }
    }
    /** Also notices a connection the device dropped since the last key. */
    fun drain() { while (true) read(0) ?: return }
    override fun close() {
        if (open) runCatching { frame(8, byteArrayOf(3, -24)) }
        open = false; runCatching { wire.close() }
    }
}

fun JsonElement?.at(vararg path: String): JsonElement? {
    var e = this
    for (p in path) e = (e as? JsonObject)?.get(p)
    return if (e is JsonNull) null else e
}
fun JsonElement?.text(vararg path: String): String? = (at(*path) as? JsonPrimitive)?.content

fun tcp(cfg: DeviceConfig, timeoutMs: Int = 4000): Wire {
    val a = Lan.check(cfg.host)
    return try { Sys.connect(a, cfg.port, timeoutMs) } catch (e: IOException) { throw net(e) }
}

/** Runs a socket action, turning any I/O trouble into a [RemoteException]. */
inline fun <T> io(block: () -> T): T = try { block() } catch (e: IOException) { throw net(e) }

/** One question, one answer over UDP, tried three times. */
internal fun udp(cfg: DeviceConfig, data: ByteArray, timeoutMs: Int = 1500, accept: (ByteArray) -> Boolean = { true }): ByteArray = io {
    val a = Lan.check(cfg.host)
    Sys.datagram().use { s ->
        repeat(3) {
            s.send(data, a, cfg.port)
            val end = Sys.now() + timeoutMs
            while (true) {
                val left = (end - Sys.now()).toInt()
                if (left <= 0) break
                val p = s.receive(left) ?: break
                if (p.host == a && accept(p.data)) return p.data
            }
        }
    }
    throw RemoteException(Problem.UNREACHABLE)
}

/** For a map from key to whatever the device calls it. */
abstract class MappedRemote<T>(protected val map: Map<Key, T>) : Remote {
    override val keys: Set<Key> get() = map.keys
    override fun press(key: Key) = send(map[key] ?: throw RemoteException(Problem.UNSUPPORTED, key.name))
    protected abstract fun send(v: T)
}

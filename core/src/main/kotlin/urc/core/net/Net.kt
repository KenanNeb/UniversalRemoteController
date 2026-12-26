package urc.core.net

import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import urc.core.Key
import java.io.Closeable
import java.io.IOException
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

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
    private val store = LinkedHashMap(creds)
    val creds: Map<String, String> @Synchronized get() = store.toMap()
    operator fun get(k: String): String? = creds[k]
    operator fun set(k: String, v: String) {
        synchronized(this) { if (store[k] == v) return; store[k] = v }
        save(creds)
    }
}

/** A live connection to one device. All calls block and belong on a background thread. */
interface Remote : Closeable {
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
interface CodePairing : Closeable {
    fun finish(code: String)
    override fun close() {}
}

object Lan {
    /** The app talks to the person's own network only, never to a public address. */
    fun check(host: String): InetAddress {
        val a = try { InetAddress.getByName(host) } catch (e: UnknownHostException) {
            throw RemoteException(Problem.UNREACHABLE, host, e)
        }
        if (!isLocal(a)) throw RemoteException(Problem.NOT_LOCAL, host)
        return a
    }

    fun isLocal(a: InetAddress): Boolean =
        a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)

    fun wake(mac: String, broadcast: InetAddress = InetAddress.getByName("255.255.255.255")) {
        val m = mac.split(':', '-').map { it.toInt(16).toByte() }.toByteArray()
        require(m.size == 6)
        val packet = ByteArray(6) { 0xFF.toByte() } + ByteArray(96) { m[it % 6] }
        DatagramSocket().use { s ->
            s.broadcast = true
            repeat(3) { s.send(DatagramPacket(packet, packet.size, broadcast, 9)) }
        }
    }
}

/**
 * TVs use certificates they made themselves, so nobody can vouch for them. The first certificate seen while
 * pairing is remembered, and a different one later stops the connection.
 */
class PinnedTrust(private val cfg: DeviceConfig) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val print = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).hex()
        val known = cfg["cert"]
        if (known == null) cfg["cert"] = print
        else if (known != print) throw CertificateException("certificate changed")
    }
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun context(keys: Array<KeyManager>? = null): SSLContext =
        SSLContext.getInstance("TLS").apply { init(keys, arrayOf(this@PinnedTrust), SecureRandom()) }
}

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** Plain HTTP(S) calls to one device. */
class Http(private val cfg: DeviceConfig, val scheme: String = "http", timeoutMs: Long = 4000) : Closeable {
    val client: OkHttpClient
    private var closed = false

    init {
        Lan.check(cfg.host)
        val b = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY).followRedirects(false)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        if (scheme == "https") {
            val trust = PinnedTrust(cfg)
            b.sslSocketFactory(trust.context().socketFactory, trust).hostnameVerifier { _, _ -> true }
            // Older sets only speak old TLS versions.
            b.connectionSpecs(listOf(ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT))
        }
        client = b.build()
    }

    fun url(path: String): HttpUrl {
        val h = if (cfg.host.contains(':')) "[${cfg.host}]" else cfg.host
        return "$scheme://$h:${cfg.port}$path".toHttpUrl()
    }

    class Reply(val code: Int, val body: String, val headers: Headers) {
        val ok get() = code in 200..299
        fun json(): JsonElement = Json.parseToJsonElement(body)
    }

    fun call(
        method: String, path: String, body: String? = null, type: String = "application/json",
        headers: Map<String, String> = emptyMap(),
    ): Reply {
        val rb = body?.toByteArray()?.toRequestBody(type.toMediaType())
            ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody() else null
        val req = Request.Builder().url(url(path)).method(method, rb).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        try {
            client.newCall(req).execute().use { return Reply(it.code, it.body!!.string(), it.headers) }
        } catch (e: IOException) { throw net(e) }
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

    override fun close() {
        if (closed) return
        closed = true
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}

fun net(e: IOException): RemoteException {
    if (e is RemoteException) return e
    var c: Throwable? = e
    while (c != null) {
        if (c is CertificateException) return RemoteException(Problem.CHANGED_DEVICE, c.message, e)
        c = c.cause
    }
    return RemoteException(Problem.UNREACHABLE, e.message, e)
}

/** WebSocket with blocking reads. */
class Socket2(http: Http, path: String) : WebSocketListener(), Closeable {
    private val inbox = LinkedBlockingQueue<Any>()
    @Volatile var open = false; private set
    private val ws: WebSocket = http.client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS).build()
        .newWebSocket(Request.Builder().url(http.url(path)).build(), this)

    override fun onOpen(webSocket: WebSocket, response: Response) { open = true }
    override fun onMessage(webSocket: WebSocket, text: String) { inbox += text }
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        open = false
        inbox += if (response != null && response.code in 401..403) RemoteException(Problem.NEEDS_PAIRING)
        else net(t as? IOException ?: IOException(t))
    }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        open = false; webSocket.close(1000, null); inbox += RemoteException(Problem.UNREACHABLE, "closed $code $reason")
    }

    /** Next message, or null after [ms]. */
    fun read(ms: Long): String? = when (val m = inbox.poll(ms, TimeUnit.MILLISECONDS)) {
        null -> null
        is RemoteException -> { inbox += m; throw m }
        else -> m as String
    }

    fun send(text: String) { if (!ws.send(text)) throw RemoteException(Problem.UNREACHABLE, "socket closed") }
    /** Also notices a connection the device dropped since the last key. */
    fun drain() { while (true) read(0) ?: return }
    override fun close() { open = false; ws.close(1000, null) }
}

fun JsonElement?.at(vararg path: String): JsonElement? {
    var e = this
    for (p in path) e = (e as? JsonObject)?.get(p)
    return if (e is JsonNull) null else e
}
fun JsonElement?.text(vararg path: String): String? = (at(*path) as? JsonPrimitive)?.content

fun tcp(cfg: DeviceConfig, timeoutMs: Int = 4000): Socket {
    val a = Lan.check(cfg.host)
    return try {
        Socket(Proxy.NO_PROXY).apply { connect(InetSocketAddress(a, cfg.port), timeoutMs); soTimeout = timeoutMs; tcpNoDelay = true }
    } catch (e: IOException) { throw net(e) }
}

/** Runs a socket action, turning any I/O trouble into a [RemoteException]. */
inline fun <T> io(block: () -> T): T = try { block() } catch (e: IOException) { throw net(e) }

/** For a map from key to whatever the device calls it. */
abstract class MappedRemote<T>(protected val map: Map<Key, T>) : Remote {
    override val keys: Set<Key> get() = map.keys
    override fun press(key: Key) = send(map[key] ?: throw RemoteException(Problem.UNSUPPORTED, key.name))
    protected abstract fun send(v: T)
}

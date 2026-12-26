package urc.core.sys

/** The few things every system does in its own way: sockets, threads, encryption. The rest of the app is shared. */
expect object Sys {
    fun now(): Long
    fun sleep(ms: Long)
    fun thread(name: String, block: () -> Unit)
    fun random(n: Int): ByteArray

    /** Address in numbers for a name, or null. */
    fun resolve(host: String): String?
    /** Opens a TCP connection to an address in numbers, encrypted when [tls] is given. */
    fun connect(ip: String, port: Int, timeoutMs: Int, tls: Tls? = null): Wire
    fun datagram(broadcast: Boolean = false): Datagram
    /** Tries many addresses at once and reports every open port. */
    fun openPorts(hosts: List<String>, ports: List<Int>, timeoutMs: Int, on: (String, Int) -> Unit)

    fun sha1(b: ByteArray): ByteArray
    fun sha256(b: ByteArray): ByteArray
    fun md5(b: ByteArray): ByteArray
    /** AES-128-CBC; [data] must be whole blocks. */
    fun aesCbc(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray
    /** A new 2048-bit RSA key in PKCS#1 form. */
    fun rsaKey(): ByteArray
    /** PKCS#1 v1.5 signature over a finished digest: SHA-1 for 20 bytes, SHA-256 for 32. */
    fun rsaSign(key: ByteArray, digest: ByteArray): ByteArray
    /** Unpacks zlib data. */
    fun inflate(b: ByteArray): ByteArray
}

expect open class IOException(message: String?, cause: Throwable?) : Exception

/** Nothing arrived in time; the connection is still usable. */
class TimedOut(cause: Throwable? = null) : IOException("timeout", cause)
class EndOfStream : IOException("closed", null)

expect class Lock() {
    fun lock()
    fun unlock()
}
inline fun <T> Lock.with(block: () -> T): T { lock(); try { return block() } finally { unlock() } }

/** Encryption with a device that made its own certificate: [accept] gets it and decides. */
class Tls(val identity: Identity? = null, val accept: (certificate: ByteArray) -> Boolean)
/** The certificate was turned down by [Tls.accept]. */
class NotAccepted(cause: Throwable? = null) : IOException("certificate changed", cause)

/** A connection with blocking calls. Reading and writing may happen on different threads. */
interface Wire : AutoCloseable {
    /** For reads; 0 waits for ever. */
    var timeoutMs: Int
    /** Returns how much was read, at least one byte; throws [EndOfStream] and [TimedOut]. */
    fun read(b: ByteArray, off: Int, len: Int): Int
    fun write(b: ByteArray)
    /** True when a byte can be read without waiting. */
    val waiting: Boolean
    val isClosed: Boolean
    /** The other side's certificate, on encrypted connections. */
    val certificate: ByteArray?
}

class Packet(val host: String, val data: ByteArray)
interface Datagram : AutoCloseable {
    fun send(data: ByteArray, ip: String, port: Int)
    /** Null after [ms] without an answer. */
    fun receive(ms: Int): Packet?
}

fun Wire.exactly(n: Int): ByteArray {
    if (n < 0 || n > 4_000_000) throw IOException("bad length $n", null)
    val b = ByteArray(n); var o = 0
    while (o < n) o += read(b, o, n - o)
    return b
}
fun Wire.byte(): Int = exactly(1)[0].toInt() and 0xFF
fun Wire.skipWaiting() { val b = ByteArray(1024); while (waiting) read(b, 0, b.size) }
/** Text up to a line break, which is left out. */
fun Wire.line(max: Int = 65_536): String {
    val o = Bytes()
    while (true) {
        val c = byte()
        if (c == 10) break
        o.write(c)
        if (o.size > max) throw IOException("line too long", null)
    }
    return o.done().decodeToString().removeSuffix("\r")
}

/** Messages handed from one thread to another. */
class Inbox<T : Any> {
    private val lock = Lock()
    private val items = ArrayDeque<T>()
    fun put(v: T) = lock.with { items.addLast(v) }
    /** Next message, or null after [ms]. */
    fun poll(ms: Long): T? {
        val end = Sys.now() + ms
        while (true) {
            lock.with { items.removeFirstOrNull() }?.let { return it }
            if (Sys.now() >= end) return null
            Sys.sleep(5)
        }
    }
}

/** Growing byte array. */
class Bytes {
    private var b = ByteArray(64)
    var size = 0; private set
    private fun room(n: Int) { if (size + n > b.size) b = b.copyOf(maxOf(b.size * 2, size + n)) }
    fun write(v: Int): Bytes { room(1); b[size++] = v.toByte(); return this }
    fun write(v: ByteArray, off: Int = 0, len: Int = v.size): Bytes { room(len); v.copyInto(b, size, off, off + len); size += len; return this }
    /** Little-endian number of [n] bytes. */
    fun le(v: Long, n: Int): Bytes { for (i in 0 until n) write((v shr (8 * i)).toInt()); return this }
    fun le(v: Int, n: Int) = le(v.toLong(), n)
    fun be(v: Long, n: Int): Bytes { for (i in n - 1 downTo 0) write((v shr (8 * i)).toInt()); return this }
    fun be(v: Int, n: Int) = be(v.toLong(), n)
    fun done() = b.copyOf(size)
    fun clear() { size = 0 }
}

private const val HEX = "0123456789abcdef"
fun ByteArray.hex(): String = buildString(size * 2) { for (x in this@hex) { append(HEX[x.toInt() shr 4 and 15]); append(HEX[x.toInt() and 15]) } }
fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
fun ByteArray.u8(at: Int) = this[at].toInt() and 0xFF
fun ByteArray.le16(at: Int) = u8(at) or (u8(at + 1) shl 8)
fun ByteArray.le32(at: Int) = le16(at) or (le16(at + 2) shl 16)
fun ByteArray.be16(at: Int) = (u8(at) shl 8) or u8(at + 1)
fun ByteArray.latin(): String = buildString(size) { for (x in this@latin) append((x.toInt() and 0xFF).toChar()) }

fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val k = (if (key.size > 64) Sys.sha256(key) else key).copyOf(64)
    fun pad(v: Int) = ByteArray(64) { (k[it].toInt() xor v).toByte() }
    return Sys.sha256(pad(0x5C) + Sys.sha256(pad(0x36) + data))
}

/** Form encoding, a space becomes "+". */
fun urlEncode(s: String): String = buildString {
    for (x in s.encodeToByteArray()) {
        val c = x.toInt() and 0xFF
        when {
            c in 48..57 || c in 65..90 || c in 97..122 || c == 45 || c == 46 || c == 95 || c == 42 -> append(c.toChar())
            c == 32 -> append('+')
            else -> append('%').append(HEX[c shr 4].uppercaseChar()).append(HEX[c and 15].uppercaseChar())
        }
    }
}

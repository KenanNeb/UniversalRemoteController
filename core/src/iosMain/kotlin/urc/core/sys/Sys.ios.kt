@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package urc.core.sys

import kotlinx.cinterop.*
import platform.CoreCrypto.*
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Network.*
import platform.Security.*
import platform.darwin.*
import platform.posix.*
import platform.zlib.*
import kotlin.concurrent.Volatile

actual open class IOException actual constructor(message: String?, cause: Throwable?) : Exception(message, cause)

actual class Lock {
    private val l = NSRecursiveLock()
    actual fun lock() = l.lock()
    actual fun unlock() = l.unlock()
}

fun ByteArray.data(): NSData = if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }
fun NSData.toBytes(): ByteArray = ByteArray(length.toInt()).also { b -> if (b.isNotEmpty()) b.usePinned { memcpy(it.addressOf(0), bytes, length) } }

actual object Sys {
    actual fun now() = (NSDate().timeIntervalSince1970 * 1000).toLong()
    actual fun sleep(ms: Long) { if (ms > 0) NSThread.sleepForTimeInterval(ms / 1000.0) }
    actual fun thread(name: String, block: () -> Unit) { NSThread { block() }.apply { this.name = name; start() } }
    actual fun random(n: Int) = ByteArray(n).also { b -> if (n > 0) b.usePinned { arc4random_buf(it.addressOf(0), n.convert()) } }

    // --- network ---

    actual fun resolve(host: String): String? = memScoped {
        val hints = alloc<addrinfo>().apply { ai_family = AF_INET; ai_socktype = SOCK_STREAM }
        val out = allocPointerTo<addrinfo>()
        if (getaddrinfo(host, null, hints.ptr, out.ptr) != 0) return null
        try { out.value?.pointed?.ai_addr?.let { text(it.reinterpret<sockaddr_in>().pointed) } } finally { freeaddrinfo(out.value) }
    }

    private fun text(a: sockaddr_in): String = a.sin_addr.s_addr.let { "${it and 255u}.${(it shr 8) and 255u}.${(it shr 16) and 255u}.${it shr 24}" }
    private fun fill(a: sockaddr_in, ip: String, port: Int) {
        val p = ip.split('.').mapNotNull { it.toUIntOrNull() }
        if (p.size != 4 || p.any { it > 255u }) throw IOException("bad address $ip", null)
        a.sin_len = sizeOf<sockaddr_in>().convert(); a.sin_family = AF_INET.convert()
        a.sin_port = (((port and 255) shl 8) or (port shr 8 and 255)).toUShort()
        a.sin_addr.s_addr = p[0] or (p[1] shl 8) or (p[2] shl 16) or (p[3] shl 24)
    }

    actual fun connect(ip: String, port: Int, timeoutMs: Int, tls: Tls?): Wire = AppleWire(ip, port, tls).also { w ->
        try { w.open(timeoutMs) } catch (e: Throwable) { w.close(); throw e }
        w.timeoutMs = timeoutMs
    }

    actual fun datagram(broadcast: Boolean): Datagram {
        val s = socket(AF_INET, SOCK_DGRAM, 0)
        if (s < 0) throw IOException("socket $errno", null)
        if (broadcast) memScoped { val on = alloc<IntVar>().apply { value = 1 }; setsockopt(s, SOL_SOCKET, SO_BROADCAST, on.ptr, sizeOf<IntVar>().convert()) }
        return object : Datagram {
            private val b = ByteArray(9000)
            private var open = true
            override fun send(data: ByteArray, ip: String, port: Int): Unit = memScoped {
                val a = alloc<sockaddr_in>(); fill(a, ip, port)
                val n = data.usePinned { sendto(s, if (data.isEmpty()) null else it.addressOf(0), data.size.convert(), 0, a.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) }
                if (n < 0) throw IOException("send $errno", null)
            }
            override fun receive(ms: Int): Packet? = memScoped {
                val p = alloc<pollfd>().apply { fd = s; events = POLLIN.convert() }
                if (poll(p.ptr, 1u, ms.coerceAtLeast(1)) <= 0) return null
                val a = alloc<sockaddr_in>(); val len = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
                val n = b.usePinned { recvfrom(s, it.addressOf(0), b.size.convert(), 0, a.ptr.reinterpret(), len.ptr) }
                if (n < 0) null else Packet(text(a), b.copyOf(n.toInt()))
            }
            override fun close() { if (open) { open = false; close(s) } }
        }
    }

    actual fun openPorts(hosts: List<String>, ports: List<Int>, timeoutMs: Int, on: (String, Int) -> Unit) {
        class Try(val fd: Int, val host: String, val port: Int, val end: Long)
        val all = ArrayDeque<Pair<String, Int>>().apply { for (h in hosts) for (p in ports) addLast(Pair(h, p)) }
        val going = ArrayList<Try>()
        while (all.isNotEmpty() || going.isNotEmpty()) {
            while (going.size < 128 && all.isNotEmpty()) {
                val (h, p) = all.removeFirst()
                val s = socket(AF_INET, SOCK_STREAM, 0)
                if (s < 0) { all.addFirst(Pair(h, p)); break }
                fcntl(s, F_SETFL, fcntl(s, F_GETFL, 0) or O_NONBLOCK)
                val r = memScoped { val a = alloc<sockaddr_in>(); fill(a, h, p); connect(s, a.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) }
                if (r == 0) { close(s); on(h, p) } else if (errno == EINPROGRESS) going += Try(s, h, p, now() + timeoutMs) else close(s)
            }
            if (going.isEmpty()) { if (all.isNotEmpty()) sleep(50); continue }
            val done = memScoped {
                val f = allocArray<pollfd>(going.size)
                going.forEachIndexed { i, t -> f[i].fd = t.fd; f[i].events = POLLOUT.convert() }
                poll(f, going.size.convert(), 50)
                going.filterIndexed { i, _ -> f[i].revents.toInt() != 0 }
            }
            for (t in done) {
                val ok = memScoped {
                    val e = alloc<IntVar>(); val n = alloc<socklen_tVar>().apply { value = sizeOf<IntVar>().convert() }
                    getsockopt(t.fd, SOL_SOCKET, SO_ERROR, e.ptr, n.ptr) == 0 && e.value == 0
                }
                close(t.fd); if (ok) on(t.host, t.port)
            }
            going.removeAll(done.toSet())
            val time = now()
            for (t in going.filter { it.end < time }) { close(t.fd); going.remove(t) }
        }
    }

    // --- mathematics ---

    private fun digest(b: ByteArray, size: Int, f: (CPointer<kotlinx.cinterop.ByteVar>?, UInt, CPointer<UByteVar>) -> Unit): ByteArray {
        val out = ByteArray(size)
        out.usePinned { o -> if (b.isEmpty()) f(null, 0u, o.addressOf(0).reinterpret()) else b.usePinned { f(it.addressOf(0), b.size.convert(), o.addressOf(0).reinterpret()) } }
        return out
    }
    actual fun sha1(b: ByteArray) = digest(b, 20) { p, n, o -> CC_SHA1(p, n, o) }
    actual fun sha256(b: ByteArray) = digest(b, 32) { p, n, o -> CC_SHA256(p, n, o) }
    @Suppress("DEPRECATION") actual fun md5(b: ByteArray) = digest(b, 16) { p, n, o -> CC_MD5(p, n, o) }

    actual fun aesCbc(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val out = ByteArray(data.size)
        val r = memScoped {
            val moved = alloc<size_tVar>()
            key.usePinned { k -> iv.usePinned { v -> data.usePinned { d -> out.usePinned { o ->
                CCCrypt(if (encrypt) kCCEncrypt else kCCDecrypt, kCCAlgorithmAES, 0u, k.addressOf(0), key.size.convert(), v.addressOf(0), d.addressOf(0), data.size.convert(), o.addressOf(0), out.size.convert(), moved.ptr)
            } } } }
        }
        if (r != kCCSuccess) throw IOException("aes $r", null)
        return out
    }

    /** A Core Foundation dictionary for one call; released with the values made for it. */
    internal fun <R> dict(vararg p: Pair<CFStringRef?, CFTypeRef?>, use: (CFDictionaryRef) -> R): R {
        val d = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
        for ((k, v) in p) CFDictionaryAddValue(d, k, v)
        try { return use(d) } finally { CFRelease(d) }
    }
    internal inline fun <R> cfData(b: ByteArray, use: (CFDataRef) -> R): R {
        val d: CFDataRef = CFBridgingRetain(b.data())!!.reinterpret()
        try { return use(d) } finally { CFRelease(d) }
    }
    internal fun take(d: CFDataRef?): ByteArray = (CFBridgingRelease(d) as? NSData)?.toBytes() ?: throw IOException("no data", null)

    actual fun rsaKey(): ByteArray {
        val bits = CFBridgingRetain(NSNumber(int = 2048))
        val k = dict(kSecAttrKeyType to kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits to bits) { SecKeyCreateRandomKey(it, null) } ?: throw IOException("no key", null)
        CFRelease(bits)
        try { return take(SecKeyCopyExternalRepresentation(k, null)) } finally { CFRelease(k) }
    }
    internal fun key(pkcs1: ByteArray): SecKeyRef = cfData(pkcs1) { d ->
        dict(kSecAttrKeyType to kSecAttrKeyTypeRSA, kSecAttrKeyClass to kSecAttrKeyClassPrivate) { SecKeyCreateWithData(d, it, null) }
    } ?: throw IOException("bad key", null)

    actual fun rsaSign(key: ByteArray, digest: ByteArray): ByteArray {
        val k = key(key)
        try {
            val how = if (digest.size == 20) kSecKeyAlgorithmRSASignatureDigestPKCS1v15SHA1 else kSecKeyAlgorithmRSASignatureDigestPKCS1v15SHA256
            return cfData(digest) { d -> take(SecKeyCreateSignature(k, how, d, null)) }
        } finally { CFRelease(k) }
    }

    actual fun inflate(b: ByteArray): ByteArray = memScoped {
        val z = alloc<z_stream>()
        if (inflateInit2_(z.ptr, 15, ZLIB_VERSION, sizeOf<z_stream>().convert()) != Z_OK) throw IOException("zlib", null)
        val out = Bytes(); val part = ByteArray(16 * 1024)
        try {
            b.usePinned { i -> part.usePinned { o ->
                z.next_in = i.addressOf(0).reinterpret(); z.avail_in = b.size.convert()
                do {
                    z.next_out = o.addressOf(0).reinterpret(); z.avail_out = part.size.convert()
                    val r = inflate(z.ptr, Z_NO_FLUSH)
                    if (r != Z_OK && r != Z_STREAM_END) throw IOException("zlib $r", null)
                    out.write(part, 0, part.size - z.avail_out.toInt())
                } while (r != Z_STREAM_END && (z.avail_in > 0u || z.avail_out == 0u))
            } }
        } finally { inflateEnd(z.ptr) }
        out.done()
    }
}

/** TCP and TLS through Apple's Network framework, turned into blocking calls. */
private class AppleWire(ip: String, port: Int, tls: Tls?) : Wire {
    private val change = NSCondition()
    private val queue = dispatch_queue_create("urc.wire", null)
    private val link: nw_connection_t
    private var got = ByteArray(0); private var at = 0
    private var ready = false; private var asking = false; private var ended = false
    private var problem: String? = null
    @Volatile private var refused = false
    @Volatile override var isClosed = false; private set
    @Volatile override var timeoutMs = 0
    @Volatile override var certificate: ByteArray? = null; private set

    init {
        val secure: nw_parameters_configure_protocol_block_t = if (tls == null) ({ _: nw_protocol_options_t -> }) else ({ options: nw_protocol_options_t ->
            val o = nw_tls_copy_sec_protocol_options(options)
            // Older sets only speak old versions of the protocol.
            sec_protocol_options_set_min_tls_protocol_version(o, tls_protocol_version_TLSv10)
            sec_protocol_options_append_tls_ciphersuite_group(o, tls_ciphersuite_group_t.tls_ciphersuite_group_default)
            sec_protocol_options_append_tls_ciphersuite_group(o, tls_ciphersuite_group_t.tls_ciphersuite_group_legacy)
            sec_protocol_options_set_tls_resumption_enabled(o, false)
            tls.identity?.let { sec_protocol_options_set_local_identity(o, sec_identity_create(Keychain.identity(it))) }
            sec_protocol_options_set_verify_block(o, { _, trust, done ->
                val t = sec_trust_copy_ref(trust)
                val c = SecTrustGetCertificateAtIndex(t, 0)?.let { Sys.take(SecCertificateCopyData(it)) }
                if (t != null) CFRelease(t)
                certificate = c
                val ok = c != null && tls.accept(c)
                if (!ok) refused = true
                done?.invoke(ok)
            }, queue)
        })
        val p = if (tls == null) nw_parameters_create_secure_tcp(NW_PARAMETERS_DISABLE_PROTOCOL, NW_PARAMETERS_DEFAULT_CONFIGURATION) else nw_parameters_create_secure_tcp(secure, NW_PARAMETERS_DEFAULT_CONFIGURATION)
        // The home network is reached directly, never through a proxy.
        nw_parameters_set_prefer_no_proxy(p, true)
        link = nw_connection_create(nw_endpoint_create_host(ip, port.toString()), p)
    }

    private inline fun <T> locked(block: () -> T): T { change.lock(); try { return block() } finally { change.unlock() } }

    fun open(ms: Int) {
        nw_connection_set_queue(link, queue)
        nw_connection_set_state_changed_handler(link) { state, error ->
            locked {
                when (state) {
                    nw_connection_state_ready -> { ready = true; ask() }
                    nw_connection_state_failed -> { problem = name(error); ended = true }
                    nw_connection_state_cancelled -> ended = true
                    // "Waiting" also covers the question whether the app may use the local network, so only a clear refusal ends it.
                    nw_connection_state_waiting -> if (error != null && (nw_error_get_error_domain(error) != nw_error_domain_posix || nw_error_get_error_code(error) == ECONNREFUSED)) { problem = name(error); ended = true }
                }
                change.broadcast()
            }
        }
        nw_connection_start(link)
        val end = Sys.now() + ms
        locked {
            while (!ready && !ended) if (!pause(end)) break
            if (refused) throw NotAccepted()
            if (ended) throw IOException(problem ?: "closed", null)
            if (!ready) throw TimedOut()
        }
    }

    private fun name(e: nw_error_t) = if (e == null) "closed" else "network ${nw_error_get_error_domain(e)}:${nw_error_get_error_code(e)}"
    private fun pause(end: Long): Boolean {
        val left = end - Sys.now()
        if (left <= 0) return false
        change.waitUntilDate(NSDate.dateWithTimeIntervalSinceNow(left / 1000.0)); return true
    }

    /** Keeps one request for data open; called with the lock held. */
    private fun ask() {
        if (asking || ended || got.size - at > 1_000_000) return
        asking = true
        nw_connection_receive(link, 1u, 65_536u) { data, _, last, error ->
            val fresh = Bytes()
            if (data != null) dispatch_data_apply(data) { _, _, p, n ->
                val b = ByteArray(n.toInt()); b.usePinned { memcpy(it.addressOf(0), p, n) }; fresh.write(b); true
            }
            locked {
                asking = false
                if (fresh.size > 0) { got = got.copyOfRange(at, got.size) + fresh.done(); at = 0 }
                if (error != null) { problem = name(error); ended = true } else if (last) ended = true else ask()
                change.broadcast()
            }
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int = locked {
        val end = if (timeoutMs > 0) Sys.now() + timeoutMs else Long.MAX_VALUE
        while (at == got.size) {
            if (isClosed) throw IOException("closed", null)
            if (ended) throw EndOfStream()
            if (timeoutMs <= 0) change.wait() else if (!pause(end)) throw TimedOut()
        }
        val n = minOf(len, got.size - at)
        got.copyInto(b, off, at, at + n); at += n; ask()
        n
    }

    override fun write(b: ByteArray) {
        if (b.isEmpty()) return
        var done = false; var bad: String? = null
        val d = b.usePinned { dispatch_data_create(it.addressOf(0), b.size.convert(), null, null) }
        nw_connection_send(link, d, NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT, false) { e -> locked { done = true; if (e != null) bad = name(e); change.broadcast() } }
        val end = Sys.now() + 15_000
        locked { while (!done && !isClosed) if (!pause(end)) throw TimedOut(); if (!done || bad != null) throw IOException(bad ?: "closed", null) }
    }

    override val waiting get() = locked { got.size > at }
    override fun close() { locked { if (isClosed) return; isClosed = true; ended = true; change.broadcast() }; nw_connection_cancel(link) }
}

/** Network.framework only takes a client certificate from the app's own keychain. */
private object Keychain {
    fun identity(id: Identity): SecIdentityRef {
        find(id.cert)?.let { return it }
        val key = Sys.key(id.key)
        val a = Sys.dict(kSecValueRef to key, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { SecItemAdd(it, null) }
        val cert = Sys.cfData(id.cert) { SecCertificateCreateWithData(null, it) } ?: throw IOException("bad certificate", null)
        val b = Sys.dict(kSecValueRef to cert, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { SecItemAdd(it, null) }
        CFRelease(key); CFRelease(cert)
        return find(id.cert) ?: throw IOException("keychain $a $b", null)
    }

    private fun find(cert: ByteArray): SecIdentityRef? = memScoped {
        val out = alloc<CFTypeRefVar>()
        if (Sys.dict(kSecClass to kSecClassIdentity, kSecReturnRef to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitAll) { SecItemCopyMatching(it, out.ptr) } != errSecSuccess) return null
        val all: CFArrayRef = out.value!!.reinterpret()
        try {
            for (i in 0 until CFArrayGetCount(all)) {
                val x: SecIdentityRef = CFArrayGetValueAtIndex(all, i)!!.reinterpret()
                val c = alloc<SecCertificateRefVar>()
                if (SecIdentityCopyCertificate(x, c.ptr) != errSecSuccess) continue
                val same = Sys.take(SecCertificateCopyData(c.value)).contentEquals(cert)
                CFRelease(c.value)
                if (same) { CFRetain(x); return x }
            }
            null
        } finally { CFRelease(all) }
    }
}

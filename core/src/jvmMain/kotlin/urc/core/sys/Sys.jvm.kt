package urc.core.sys

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.*
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.security.*
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.*

actual typealias IOException = java.io.IOException
actual typealias Lock = ReentrantLock

actual object Sys {
    private val secure = SecureRandom()
    actual fun now() = System.currentTimeMillis()
    actual fun sleep(ms: Long) = Thread.sleep(ms)
    actual fun thread(name: String, block: () -> Unit) { Thread(block, name).apply { isDaemon = true }.start() }
    actual fun random(n: Int) = ByteArray(n).also { secure.nextBytes(it) }

    actual fun resolve(host: String): String? = try { InetAddress.getByName(host).hostAddress?.substringBefore('%') } catch (_: UnknownHostException) { null }

    actual fun connect(ip: String, port: Int, timeoutMs: Int, tls: Tls?): Wire {
        val s = Socket(Proxy.NO_PROXY)
        try {
            s.connect(InetSocketAddress(ip, port), timeoutMs); s.soTimeout = timeoutMs; s.tcpNoDelay = true
            if (tls == null) return SocketWire(s, null)
            val x = context(tls).socketFactory.createSocket(s, ip, port, true) as SSLSocket
            // Older sets only speak old versions of the protocol.
            x.enabledProtocols = x.supportedProtocols.filter { it.startsWith("TLS") }.toTypedArray()
            x.useClientMode = true; x.startHandshake()
            return SocketWire(x, x.session.peerCertificates[0].encoded)
        } catch (e: java.io.IOException) {
            runCatching { s.close() }
            var c: Throwable? = e
            while (c != null) { if (c is CertificateException) throw NotAccepted(e); c = c.cause }
            throw if (e is SocketTimeoutException) TimedOut(e) else e
        }
    }

    private class SocketWire(private val s: Socket, override val certificate: ByteArray?) : Wire {
        private val input = BufferedInputStream(s.getInputStream(), 16_384)
        private val output = s.getOutputStream()
        override var timeoutMs: Int get() = s.soTimeout; set(v) { s.soTimeout = v }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = try { input.read(b, off, len) } catch (e: SocketTimeoutException) { throw TimedOut(e) }
            if (n < 0) throw EndOfStream()
            return n
        }
        override fun write(b: ByteArray) = synchronized(output) { output.write(b); output.flush() }
        override val waiting get() = input.available() > 0
        override val isClosed get() = s.isClosed
        override fun close() = s.close()
    }

    private fun context(tls: Tls): SSLContext {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (!tls.accept(chain[0].encoded)) throw CertificateException("certificate changed")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val keys = tls.identity?.let { id ->
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(id.cert.inputStream()) as X509Certificate
            val key = privateKey(id.key)
            arrayOf<KeyManager>(object : X509ExtendedKeyManager() {
                override fun getClientAliases(t: String?, i: Array<Principal>?) = arrayOf("urc")
                override fun chooseClientAlias(t: Array<String>?, i: Array<Principal>?, s: Socket?) = "urc"
                override fun chooseEngineClientAlias(t: Array<String>?, i: Array<Principal>?, e: SSLEngine?) = "urc"
                override fun getServerAliases(t: String?, i: Array<Principal>?): Array<String>? = null
                override fun chooseServerAlias(t: String?, i: Array<Principal>?, s: Socket?): String? = null
                override fun getCertificateChain(a: String?) = arrayOf(cert)
                override fun getPrivateKey(a: String?) = key
            })
        }
        return SSLContext.getInstance("TLS").apply { init(keys, arrayOf(trust), secure) }
    }

    actual fun datagram(broadcast: Boolean): Datagram {
        val s = DatagramSocket().also { it.broadcast = broadcast }
        return object : Datagram {
            private val b = ByteArray(9000)
            override fun send(data: ByteArray, ip: String, port: Int) = s.send(DatagramPacket(data, data.size, InetAddress.getByName(ip), port))
            override fun receive(ms: Int): Packet? {
                s.soTimeout = ms.coerceAtLeast(1)
                val p = DatagramPacket(b, b.size)
                try { s.receive(p) } catch (_: SocketTimeoutException) { return null }
                return Packet(p.address.hostAddress!!.substringBefore('%'), b.copyOf(p.length))
            }
            override fun close() = s.close()
        }
    }

    actual fun openPorts(hosts: List<String>, ports: List<Int>, timeoutMs: Int, on: (String, Int) -> Unit) {
        val all = ArrayDeque<Pair<String, Int>>().apply { for (h in hosts) for (p in ports) addLast(h to p) }
        Selector.open().use { sel ->
            val ends = HashMap<SelectionKey, Long>()
            fun drop(k: SelectionKey) { ends.remove(k); k.cancel(); runCatching { k.channel().close() } }
            while (all.isNotEmpty() || ends.isNotEmpty()) {
                while (ends.size < 256 && all.isNotEmpty()) {
                    val (h, p) = all.removeFirst()
                    val c = try { SocketChannel.open() } catch (_: java.io.IOException) { all.addFirst(h to p); break }
                    try {
                        c.configureBlocking(false)
                        if (c.connect(InetSocketAddress(h, p))) { on(h, p); c.close() }
                        else ends[c.register(sel, SelectionKey.OP_CONNECT, h to p)] = now() + timeoutMs
                    } catch (_: java.io.IOException) { c.close() }
                }
                sel.select(50)
                for (k in sel.selectedKeys().toList()) {
                    @Suppress("UNCHECKED_CAST") val at = k.attachment() as Pair<String, Int>
                    val ok = try { (k.channel() as SocketChannel).finishConnect() } catch (_: java.io.IOException) { false }
                    drop(k)
                    if (ok) on(at.first, at.second)
                }
                sel.selectedKeys().clear()
                val t = now()
                for (k in ends.filterValues { it < t }.keys) drop(k)
            }
        }
    }

    actual fun sha1(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(b)
    actual fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    actual fun md5(b: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(b)
    actual fun aesCbc(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray = Cipher.getInstance("AES/CBC/NoPadding")
        .apply { init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)

    // Java keeps RSA keys in a PKCS#8 envelope around the PKCS#1 key.
    actual fun rsaKey(): ByteArray {
        val k = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
        return Der.items(Der.items(k)[0].body)[2].body
    }
    internal fun privateKey(pkcs1: ByteArray): PrivateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(
        Der.tlv(0x30, byteArrayOf(2, 1, 0), "300d06092a864886f70d0101010500".unhex(), Der.tlv(4, pkcs1))))

    actual fun rsaSign(key: ByteArray, digest: ByteArray): ByteArray {
        val prefix = (if (digest.size == 20) "3021300906052b0e03021a05000414" else "3031300d060960864801650304020105000420").unhex()
        return Signature.getInstance("NONEwithRSA").apply { initSign(privateKey(key)); update(prefix + digest) }.sign()
    }

    actual fun inflate(b: ByteArray): ByteArray {
        val inf = Inflater(); inf.setInput(b)
        val out = ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && inf.needsInput()) break
            out.write(buf, 0, n)
        }
        inf.end()
        return out.toByteArray()
    }
}

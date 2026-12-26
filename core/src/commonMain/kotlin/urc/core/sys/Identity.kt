package urc.core.sys

import kotlin.io.encoding.Base64

/** Just enough DER for keys and certificates. */
internal object Der {
    fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        val n = body.size
        val len = when { n < 128 -> byteArrayOf(n.toByte()); n < 256 -> byteArrayOf(-127, n.toByte()); else -> byteArrayOf(-126, (n shr 8).toByte(), n.toByte()) }
        return byteArrayOf(tag.toByte()) + len + body
    }

    class Item(val tag: Int, val body: ByteArray, val whole: ByteArray)

    fun items(b: ByteArray): List<Item> {
        val out = ArrayList<Item>(); var i = 0
        while (i + 1 < b.size) {
            val start = i
            val tag = b.u8(i++); var n = b.u8(i++)
            if (n >= 128) { val k = n and 127; n = 0; repeat(k) { n = (n shl 8) or b.u8(i++) } }
            if (n < 0 || i + n > b.size) throw IOException("bad certificate", null)
            out += Item(tag, b.copyOfRange(i, i + n), b.copyOfRange(start, i + n)); i += n
        }
        return out
    }

    /** Positive number without its leading zero. */
    fun unsigned(b: ByteArray) = if (b.size > 1 && b[0].toInt() == 0) b.copyOfRange(1, b.size) else b
}

/** This phone's own key pair and the certificate it made for it, created on first use and kept with the paired device. */
class Identity(val key: ByteArray, val cert: ByteArray) {
    val modulus: ByteArray get() = publicKey(cert).first
    val exponent: ByteArray get() = publicKey(cert).second

    companion object {
        private val RSA = "2a864886f70d010101".unhex()
        private val SHA256_RSA = "2a864886f70d01010b".unhex()

        /** Key number and exponent out of any RSA certificate. */
        fun publicKey(cert: ByteArray): Pair<ByteArray, ByteArray> {
            val tbs = Der.items(Der.items(Der.items(cert)[0].body)[0].body)
            // version is optional, then: serial, algorithm, issuer, dates, subject, public key
            val key = Der.items(tbs[if (tbs[0].tag == 0xA0) 6 else 5].body)
            if (!Der.items(key[0].body)[0].body.contentEquals(RSA)) throw IOException("not an RSA key", null)
            val n = Der.items(Der.items(key[1].body.copyOfRange(1, key[1].body.size))[0].body)
            return Der.unsigned(n[0].body) to Der.unsigned(n[1].body)
        }

        /** Self-signed certificate written by hand, so no extra library has to be shipped for it. */
        fun create(): Identity {
            val key = Sys.rsaKey()
            val (_, n, e) = Der.items(Der.items(key)[0].body)
            fun oid(b: ByteArray) = Der.tlv(6, b)
            val alg = Der.tlv(0x30, oid(SHA256_RSA), Der.tlv(5))
            val name = Der.tlv(0x30, Der.tlv(0x31, Der.tlv(0x30, oid(byteArrayOf(0x55, 4, 3)), Der.tlv(0x0C, "atvremote".encodeToByteArray()))))
            // Backdated: many TVs lose their clock when unplugged.
            val dates = Der.tlv(0x30, Der.tlv(0x17, "200101000000Z".encodeToByteArray()), Der.tlv(0x17, "491231235959Z".encodeToByteArray()))
            val serial = Der.tlv(2, Sys.random(8).also { it[0] = (it[0].toInt() and 0x3F or 0x40).toByte() })
            val public = Der.tlv(0x30, Der.tlv(0x30, oid(RSA), Der.tlv(5)), Der.tlv(3, byteArrayOf(0), Der.tlv(0x30, n.whole, e.whole)))
            // Basic constraints and an alternative name, as the TV's own phone app has them.
            fun ext(id: Int, critical: Boolean, v: ByteArray) =
                Der.tlv(0x30, oid(byteArrayOf(0x55, 0x1D, id.toByte())), if (critical) byteArrayOf(1, 1, -1) else ByteArray(0), Der.tlv(4, v))
            val extensions = Der.tlv(0xA3, Der.tlv(0x30,
                ext(0x13, true, Der.tlv(0x30, byteArrayOf(1, 1, -1), byteArrayOf(2, 1, 0))),
                ext(0x11, false, Der.tlv(0x30, Der.tlv(0x82, "atvremote".encodeToByteArray())))))
            val tbs = Der.tlv(0x30, Der.tlv(0xA0, byteArrayOf(2, 1, 2)), serial, alg, name, dates, name, public, extensions)
            val sig = Sys.rsaSign(key, Sys.sha256(tbs))
            return Identity(key, Der.tlv(0x30, tbs, alg, Der.tlv(3, byteArrayOf(0), sig)))
        }

        fun of(get: (String) -> String?, set: (String, String) -> Unit): Identity {
            val k = get("privateKey"); val c = get("clientCert")
            if (k != null && c != null) return Identity(Base64.decode(k), Base64.decode(c))
            return create().also { set("privateKey", Base64.encode(it.key)); set("clientCert", Base64.encode(it.cert)) }
        }
    }
}

/** Big numbers as Android's debug bridge wants its keys: -1/n mod 2^32 and 2^4096 mod n, both little-endian. */
internal object AdbNumbers {
    fun n0inv(modulus: ByteArray): Int {
        val n = modulus.reversedArray().le32(0)
        var x = 1
        repeat(5) { x *= 2 - n * x } // Newton: doubles the correct bits each time
        return -x
    }

    fun rr(modulus: ByteArray): ByteArray {
        val little = modulus.reversedArray()
        val n = LongArray(65) { if (it < 64) little.le32(it * 4).toLong() and 0xFFFFFFFFL else 0L }
        val r = LongArray(65); r[0] = 1
        repeat(4096) {
            var carry = 0L
            for (i in r.indices) { val v = (r[i] shl 1) or carry; r[i] = v and 0xFFFFFFFFL; carry = v ushr 32 }
            var more = true
            for (i in 64 downTo 0) if (r[i] != n[i]) { more = r[i] > n[i]; break }
            if (more) { var borrow = 0L; for (i in r.indices) { val v = r[i] - n[i] - borrow; r[i] = v and 0xFFFFFFFFL; borrow = if (v < 0) 1 else 0 } }
        }
        val out = Bytes(); for (i in 0 until 64) out.le(r[i], 4)
        return out.done()
    }
}

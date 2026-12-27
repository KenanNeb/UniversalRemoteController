package urc.core

import urc.core.sys.*
import kotlin.test.*

/** The iPhone half of Sys against known answers. */
class SysTest {
    @Test fun digests() {
        val b = "abc".encodeToByteArray()
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Sys.sha1(b).hex())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sys.sha256(b).hex())
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Sys.md5(b).hex())
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", Sys.md5(ByteArray(0)).hex())
    }

    @Test fun aes() { // NIST SP 800-38A F.2.1
        val k = "2b7e151628aed2a6abf7158809cf4f3c".unhex(); val iv = ByteArray(16) { it.toByte() }
        val p = "6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51".unhex()
        val c = "7649abac8119b246cee98e9b12e9197d5086cb9b507219ee95db113a917678b2"
        assertEquals(c, Sys.aesCbc(true, k, iv, p).hex())
        assertEquals(p.hex(), Sys.aesCbc(false, k, iv, c.unhex()).hex())
    }

    @Test fun rsa() {
        val k = Sys.rsaKey()
        assertEquals(0x30, k[0].toInt())
        assertEquals(256, Sys.rsaSign(k, ByteArray(20)).size)
        assertEquals(256, Sys.rsaSign(k, ByteArray(32)).size)
        assertTrue(Identity.create().cert.size > 500)
    }

    @Test fun unpack() = assertEquals("hello hello hello hello", Sys.inflate("789ccb48cdc9c957c8402701680308b1".unhex()).decodeToString())

    @Test fun sockets() {
        val a = Sys.datagram()
        assertNull(a.receive(50)); a.close()
        assertFailsWith<IOException> { Sys.connect("127.0.0.1", 1, 2000) }
        val open = ArrayList<Int>()
        Sys.openPorts(listOf("127.0.0.1"), listOf(1, 2, 3), 300) { _, p -> open += p }
        assertTrue(open.isEmpty())
        assertEquals("127.0.0.1", Sys.resolve("localhost"))
    }
}

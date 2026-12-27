package urc.core

import urc.core.net.*
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*

/**
 * Talks to a real Android system (an emulator in GitHub Actions) instead of a stand-in. Skipped elsewhere.
 * `adb` only plays the person in front of the TV: it reads the code from the screen and presses "Allow".
 */
class RealAndroidTest {
    private fun adb(vararg a: String): String {
        val p = ProcessBuilder(listOf("adb", "-s", "emulator-5554") + a).redirectErrorStream(true).start()
        val t = p.inputStream.bufferedReader().readText(); p.waitFor(20, TimeUnit.SECONDS); return t
    }
    private fun screen(): String { adb("shell", "uiautomator", "dump", "/sdcard/ui.xml"); return adb("shell", "cat", "/sdcard/ui.xml") }
    private fun volume() = Regex("volume is (\\d+)").find(adb("shell", "cmd", "media_session", "volume", "--stream", "3", "--get"))!!.groupValues[1].toInt()

    @Test fun `adb remote against a real adbd`() {
        if (System.getenv("REAL_ADB") == null) return
        val cfg = DeviceConfig("127.0.0.1", 5555)
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        thread(isDaemon = true) {
            while (!done.get()) {
                val s = screen()
                // Ticked, the phone is remembered; without the tick Android asks again on every connection.
                Regex("checkable=\"true\" checked=\"false\"[^>]*bounds=\"\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]\"").find(s)?.takeIf { "debugging" in s }?.let { m ->
                    val (a, b, c, d) = m.destructured
                    adb("shell", "input", "tap", "${(a.toInt() + c.toInt()) / 2}", "${(b.toInt() + d.toInt()) / 2}")
                }
                Regex("text=\"(?:Always allow|Allow|OK)\"[^>]*class=\"android.widget.Button\"[^>]*bounds=\"\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]\"").find(s)?.let { m ->
                    asked.set(true); val (a, b, c, d) = m.destructured
                    adb("shell", "input", "tap", "${(a.toInt() + c.toInt()) / 2}", "${(b.toInt() + d.toInt()) / 2}")
                }
                Thread.sleep(500)
            }
        }
        AdbRemote(cfg).use { r ->
            r.connect(); done.set(true)
            println("ADB: the phone asked on its screen: ${asked.get()}")
            assertTrue(r.shell("getprop ro.product.model").isNotBlank())
            repeat(3) { r.press(Key.VOL_DOWN) }
            val v = volume(); r.press(Key.VOL_UP); Thread.sleep(500)
            assertEquals(v + 1, volume(), "volume up"); println("ADB: volume $v -> ${volume()}")
        }
        AdbRemote(cfg, acceptMs = 3000).use { it.connect() } // known key: no question this time
    }

    @Test fun `android tv remote against the real tv service`() {
        if (System.getenv("REAL_TV") == null) return
        adb("forward", "tcp:6466", "tcp:6466"); adb("forward", "tcp:6467", "tcp:6467")
        val cfg = DeviceConfig("127.0.0.1", 6466)
        AndroidTv.pair(cfg).use { p ->
            var code: String? = null
            val end = System.currentTimeMillis() + 40_000
            while (code == null && System.currentTimeMillis() < end) {
                val texts = Regex("text=\"([^\"]*)\"").findAll(screen()).map { it.groupValues[1].replace(" ", "") }.toList()
                code = texts.firstOrNull { Regex("[0-9A-F]{6}").matches(it) }
                    ?: texts.filter { Regex("[0-9A-F]").matches(it) }.joinToString("").takeIf { it.length == 6 }
                Thread.sleep(700)
            }
            assertNotNull(code, "no code on the screen: " + screen().take(3000))
            p.finish(code); println("TV: paired with the code from the screen")
        }
        runCatching { AndroidTv(cfg).use { it.connect() } }.onFailure {
            println("TV: first connection: $it")
            val uid = Regex("uid:(\\d+)").find(adb("shell", "pm", "list", "packages", "-U", "com.google.android.tv.remote.service"))?.groupValues?.get(1)
            println(adb("shell", "logcat", "-d", "-t", "400", "--uid=$uid").takeLast(9000))
            // Another program with the very same certificate, to tell a fault here from one in the TV image.
            fun pem(name: String, kind: String, b: ByteArray) = java.io.File.createTempFile(name, ".pem").apply { writeText("-----BEGIN $kind-----\n" + java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(b) + "\n-----END $kind-----\n") }.path
            val id = cfg.identity(); val c = pem("cert", "CERTIFICATE", id.cert); val k = pem("key", "RSA PRIVATE KEY", id.key)
            for (extra in listOf("-tls1_2 -cert $c -key $k", "-tls1_3 -cert $c -key $k", "-tls1_2")) println("TV: openssl $extra: " +
                ProcessBuilder("sh", "-c", "sleep 3 | timeout 10 openssl s_client -connect 127.0.0.1:${cfg.port} $extra 2>&1 | grep -vE '^[A-Za-z0-9+/=]{64}$' | head -40").start().inputStream.reader().readText())
            println(adb("shell", "logcat", "-d", "-t", "3000").lines().filter { l -> listOf("AtvRemote", "SSL", "onscrypt", "TvRemote", "Tls").any { it in l } }.takeLast(60).joinToString("\n"))
            adb("shell", "am", "force-stop", "com.google.android.tv.remote.service"); Thread.sleep(15_000)
            println(adb("shell", "cat /proc/net/tcp6 | grep -iE ':194[23] '"))
        }
        AndroidTv(cfg).use { r ->
            val t = System.currentTimeMillis(); r.connect(); println("TV: connected after ${System.currentTimeMillis() - t} ms, volume ${r.volume()}")
            repeat(2) { r.press(Key.VOL_DOWN) }; Thread.sleep(1500)
            val v = volume(); r.press(Key.VOL_UP); Thread.sleep(1500)
            println("TV: volume $v -> ${volume()}"); assertEquals(v + 1, volume())
        }
    }
}

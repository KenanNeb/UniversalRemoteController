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
            // The TV image on GitHub closes this port on everybody before a single byte of answer. openssl tells whether that is
            // still the reason; then the second half cannot be tried here. Any other failure is ours.
            val o = ProcessBuilder("sh", "-c", "sleep 3 | timeout 10 openssl s_client -connect 127.0.0.1:${cfg.port} -tls1_2 2>&1").start().inputStream.reader().readText()
            org.junit.jupiter.api.Assumptions.assumeFalse("handshake has read 0 bytes" in o, "the TV image drops every connection, openssl's too")
        }
        AndroidTv(cfg).use { r ->
            val t = System.currentTimeMillis(); r.connect(); println("TV: connected after ${System.currentTimeMillis() - t} ms, volume ${r.volume()}")
            repeat(2) { r.press(Key.VOL_DOWN) }; Thread.sleep(1500)
            val v = volume(); r.press(Key.VOL_UP); Thread.sleep(1500)
            println("TV: volume $v -> ${volume()}"); assertEquals(v + 1, volume())
        }
    }
}

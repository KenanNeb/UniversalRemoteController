package urc.walk

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Walks through the real, shrunk app the way a person would. */
@RunWith(AndroidJUnit4::class)
class AppTest {
    private val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val context: Context = InstrumentationRegistry.getInstrumentation().context

    private fun see(s: BySelector, what: String, ms: Long = 15_000): UiObject2 {
        val end = System.currentTimeMillis() + ms
        while (true) {
            ui.wait(Until.findObject(s), 5_000)?.let { return it }
            // A busy test computer: Android itself asks whether to wait for one of its own parts.
            ui.findObject(By.res("android", "aerr_wait"))?.let { runCatching { it.click() } }
            if (System.currentTimeMillis() > end) break
        }
        shot("missing")
        val seen = ui.findObjects(By.textStartsWith("")).mapNotNull { runCatching { it.text }.getOrNull() }
        throw AssertionError("not on screen: $what; there is $seen in ${ui.currentPackageName}")
    }
    /** A list may be redrawn between finding an item and touching it. */
    private fun click(s: BySelector, what: String) {
        repeat(4) { try { see(s, what).click(); return } catch (_: StaleObjectException) { ui.waitForIdle() } }
        see(s, what).click()
    }
    private fun tap(text: String) = click(By.text(text), text)
    private fun press(label: String) = click(By.desc(label), label)
    private fun shot(name: String) {
        ui.waitForIdle()
        val dir = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        ui.takeScreenshot(File(dir, "$name.png"))
    }

    private fun start() {
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName("com.universalremote.pult", "urc.app.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    @Test fun addDevicesAndUseThem() {
        start()
        // Any phone language: the first screen always has the settings button, where the language is set.
        see(By.desc(java.util.regex.Pattern.compile("Settings|Parametrlər|Ayarlar|Настройки")), "settings", 90_000).click()
        tap("Azərbaycanca"); shot("settings"); press("Geri")
        shot("home-empty")

        tap("Cihaz əlavə et"); shot("add")
        tap("İnfraqırmızı"); tap("Televizor"); shot("brands")
        tap("Arçelik"); shot("try")
        tap("Xeyr, növbəti"); tap("Bəli, işləyir"); tap("Yadda saxla")
        press("Səsi artır"); press("Yandır/söndür"); shot("tv")
        press("Geri")

        tap("Cihaz əlavə et"); tap("İnfraqırmızı"); tap("Kondisioner")
        see(By.clazz("android.widget.EditText"), "brand search").text = "beko"; tap("Beko")
        tap("Bəli, işləyir"); tap("Yadda saxla")
        press("Yandır"); press("İstilik −"); see(By.text("23°"), "23°"); shot("ac")
        press("Geri"); shot("home")

        tap("Cihaz əlavə et"); tap("Wi‑Fi"); see(By.text("Yenidən axtar"), "scan finished", 40_000); shot("wifi")
        press("Geri"); press("Geri")

        // The emulator has no infrared light, so the sound plug sends from here on.
        press("Parametrlər"); tap("Səs yuvasına taxılan adapter (səsi tam aç)"); press("Geri")
        see(By.text("Arçelik televizor"), "saved TV").click(); press("Səsi artır"); press("Geri")

        // Driving: a helicopter by infrared, and the list of what can be driven.
        tap("Cihaz əlavə et"); tap("Maşın, dron, vertolyot"); shot("vehicles")
        tap("Syma S107 / S105"); see(By.textContains("Yadda saxla"), "save"); shot("helicopter-setup"); tap("Yadda saxla")
        see(By.desc("Dayandır"), "stop button"); shot("helicopter"); press("Dayandır")
        press("Geri")

        // Everything is still there after a restart.
        start(); see(By.text("Arçelik televizor"), "saved TV"); see(By.text("Beko kondisioner"), "saved AC").click(); see(By.text("23°"), "saved temperature")
    }
}

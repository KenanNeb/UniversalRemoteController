package urc.app

import android.content.Context
import android.hardware.ConsumerIrManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.OpenableColumns
import urc.app.ui.BtKeyboard
import urc.app.ui.Phone
import urc.core.ir.IrDb
import urc.core.ir.IrSignal
import urc.core.net.IrSender
import java.io.File
import java.net.Inet4Address
import java.util.Locale

class AndroidPhone(private val context: Context) : Phone {
    private val irManager = context.getSystemService(ConsumerIrManager::class.java)?.takeIf { it.hasIrEmitter() }

    override val ir: IrSender? = irManager?.let { m ->
        object : IrSender {
            private val ranges = runCatching { m.carrierFrequencies?.toList() }.getOrNull().orEmpty()
            override fun send(s: IrSignal) {
                // A phone that cannot do exactly this carrier gets the nearest one it can; receivers tolerate a little.
                val f = if (ranges.isEmpty() || ranges.any { s.frequency in it.minFrequency..it.maxFrequency }) s.frequency
                else ranges.flatMap { listOf(it.minFrequency, it.maxFrequency) }.minBy { kotlin.math.abs(it - s.frequency) }
                m.transmit(f, s.pattern)
            }
        }
    }

    val bt: BtHid? = if (Build.VERSION.SDK_INT >= 28) BtHid.create(context) else null
    override val bluetooth: BtKeyboard? get() = bt

    override val db: IrDb by lazy {
        val a = context.assets
        IrDb(a.open("irdb/index.json").use { it.reader().readText() }) { offset, length ->
            a.openFd("irdb/data.bin").use { fd ->
                fd.createInputStream().use { s ->
                    var left = offset.toLong()
                    while (left > 0) { val n = s.skip(left); if (n <= 0) throw java.io.EOFException(); left -= n }
                    ByteArray(length).also { b -> var o = 0; while (o < length) { val n = s.read(b, o, length - o); if (n < 0) throw java.io.EOFException(); o += n } }
                }
            }
        }
    }

    override val systemLanguage: String get() = context.resources.configuration.locales[0]?.language ?: Locale.getDefault().language

    override val canAskEverybody get() = true
    override fun network(): Pair<String, Int>? {
        val c = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION") val all = listOfNotNull(c.activeNetwork) + c.allNetworks
        for (n in all) {
            val caps = c.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            c.getLinkProperties(n)?.linkAddresses?.forEach { a -> (a.address as? Inet4Address)?.hostAddress?.let { return it to a.prefixLength } }
        }
        return null
    }

    override fun <R> multicast(block: () -> R): R {
        val lock = context.getSystemService(WifiManager::class.java)?.createMulticastLock("urc")
        lock?.setReferenceCounted(false)
        runCatching { lock?.acquire() }
        try { return block() } finally { runCatching { lock?.release() } }
    }

    private fun file(name: String) = File(context.filesDir, name)
    override fun read(name: String): String? = file(name).takeIf { it.exists() }?.readText()
    override fun write(name: String, text: String?) {
        if (text == null) { file(name).delete(); return }
        // Written aside first, so a crash cannot leave half a file.
        val t = file("$name.new")
        t.writeText(text)
        t.renameTo(file(name))
    }

    private val vibrator = context.getSystemService(Vibrator::class.java)
    override fun vibrate() {
        val e = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK) else VibrationEffect.createOneShot(18, 90)
        runCatching { vibrator?.vibrate(e) }
    }

    var openFile: () -> Unit = {}
    private var waiting: ((String, String) -> Unit)? = null
    override fun pickRemoteFile(done: (String, String) -> Unit) { waiting = done; openFile() }

    fun fileChosen(uri: Uri) {
        val r = context.contentResolver
        val name = runCatching {
            r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "remote.ir"
        val text = runCatching {
            r.openInputStream(uri)!!.use { s ->
                val b = ByteArray(2_000_000); var n = 0
                while (n < b.size) { val k = s.read(b, n, b.size - n); if (k < 0) break; n += k }
                String(b, 0, n)
            }
        }.getOrDefault("")
        waiting?.invoke(name, text); waiting = null
    }

    fun close() { bt?.close() }
}

@file:OptIn(ExperimentalForeignApi::class)

package urc.ios

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject
import urc.app.ui.Adapter
import urc.app.ui.Phone
import urc.core.net.*
import urc.core.sys.toBytes

class ApplePhone : Phone {
    // iPhones have no infrared light of their own that apps may use, and do not let apps act as a Bluetooth keyboard.
    override val ir get() = null
    override val bluetooth get() = null

    override var adapter by mutableStateOf<Adapter?>(null); private set
    private val socket = AppleAdapter({ name, details, sender -> adapter = Adapter(name, details, sender) }, { adapter = null })
    fun look() = socket.look()

    override val sound: IrSender = AppleSound()
    private val radio = AppleBle()
    override val ble: Ble get() = radio
    override fun allowBle(done: (Boolean) -> Unit) = radio.allow(done)

    override val db by lazy { AppleFiles.db() }
    override val systemLanguage get() = (NSLocale.preferredLanguages.firstOrNull() as? String ?: "en").substringBefore('-')
    override fun network() = AppleFiles.network()
    // Asking everybody at once needs a special permission from Apple, so every address is asked by itself.
    override val canAskEverybody get() = false
    override fun <R> multicast(block: () -> R): R = block()
    override fun read(name: String) = AppleFiles.read(name)
    override fun write(name: String, text: String?) = AppleFiles.write(name, text)

    private val click by lazy { UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleLight) }
    override fun vibrate() = click.impactOccurred()

    var top: UIViewController? = null
    private var picker: NSObject? = null // the system keeps no hold on it
    override fun pickRemoteFile(done: (String, String) -> Unit) {
        val p = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
        val answer = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                val u = didPickDocumentsAtURLs.firstOrNull() as? NSURL ?: return
                val d = NSData.dataWithContentsOfURL(u)?.takeIf { it.length < 2_000_000uL }
                done(u.lastPathComponent ?: "remote.ir", d?.toBytes()?.decodeToString().orEmpty())
            }
        }
        picker = answer; p.delegate = answer
        top?.presentViewController(p, true, null)
    }
}

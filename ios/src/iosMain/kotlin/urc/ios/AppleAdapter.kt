@file:OptIn(ExperimentalForeignApi::class)

package urc.ios

import kotlinx.cinterop.*
import platform.ExternalAccessory.*
import platform.Foundation.*
import urc.core.net.*
import urc.core.sys.*
import kotlin.concurrent.Volatile

/**
 * Infrared adapters in the iPhone's socket. iOS shows an app only adapters whose protocol name stands in Info.plist,
 * and it hands over a finished connection, so no permission is asked.
 */
class AppleAdapter(private val changed: (name: String, details: String, sender: IrSender?) -> Unit, private val gone: () -> Unit) {
    private var session: Session? = null
    private var id: ULong? = null

    init {
        val c = NSNotificationCenter.defaultCenter
        for (n in listOf(EAAccessoryDidConnectNotification, EAAccessoryDidDisconnectNotification))
            c.addObserverForName(n, null, NSOperationQueue.mainQueue) { look() }
        EAAccessoryManager.sharedAccessoryManager().registerForLocalNotifications()
        look()
    }

    fun look() {
        val all = EAAccessoryManager.sharedAccessoryManager().connectedAccessories.filterIsInstance<EAAccessory>().filter { it.connected }
        val known = all.firstOrNull { PROTOCOL in it.protocolStrings }
        val a = known ?: all.firstOrNull()
        if (a != null && a.connectionID == id) return
        session?.close(); session = null; id = a?.connectionID
        if (a == null) { gone(); return }
        val details = listOf(a.manufacturer, a.name, a.modelNumber).filter { it.isNotBlank() }.distinct().joinToString(" ") +
            " · " + a.protocolStrings.joinToString().ifEmpty { "-" }
        val s = known?.let { runCatching { Session(it) }.getOrNull() }
        session = s
        changed(a.name.ifBlank { UsbIr.Family.ELKSMART.title }, details, s?.let { ElkSmart(it, usb = false) })
    }

    /** The streams belong to one thread with a run loop; reading and writing go through queues. */
    private class Session(accessory: EAAccessory) : Pipe {
        private val s = EASession(accessory, PROTOCOL)
        private val input = s.inputStream ?: throw IOException("no session", null)
        private val output = s.outputStream ?: throw IOException("no session", null)
        private val received = Inbox<ByteArray>()
        private val toSend = Inbox<ByteArray>()
        private val sent = Inbox<Unit>()
        @Volatile private var open = true

        init {
            Sys.thread("adapter") {
                val loop = NSRunLoop.currentRunLoop
                val streams = listOf<NSStream>(input, output)
                for (x in streams) { x.scheduleInRunLoop(loop, NSDefaultRunLoopMode); x.open() }
                val part = ByteArray(2048)
                var out: ByteArray? = null; var at = 0
                while (open) autoreleasepool {
                    loop.runMode(NSDefaultRunLoopMode, NSDate.dateWithTimeIntervalSinceNow(0.004))
                    while (input.hasBytesAvailable) {
                        val n = part.usePinned { input.read(it.addressOf(0).reinterpret(), part.size.convert()) }.toInt()
                        if (n <= 0) break
                        received.put(part.copyOf(n))
                    }
                    if (out == null) { out = toSend.poll(0); at = 0 }
                    // The system takes as much as fits; the rest follows when there is room again.
                    while (out != null && output.hasSpaceAvailable) {
                        val b = out!!
                        val n = b.usePinned { output.write(it.addressOf(at).reinterpret(), (b.size - at).convert()) }.toInt()
                        if (n <= 0) break
                        at += n
                        if (at == b.size) { out = null; sent.put(Unit) }
                    }
                }
                for (x in streams) { x.close(); x.removeFromRunLoop(loop, NSDefaultRunLoopMode) }
            }
        }

        override fun write(b: ByteArray) {
            if (!open) throw RemoteException(Problem.UNREACHABLE, "adapter")
            while (sent.poll(0) != null) { /* late confirmations */ }
            toSend.put(b)
            sent.poll(2000) ?: throw RemoteException(Problem.UNREACHABLE, "adapter")
        }
        override fun read(ms: Int): ByteArray? = received.poll(ms.toLong())
        fun close() { open = false }
    }

    companion object { const val PROTOCOL = "com.OCRUSTAR.protocol" }
}

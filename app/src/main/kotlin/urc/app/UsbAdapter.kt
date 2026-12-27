package urc.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import urc.app.ui.Adapter
import urc.core.net.*

/** Watches the phone's socket for infrared adapters, with the system's own USB functions. */
class UsbAdapter(private val context: Context) {
    var adapter by mutableStateOf<Adapter?>(null); private set
    private val usb = context.getSystemService(UsbManager::class.java)
    private var device: UsbDevice? = null
    private var connection: UsbDeviceConnection? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = look()
    }

    init {
        val f = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(context, receiver, f, ContextCompat.RECEIVER_EXPORTED) // sent by the system
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ALLOWED), ContextCompat.RECEIVER_NOT_EXPORTED)
        look()
    }

    /** Called again whenever something is plugged in or out, or the person answered the permission question. */
    fun look() {
        val all = runCatching { usb?.deviceList?.values?.toList() }.getOrNull().orEmpty()
        // A known adapter wins over anything else on a hub; plain storage, keyboards and hubs are of no interest.
        val d = all.firstOrNull { UsbIr.family(it.vendorId, it.productId) != null }
            ?: all.firstOrNull { x -> (0 until x.interfaceCount).any { x.getInterface(it).interfaceClass in setOf(UsbConstants.USB_CLASS_VENDOR_SPEC, UsbConstants.USB_CLASS_COMM) } }
        if (d == null) { shut(); device = null; adapter = null; return }
        if (d.deviceName == device?.deviceName && adapter?.sender != null) return
        shut(); device = d
        val family = UsbIr.family(d.vendorId, d.productId)
        val details = "USB %04X:%04X".format(d.vendorId, d.productId) + listOfNotNull(d.manufacturerName, d.productName).joinToString(" ").let { if (it.isBlank()) "" else " · $it" }
        adapter = when {
            family == null -> Adapter(d.productName ?: "USB", details, null)
            usb?.hasPermission(d) == true -> Adapter(family.title, details, runCatching { open(d) }.getOrNull())
            else -> Adapter(family.title, details, null) { ask(d) }
        }
    }

    private fun ask(d: UsbDevice) {
        val i = Intent(ALLOWED).setPackage(context.packageName)
        // The system adds its answer to this intent, so it may not be immutable.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        usb?.requestPermission(d, PendingIntent.getBroadcast(context, 0, i, flags))
    }

    private fun open(d: UsbDevice): IrSender {
        for (n in 0 until d.interfaceCount) {
            val face = d.getInterface(n)
            val bulk = (0 until face.endpointCount).map { face.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: continue
            val output = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: continue
            val c = usb!!.openDevice(d) ?: throw RemoteException(Problem.UNREACHABLE)
            if (!c.claimInterface(face, true)) { c.close(); continue }
            connection = c
            return UsbIr.open(d.vendorId, d.productId, object : Pipe {
                private val b = ByteArray(16_384)
                override fun write(b: ByteArray) {
                    if (c.bulkTransfer(output, b, b.size, 500) != b.size) throw RemoteException(Problem.UNREACHABLE, "adapter")
                }
                override fun read(ms: Int): ByteArray? = c.bulkTransfer(input, b, b.size, ms).let { if (it > 0) b.copyOf(it) else null }
            })
        }
        throw RemoteException(Problem.UNSUPPORTED)
    }

    private fun shut() { connection?.let { runCatching { it.close() } }; connection = null }
    fun close() { runCatching { context.unregisterReceiver(receiver) }; shut() }

    private companion object { const val ALLOWED = "com.universalremote.pult.USB_ALLOWED" }
}

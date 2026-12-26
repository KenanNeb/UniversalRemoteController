package urc.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import urc.app.ui.BtKeyboard
import urc.core.Key

/** Android's own "HID device" role: other devices see the phone as an ordinary keyboard with media keys. */
// Permission is asked for in start(); AndroidPhone creates this class only on Android 9 and later.
@SuppressLint("MissingPermission", "NewApi")
class BtHid private constructor(private val context: Context, private val adapter: BluetoothAdapter) : BtKeyboard {
    override var connected by mutableStateOf<String?>(null); private set
    override var address by mutableStateOf<String?>(null); private set
    var askPermission: (Array<String>) -> Unit = {}
    var launch: (Intent) -> Unit = {}

    private var hid: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private var registered = false
    private var ready: ((Boolean) -> Unit)? = null
    private var wanted: String? = null
    private val main = Handler(Looper.getMainLooper())

    override val keys: Set<Key> get() = KEYBOARD.keys + CONSUMER.keys

    override fun start(onReady: (Boolean) -> Unit) {
        ready = onReady
        if (Build.VERSION.SDK_INT >= 31) {
            val need = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            if (need.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) { askPermission(need); return }
        }
        permission(true)
    }

    fun permission(ok: Boolean) {
        if (!ok) { answer(false); return }
        if (!adapter.isEnabled) { launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); }
        if (registered) { answer(true); return }
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                hid = proxy as BluetoothHidDevice
                val sdp = BluetoothHidDeviceAppSdpSettings("Universal Pult", "Remote control", "Universal Pult", BluetoothHidDevice.SUBCLASS1_COMBO, DESCRIPTOR)
                if (!proxy.registerApp(sdp, null, null, { main.post(it) }, callback)) answer(false)
            }
            override fun onServiceDisconnected(profile: Int) { hid = null; registered = false; gone() }
        }
        if (!adapter.getProfileProxy(context, listener, BluetoothProfile.HID_DEVICE)) answer(false)
    }

    private fun answer(ok: Boolean) { ready?.invoke(ok); ready = null }
    private fun gone() { host = null; connected = null; address = null }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, isRegistered: Boolean) {
            registered = isRegistered
            answer(isRegistered)
            if (isRegistered) wanted?.let { connect(it) }
        }
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (state == BluetoothProfile.STATE_CONNECTED) {
                host = device; address = device.address; connected = device.name ?: device.address
            } else if (state == BluetoothProfile.STATE_DISCONNECTED && device == host) gone()
        }
        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            hid?.replyReport(device, type, id, if (id.toInt() == 1) ByteArray(8) else ByteArray(2))
        }
    }

    override fun makeVisible() = launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180))

    override fun connect(address: String) {
        wanted = address
        if (!registered || host?.address == address) return
        runCatching { hid?.connect(adapter.getRemoteDevice(address)) }
    }

    override fun press(key: Key): Boolean {
        val h = hid ?: return false
        val d = host ?: return false
        val k = KEYBOARD[key]
        val ok = if (k != null) h.sendReport(d, 1, byteArrayOf(0, 0, k.toByte(), 0, 0, 0, 0, 0))
        else { val c = CONSUMER[key] ?: return false; h.sendReport(d, 2, byteArrayOf(c.toByte(), (c shr 8).toByte())) }
        main.postDelayed({ h.sendReport(d, if (k != null) 1 else 2, if (k != null) ByteArray(8) else ByteArray(2)) }, 40)
        return ok
    }

    fun close() { runCatching { hid?.unregisterApp(); adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid) } }

    companion object {
        fun create(c: Context): BtHid? = c.getSystemService(BluetoothManager::class.java)?.adapter?.let { BtHid(c, it) }

        private val KEYBOARD: Map<Key, Int> = mapOf(Key.RIGHT to 0x4F, Key.LEFT to 0x50, Key.DOWN to 0x51, Key.UP to 0x52, Key.OK to 0x28, Key.EXIT to 0x29, Key.N0 to 0x27) +
            Key.digits.drop(1).mapIndexed { i, k -> k to 0x1E + i }
        private val CONSUMER: Map<Key, Int> = mapOf(Key.POWER to 0x30, Key.MENU to 0x40, Key.HOME to 0x223, Key.BACK to 0x224, Key.VOL_UP to 0xE9, Key.VOL_DOWN to 0xEA, Key.MUTE to 0xE2,
            Key.PLAY_PAUSE to 0xCD, Key.STOP to 0xB7, Key.NEXT to 0xB5, Key.PREV to 0xB6, Key.FORWARD to 0xB3, Key.REWIND to 0xB4, Key.CH_UP to 0x9C, Key.CH_DOWN to 0x9D)

        private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        /** Report 1: a standard keyboard; report 2: one 16-bit media key. */
        private val DESCRIPTOR = b(
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, 0x01, 0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01, 0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00, 0xC0,
            0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, 0x02, 0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00, 0xC0,
        )
    }
}

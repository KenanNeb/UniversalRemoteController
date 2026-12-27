package urc.app

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import urc.core.net.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Toys with Bluetooth Low Energy. Permission is asked for in AndroidPhone.allowBle before this is used. */
@SuppressLint("MissingPermission")
class AndroidBle(private val context: Context, private val adapter: BluetoothAdapter) : Ble {
    override fun scan(ms: Int, on: (BleFound) -> Unit) {
        val scanner = adapter.bluetoothLeScanner ?: throw RemoteException(Problem.UNREACHABLE, "Bluetooth is off")
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) =
                on(BleFound(r.device.address, r.scanRecord?.deviceName ?: r.device.name.orEmpty(), r.scanRecord?.serviceUuids.orEmpty().map { it.uuid.toString() }))
        }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        try { Thread.sleep(ms.toLong()) } finally { runCatching { scanner.stopScan(cb) } }
    }

    override fun connect(id: String): BleLink {
        val ready = CountDownLatch(1)
        val written = LinkedBlockingQueue<Int>()
        val link = object : BluetoothGattCallback(), BleLink {
            @Volatile override var isOpen = false
            var gatt: BluetoothGatt? = null
            private var chars = emptyMap<String, BluetoothGattCharacteristic>()
            override val characteristics get() = chars.keys

            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices() else { isOpen = false; written += -1; ready.countDown() }
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                chars = g.services.flatMap { it.characteristics }.associateBy { it.uuid.toString() }
                isOpen = status == BluetoothGatt.GATT_SUCCESS; ready.countDown()
            }
            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { written += status }

            @Synchronized override fun write(characteristic: String, data: ByteArray, sure: Boolean) {
                val g = gatt; val c = chars[characteristic]
                if (g == null || c == null || !isOpen) throw RemoteException(Problem.UNREACHABLE, "Bluetooth")
                val quick = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
                val kind = if (!sure && quick) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                written.clear()
                val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, data, kind) == BluetoothStatusCodes.SUCCESS
                else @Suppress("DEPRECATION") { c.writeType = kind; c.value = data; g.writeCharacteristic(c) }
                // Android takes one message at a time and reports when the next may come.
                val status = if (ok) written.poll(3, TimeUnit.SECONDS) else null
                if (status != BluetoothGatt.GATT_SUCCESS) throw RemoteException(if (isOpen) Problem.REFUSED else Problem.UNREACHABLE, "Bluetooth $status")
            }
            override fun close() { isOpen = false; gatt?.let { it.disconnect(); it.close() }; gatt = null }
        }
        link.gatt = adapter.getRemoteDevice(id).connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE)
        ready.await(12, TimeUnit.SECONDS)
        if (!link.isOpen) { link.close(); throw RemoteException(Problem.UNREACHABLE, "Bluetooth") }
        return link
    }
}

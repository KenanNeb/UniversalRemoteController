@file:OptIn(ExperimentalForeignApi::class)

package urc.ios

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.CoreBluetooth.*
import platform.Foundation.*
import platform.darwin.*
import urc.core.net.*
import urc.core.sys.*
import kotlin.concurrent.Volatile

/** Toys with Bluetooth. iOS asks the person for permission when the manager below is made for the first time. */
class AppleBle : Ble {
    private val queue = dispatch_queue_create("urc.ble", null)
    private var on: ((BleFound) -> Unit)? = null
    private val links = HashMap<String, Link>()
    private val lock = Lock()
    @Volatile private var manager: CBCentralManager? = null
    @Volatile private var answer: ((Boolean) -> Unit)? = null

    private val events = object : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            // "Unknown" comes first, before the person has answered.
            if (central.state == CBManagerStateUnknown || central.state == CBManagerStateResetting) return
            val a = answer; answer = null
            if (a != null) dispatch_async(dispatch_get_main_queue()) { a(central.state == CBManagerStatePoweredOn) }
        }
        override fun centralManager(central: CBCentralManager, didDiscoverPeripheral: CBPeripheral, advertisementData: Map<Any?, *>, RSSI: NSNumber) {
            val ids = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? List<*>).orEmpty().filterIsInstance<CBUUID>().map(::id)
            val name = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?: didDiscoverPeripheral.name.orEmpty()
            on?.invoke(BleFound(didDiscoverPeripheral.identifier.UUIDString, name, ids))
        }
        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) { didConnectPeripheral.discoverServices(null) }
        @ObjCSignatureOverride override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) = lost(didFailToConnectPeripheral)
        @ObjCSignatureOverride override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) = lost(didDisconnectPeripheral)
        private fun lost(p: CBPeripheral) { lock.with { links[p.identifier.UUIDString] }?.lost() }
    }

    /** Asks for permission if needed and says whether Bluetooth can be used. */
    fun allow(done: (Boolean) -> Unit) {
        val m = manager
        if (m != null && m.state != CBManagerStateUnknown) { done(m.state == CBManagerStatePoweredOn); return }
        answer = done
        if (m == null) manager = CBCentralManager(events, queue)
    }

    override fun scan(ms: Int, on: (BleFound) -> Unit) {
        val m = manager ?: throw RemoteException(Problem.UNREACHABLE, "Bluetooth is off")
        this.on = on
        m.scanForPeripheralsWithServices(null, null)
        try { Sys.sleep(ms.toLong()) } finally { m.stopScan(); this.on = null }
    }

    override fun connect(id: String): BleLink {
        val m = manager ?: throw RemoteException(Problem.UNREACHABLE, "Bluetooth is off")
        val p = m.retrievePeripheralsWithIdentifiers(listOf(NSUUID(id))).firstOrNull() as? CBPeripheral ?: throw RemoteException(Problem.UNREACHABLE, "not found")
        val link = Link(m, p)
        lock.with { links[p.identifier.UUIDString] = link }
        m.connectPeripheral(p, null)
        link.ready.poll(12_000)
        if (!link.isOpen) { link.close(); throw RemoteException(Problem.UNREACHABLE, "Bluetooth") }
        return link
    }

    private class Link(private val m: CBCentralManager, private val p: CBPeripheral) : BleLink {
        val ready = Inbox<Unit>()
        private val written = Inbox<String>()
        private val lock = Lock()
        private var chars = emptyMap<String, CBCharacteristic>()
        private var left = 0
        @Volatile override var isOpen = false; private set
        override val characteristics get() = chars.keys

        private val events = object : NSObject(), CBPeripheralDelegateProtocol {
            override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
                val all = peripheral.services.orEmpty().filterIsInstance<CBService>()
                left = all.size
                for (s in all) peripheral.discoverCharacteristics(null, s)
                if (all.isEmpty()) ready.put(Unit)
            }
            @ObjCSignatureOverride override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
                if (--left > 0) return
                chars = peripheral.services.orEmpty().filterIsInstance<CBService>().flatMap { it.characteristics.orEmpty().filterIsInstance<CBCharacteristic>() }.associateBy { id(it.UUID) }
                isOpen = true; ready.put(Unit)
            }
            @ObjCSignatureOverride override fun peripheral(peripheral: CBPeripheral, didWriteValueForCharacteristic: CBCharacteristic, error: NSError?) = written.put(error?.localizedDescription ?: "")
        }
        init { p.delegate = events }

        fun lost() { isOpen = false; ready.put(Unit); written.put("lost") }

        override fun write(characteristic: String, data: ByteArray, sure: Boolean): Unit = lock.with {
            val c = chars[characteristic]
            if (c == null || !isOpen) throw RemoteException(Problem.UNREACHABLE, "Bluetooth")
            if (!sure && c.properties and CBCharacteristicPropertyWriteWithoutResponse != 0uL) {
                val end = Sys.now() + 3000
                while (!p.canSendWriteWithoutResponse) { if (!isOpen || Sys.now() > end) throw RemoteException(Problem.UNREACHABLE, "Bluetooth"); Sys.sleep(3) }
                p.writeValue(data.data(), c, CBCharacteristicWriteWithoutResponse)
            } else {
                while (written.poll(0) != null) { /* late answers */ }
                p.writeValue(data.data(), c, CBCharacteristicWriteWithResponse)
                val e = written.poll(3000) ?: "no answer"
                if (e.isNotEmpty()) throw RemoteException(if (isOpen) Problem.REFUSED else Problem.UNREACHABLE, "Bluetooth $e")
            }
        }
        override fun close() { isOpen = false; m.cancelPeripheralConnection(p) }
    }

    private companion object {
        fun id(u: CBUUID): String = u.UUIDString.lowercase().let { if (it.length == 4) BleIds.short(it) else it }
    }
}

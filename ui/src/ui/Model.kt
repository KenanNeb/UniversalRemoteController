package urc.app.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import urc.core.Key
import urc.core.ir.*
import urc.core.net.*
import urc.core.sys.Lock
import urc.core.sys.with

/** What the screens need from the phone. The Android side implements it; tests use a stand-in. */
interface Phone {
    /** The phone's own infrared sender, if it has one. */
    val ir: IrSender?
    /** What is plugged into the phone's socket. Compose state, so screens follow it. */
    val adapter: Adapter?
    /** Adapters that are only a sound plug with light diodes. */
    val sound: IrSender?
    /** Bluetooth Low Energy for toys, once [allowBle] said yes. */
    val ble: Ble?
    fun allowBle(done: (Boolean) -> Unit)
    val bluetooth: BtKeyboard?
    val db: IrDb
    val systemLanguage: String
    /** This phone's address in the local network with the prefix length, or null without Wi-Fi/Ethernet. */
    fun network(): Pair<String, Int>?
    /** False when the system only lets the app ask one address at a time. */
    val canAskEverybody: Boolean
    /** Runs [block] while multicast answers are let through. */
    fun <R> multicast(block: () -> R): R
    fun read(name: String): String?
    fun write(name: String, text: String?)
    fun vibrate()
    fun pickRemoteFile(done: (name: String, text: String) -> Unit)
}

/** A plugged-in infrared adapter. Without [sender] it either waits for [allow] or is not known to the app. */
class Adapter(val name: String, val details: String, val sender: IrSender?, val allow: (() -> Unit)? = null)

/** The phone acting as a Bluetooth keyboard and media remote. */
interface BtKeyboard {
    /** Name of the connected device, or null. Compose state, so screens follow it. */
    val connected: String?
    val address: String?
    fun start(onReady: (Boolean) -> Unit)
    fun makeVisible()
    fun connect(address: String)
    fun press(key: Key): Boolean
    val keys: Set<Key>
}

@Serializable data class Extra(val name: String, val code: String)

@Serializable data class Device(
    val id: String, val name: String, val kind: String, val via: String,
    val keys: Map<Key, String> = emptyMap(), val extras: List<Extra> = emptyList(),
    val driver: String = "", val host: String = "", val port: Int = 0, val creds: Map<String, String> = emptyMap(),
    val ac: Ac? = null,
)

@Serializable data class Ac(val on: Boolean, val mode: String, val fan: String, val swing: String, val temp: String) {
    fun state() = AcState(mode, fan, swing, temp)
}

@Serializable data class Prefs(
    val language: String? = null, val vibrate: Boolean = true,
    /** "phone" (a plugged-in adapter first, then the phone itself), "sound", "broadlink" or "tasmota" */
    val sender: String = "phone", val senderHost: String = "", val senderCreds: Map<String, String> = emptyMap(), val senderName: String = "",
)

@Serializable private data class Saved(val prefs: Prefs = Prefs(), val devices: List<Device> = emptyList())

sealed class Screen {
    data object Home : Screen()
    data object Add : Screen()
    data object IrKind : Screen()
    data class IrBrand(val kind: String) : Screen()
    data class IrTry(val kind: String, val brand: String?) : Screen()
    data object Scan : Screen()
    data class Pair(val found: Found) : Screen()
    data object Manual : Screen()
    data object Bluetooth : Screen()
    data object Vehicles : Screen()
    data class VehicleSetup(val toy: Toy) : Screen()
    data object VehicleScan : Screen()
    data class Teach(val kind: String) : Screen()
    data class Remote(val id: String) : Screen()
    data object Settings : Screen()
}

enum class Link { IDLE, CONNECTING, READY, WAKING, ERROR }

class AppState(val phone: Phone, private val scope: CoroutineScope, val io: CoroutineDispatcher) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val start: Saved = runCatching { json.decodeFromString<Saved>(phone.read(FILE)!!) }.getOrDefault(Saved())

    var prefs by mutableStateOf(start.prefs); private set
    val devices = mutableStateListOf<Device>().apply { addAll(start.devices) }
    private val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()
    var message by mutableStateOf<T?>(null)
    var link by mutableStateOf(Link.IDLE); private set
    var linkProblem by mutableStateOf<Problem?>(null); private set

    val lang: Lang get() = Lang.of(prefs.language) ?: Lang.of(phone.systemLanguage) ?: Lang.EN
    val sender: IrSender? get() = when (prefs.sender) {
        "broadlink" -> box ?: Broadlink(DeviceConfig(prefs.senderHost, 80, prefs.senderCreds)).also { box = it }
        "tasmota" -> TasmotaIr(DeviceConfig(prefs.senderHost, 80))
        "sound" -> phone.sound
        else -> phone.adapter?.sender ?: phone.ir
    }
    private var box: IrSender? = null
    @OptIn(ExperimentalCoroutinesApi::class) private val line = io.limitedParallelism(1)

    /** Who to ask when looking for boxes: everybody at once, or each neighbour where that is not allowed. */
    fun neighbours(): List<String> = if (phone.canAskEverybody) listOf("255.255.255.255") else phone.network()?.let { Lan.hosts(it.first, it.second) }.orEmpty()

    private fun store() = phone.write(FILE, json.encodeToString(Saved.serializer(), Saved(prefs, devices.toList())))
    fun change(p: Prefs) { if (p.sender != prefs.sender || p.senderHost != prefs.senderHost) box = null; prefs = p; store() }

    // ------------------------------------------------------------ moving around

    fun open(s: Screen) { message = null; stack += s }
    fun back(): Boolean {
        if (stack.size < 2) return false
        if (screen is Screen.Remote) disconnect()
        message = null
        stack.removeAt(stack.lastIndex)
        return true
    }
    private fun home(then: Screen? = null) { stack.clear(); stack += Screen.Home; message = null; if (then != null) stack += then }

    // ------------------------------------------------------------ devices

    fun device(id: String) = devices.firstOrNull { it.id == id }
    private fun update(d: Device) { val i = devices.indexOfFirst { it.id == d.id }; if (i >= 0) { devices[i] = d; store() } }
    fun rename(id: String, name: String) { if (name.isNotBlank()) device(id)?.let { update(it.copy(name = name.trim())) } }
    fun delete(id: String) {
        disconnect(); devices.removeAll { it.id == id }; phone.write("ac-$id.json", null); store(); home()
    }
    private fun add(d: Device) { devices += d; store(); home(Screen.Remote(d.id)) }

    fun addIr(kind: String, model: IrModel, name: String) {
        val id = newId()
        if (kind == "ac") {
            val s = acStart(phone.db.climate(model))
            phone.write("ac-$id.json", phone.db.text(model))
            add(Device(id, name, kind, "ir", ac = Ac(false, s.mode, s.fan, s.swing, s.temp)))
        } else addRemote(id, kind, name, phone.db.remote(model))
    }

    // Learning from another remote
    private var teaching = 0
    fun teachStop() { teaching++ }
    /** Waits for one button of the old remote. */
    fun teach(done: (IrCode?) -> Unit) {
        val my = ++teaching
        scope.launch(line) {
            val s = runCatching { (sender as? IrLearner)?.learn(15_000) { teaching != my } }.getOrNull()
            withContext(Dispatchers.Main) { if (teaching == my) done(s?.let { IrCode("R${it.frequency}:" + it.pattern.joinToString(",")) }) }
        }
    }
    fun addTaught(kind: String, name: String, r: IrRemote) = addRemote(newId(), kind, name, r)
    private fun addRemote(id: String, kind: String, name: String, r: IrRemote) =
        add(Device(id, name, kind, "ir", r.keys.mapValues { it.value.text }, r.extras.map { Extra(it.first, it.second.text) }))

    fun importFile() = phone.pickRemoteFile { name, text ->
        val r = IrFile.parse(text)
        if (r.size == 0) message = T.E_FILE
        else addRemote(newId(), "other", name.removeSuffix(".ir").replace('_', ' ').ifBlank { "IR" }, r)
    }

    fun addNet(f: Found, cfg: DeviceConfig) = add(Device(newId(), f.name.ifBlank { f.driver.title }, when (f.driver.category) {
        Driver.Category.TV -> "tv"; Driver.Category.BOX -> "box"; Driver.Category.AUDIO -> "audio"; Driver.Category.LIGHT -> "light"; Driver.Category.VACUUM -> "vacuum"
    }, "net", driver = f.driver.id, host = f.host, port = f.port, creds = cfg.creds))

    fun addVehicle(t: Toy, name: String, host: String, port: Int = 0) =
        add(Device(newId(), name, "vehicle", "toy", driver = t.id, host = host, port = port, creds = mapOf("name" to name)))

    fun addBt() {
        val b = phone.bluetooth ?: return
        val name = b.connected ?: return
        add(Device(newId(), name, "box", "bt", creds = mapOf("address" to b.address.orEmpty())))
    }

    // ------------------------------------------------------------ infrared

    /** Signals and commands still on their way. While a key is held, repeats that cannot keep up are dropped. */
    private val pending = Counter()
    private var toggle = false
    fun send(s: IrSignal?) {
        val to = sender
        if (s == null || to == null) { message = if (s == null) T.E_IR else T.NO_IR; return }
        pending.incrementAndGet()
        scope.launch(line) {
            try { to.send(s); if (message != null) withContext(Dispatchers.Main) { message = null } } catch (e: Exception) {
                val t = (e as? RemoteException)?.problem?.text() ?: T.E_IR
                withContext(Dispatchers.Main) { message = t }
            } finally { pending.decrementAndGet() }
        }
    }
    fun send(c: IrCode, fresh: Boolean = true) { if (!fresh && pending.get() > 0) return; if (fresh) toggle = !toggle; send(c.signal(toggle)) }

    fun acStart(c: AcCodes) = c.nearest(AcState("cool", "auto", "", "24"))
    private val acCache = HashMap<String, AcCodes>()
    fun acCodes(id: String): AcCodes? = acCache[id] ?: phone.read("ac-$id.json")?.let { t -> runCatching { AcCodes(t) }.getOrNull() }?.also { acCache[id] = it }

    /** Changing a setting while the device is off only remembers it. */
    fun acSet(d: Device, want: AcState) {
        val c = acCodes(d.id) ?: return
        val s = c.nearest(want)
        val on = d.ac?.on == true
        update(d.copy(ac = Ac(on, s.mode, s.fan, s.swing, s.temp)))
        if (on) send(c.signal(s))
        if (prefs.vibrate) phone.vibrate()
    }

    fun acPower(d: Device, on: Boolean) {
        val c = acCodes(d.id) ?: return
        val ac = d.ac ?: return
        update(d.copy(ac = ac.copy(on = on)))
        if (on) { c.on?.let { send(it) }; send(c.signal(ac.state())) } else send(c.off)
        if (prefs.vibrate) phone.vibrate()
    }

    // ------------------------------------------------------------ network

    private var live: Remote? = null
    private var liveId: String? = null
    var liveKeys by mutableStateOf<Set<Key>>(emptySet()); private set
    var level by mutableStateOf<Int?>(null); private set
    var levelKind by mutableStateOf<Level.Kind?>(null); private set
    var hasColor by mutableStateOf(false); private set

    fun config(d: Device) = DeviceConfig(d.host, d.port, d.creds) { c ->
        scope.launch(Dispatchers.Main) { device(d.id)?.let { update(it.copy(creds = c)) } }
    }

    fun connect(d: Device) {
        if (d.via != "net") return
        link = Link.CONNECTING; linkProblem = null
        scope.launch(line) { runCatching { ensure(d) }.exceptionOrNull()?.let { fail(it) } }
    }

    /** On the worker thread: a connected remote for [d]. */
    private suspend fun ensure(d: Device): Remote {
        if (liveId != d.id) { live?.close(); live = null; liveId = d.id }
        val r = live ?: Driver.of(d.driver)!!.open(config(device(d.id) ?: d)).also { live = it }
        r.connect()
        val l = r.level; val v = l?.let { runCatching { it.get() }.getOrNull() }
        withContext(Dispatchers.Main) {
            liveKeys = r.keys; levelKind = l?.kind; level = v; hasColor = r.color != null; link = Link.READY; linkProblem = null
        }
        return r
    }

    private suspend fun fail(e: Throwable) {
        if (e is CancellationException) throw e
        val p = (e as? RemoteException)?.problem ?: Problem.UNREACHABLE
        if (p != Problem.UNSUPPORTED && p != Problem.REFUSED) { live?.close(); live = null }
        withContext(Dispatchers.Main) {
            if (p == Problem.UNSUPPORTED || p == Problem.REFUSED) message = p.text() else { link = Link.ERROR; linkProblem = p }
        }
    }

    private fun withLive(d: Device, key: Key? = null, action: (Remote) -> Unit) {
        pending.incrementAndGet()
        scope.launch(line) {
            try {
                // Devices drop idle connections, so one silent second try is normal.
                try { action(ensure(d)) } catch (e: RemoteException) {
                    if (e.problem != Problem.UNREACHABLE) throw e
                    live?.close(); live = null
                    action(ensure(d))
                }
            } catch (e: Exception) {
                val mac = device(d.id)?.creds?.get("mac")
                if ((key == Key.POWER || key == Key.POWER_ON) && mac != null && (e as? RemoteException)?.problem == Problem.UNREACHABLE) {
                    runCatching { Lan.wake(mac, device(d.id)?.host) }
                    withContext(Dispatchers.Main) { link = Link.WAKING }
                } else fail(e)
            } finally { pending.decrementAndGet() }
        }
    }

    fun setLevel(d: Device, v: Int) { level = v; withLive(d) { it.level?.set?.invoke(v) } }
    fun setColor(d: Device, rgb: Int) = withLive(d) { it.color?.invoke(rgb) }

    private fun disconnect() {
        stopVehicle()
        link = Link.IDLE; linkProblem = null; liveKeys = emptySet(); level = null; levelKind = null; hasColor = false
        scope.launch(line) { live?.close(); live = null; liveId = null }
    }

    /** Lets a device that forgot this phone ask again. */
    fun pairAgain(d: Device) {
        val f = Found(Driver.of(d.driver)!!, d.host, d.port, d.name, d.creds.filterKeys { it == "mac" || it == "volume" || it == "play" })
        disconnect(); devices.removeAll { it.id == d.id }; store(); home(Screen.Pair(f))
    }

    // ------------------------------------------------------------ vehicles

    /** Where the sticks stand now; the loop below keeps sending it. */
    @Volatile var motion = Motion.REST
    var battery by mutableStateOf<Int?>(null); private set
    private var vehicle: Vehicle? = null
    private var driving: Job? = null

    fun startVehicle(d: Device) {
        val toy = Toy.of(d.driver) ?: return
        stopVehicle()
        link = Link.CONNECTING; linkProblem = null; motion = Motion.REST
        driving = scope.launch(io) {
            try {
                toy.open(Reach(config(d), { sender }, phone.ble)).use { v ->
                    v.connect(); vehicle = v
                    withContext(Dispatchers.Main) { link = Link.READY; battery = v.battery }
                    var rest = 0
                    while (isActive) {
                        val m = motion
                        rest = if (m.isRest) rest + 1 else 0
                        // Standing still is repeated a few times and then, for infrared, not any more.
                        if (toy.way != Toy.Way.IR || rest < 6) v.drive(m)
                        delay(if (toy.way == Toy.Way.IR) 20 else 100)
                    }
                }
            } catch (e: Exception) { if (e !is CancellationException) fail(e) } finally { vehicle = null }
        }
    }
    fun act(a: Act) {
        val v = vehicle ?: return
        if (prefs.vibrate) phone.vibrate()
        scope.launch(io) {
            try { v.act(a); withContext(Dispatchers.Main) { battery = v.battery; message = null } } catch (e: Exception) {
                if (e is CancellationException) throw e
                withContext(Dispatchers.Main) { message = ((e as? RemoteException)?.problem ?: Problem.UNREACHABLE).text() }
            }
        }
    }
    /** Lets go of the sticks, also when the app leaves the screen. */
    fun rest() { motion = Motion.REST }
    private fun stopVehicle() { rest(); driving?.cancel(); driving = null; battery = null }

    // ------------------------------------------------------------ keys

    fun keysOf(d: Device): Set<Key> = when (d.via) {
        "ir" -> d.keys.keys
        "bt" -> phone.bluetooth?.keys.orEmpty()
        "toy" -> emptySet()
        else -> liveKeys.ifEmpty { knownKeys(d) }
    }
    /** Before the first connection the layout is drawn from what the driver can do. */
    private val known = HashMap<String, Set<Key>>()
    private fun knownKeys(d: Device) = known.getOrPut(d.id) {
        runCatching { Driver.of(d.driver)!!.open(DeviceConfig(d.host, d.port, d.creds)).use { it.keys } }.getOrDefault(emptySet())
    }

    fun press(d: Device, key: Key, fresh: Boolean = true) {
        when (d.via) {
            "ir" -> d.keys[key]?.let { send(IrCode(it), fresh) }
            "bt" -> if (phone.bluetooth?.press(key) != true) message = T.BT_LOST
            else -> if (fresh || pending.get() == 0) withLive(d, key) { it.press(key) }
        }
        if (fresh && prefs.vibrate) phone.vibrate()
    }

    /** The phone's own volume keys act on the open remote. */
    fun volumeKey(up: Boolean): Boolean {
        val d = (screen as? Screen.Remote)?.let { device(it.id) } ?: return false
        val k = if (up) Key.VOL_UP else Key.VOL_DOWN
        if (k !in keysOf(d)) return false
        press(d, k)
        return true
    }

    companion object { const val FILE = "devices.json" }
}

private class Counter {
    private val lock = Lock(); private var n = 0
    fun incrementAndGet() = lock.with { ++n }
    fun decrementAndGet() = lock.with { --n }
    fun get() = lock.with { n }
}

fun Problem.text(): T = when (this) {
    Problem.UNREACHABLE -> T.E_UNREACHABLE; Problem.REFUSED -> T.E_REFUSED; Problem.NEEDS_PAIRING -> T.E_PAIRING
    Problem.WRONG_CODE -> T.E_CODE; Problem.NOT_LOCAL -> T.E_LOCAL; Problem.CHANGED_DEVICE -> T.E_CHANGED; Problem.UNSUPPORTED -> T.E_UNSUPPORTED
}

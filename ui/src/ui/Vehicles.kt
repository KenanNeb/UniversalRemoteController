package urc.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import urc.core.Key
import urc.core.ir.*
import urc.core.net.*
import kotlin.math.hypot
import kotlin.math.roundToInt

// ---------------------------------------------------------------- adding

@Composable internal fun VehiclesScreen(app: AppState) = Page {
    val l = app.lang
    Row2(Icons.Filled.Flight, "DJI / Ryze Tello", "Wi‑Fi") { app.open(Screen.VehicleSetup(Toy.TELLO)) }
    Row2(Icons.Filled.Toys, "Syma S107 / S105", T.VIA_IR(l)) { app.open(Screen.VehicleSetup(Toy.SYMA_A)) }
    Row2(kindIcon("vehicle"), "LEGO Power Functions", T.VIA_IR(l)) { app.open(Screen.VehicleSetup(Toy.LEGO_IR)) }
    Row2(Icons.Filled.Bluetooth, "LEGO, Sphero, Arduino", "Bluetooth") { app.open(Screen.VehicleScan) }
    if ("toy" in app.phone.db.kinds) Row2(kindIcon("toy"), T.KIND_TOY(l), T.VIA_IR(l)) { app.open(Screen.IrBrand("toy")) }
    Text(T.VEHICLE_NOTE(l), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun VehicleSetup(app: AppState, toy: Toy) = Page {
    val l = app.lang
    var channel by remember { mutableStateOf(1) }
    if (toy == Toy.TELLO) Text(T.TELLO_STEP(l)) else {
        AdapterLine(app)
        if (toy == Toy.LEGO_IR) Choice(T.CHANNEL(l), listOf(1, 2, 3, 4), channel, { "$it" }) { channel = it }
        else Choice(T.CHANNEL(l), listOf(1, 2), channel, { "AB"[it - 1].toString() }) { channel = it }
    }
    Button({
        when (toy) {
            Toy.TELLO -> app.addVehicle(toy, "Tello", Tello.HOST, Tello.PORT)
            Toy.LEGO_IR -> app.addVehicle(toy, "LEGO", "", channel)
            else -> app.addVehicle(if (channel == 1) Toy.SYMA_A else Toy.SYMA_B, "Syma", "")
        }
    }, Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(20.dp)) { Text(T.SAVE(l)) }
}

@Composable internal fun VehicleScan(app: AppState) {
    val l = app.lang
    var run by remember { mutableStateOf(0) }
    var allowed by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<Pair<Toy, BleFound>>() }
    LaunchedEffect(run) { app.phone.allowBle { allowed = it } }
    LaunchedEffect(run, allowed) {
        val ble = app.phone.ble
        if (allowed != true || ble == null) return@LaunchedEffect
        busy = true; found.clear()
        val scope = this
        withContext(app.io) { runCatching { ble.scan(8000) { f -> BleIds.toy(f)?.let { t -> scope.launch(Dispatchers.Main) { if (found.none { it.second.id == f.id }) found += t to f } } } } }
        busy = false
    }
    Page {
        Text(T.BLE_STEP(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (allowed == false) Notice(T.BLE_OFF(l), T.BLE_STEP(l))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        found.forEach { (t, f) -> Row2(kindIcon("vehicle"), f.name.ifBlank { t.title }, t.title) { app.addVehicle(t, f.name.ifBlank { t.title }, f.id) } }
        if (!busy) {
            if (found.isEmpty() && allowed == true) Text(T.SCAN_NONE(l).substringBefore('.') + ".", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton({ run++ }, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(20.dp)) { Text(T.SCAN_AGAIN(l)) }
        }
    }
}

// ---------------------------------------------------------------- driving

@Composable internal fun DriveScreen(app: AppState, d: Device) {
    val l = app.lang
    val toy = Toy.of(d.driver) ?: return
    LaunchedEffect(d.id) {
        if (toy.way == Toy.Way.BLE) app.phone.allowBle { if (it) app.startVehicle(d) else app.message = T.BLE_OFF } else app.startVehicle(d)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (toy.way == Toy.Way.IR) AdapterLine(app) else LinkLine(app, d)
        app.message?.let { Status(it(l), false) }
        app.battery?.let { Text("${T.BATTERY(l)}: $it%", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        val acts = toy.acts
        if (acts.isNotEmpty()) Row(Modifier.widthIn(max = 420.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            acts.forEach { a ->
                val name = when (a) { Act.TAKE_OFF -> T.TAKE_OFF(l); Act.LAND -> T.LAND(l); Act.LIGHT -> Key.LIGHT.label(l); Act.HORN -> T.HORN(l) }
                val main = a == Act.LAND
                Pad(name, Modifier.weight(1f).height(64.dp), text = name, color = if (main) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    tint = if (main) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) { app.act(a) }
            }
        }
        // Only the finger moves the sticks; every other way of leaving puts them back to rest.
        var left by remember { mutableStateOf(Offset.Zero) }
        var right by remember { mutableStateOf(Offset.Zero) }
        fun tell() {
            app.motion = when (toy.sticks) {
                Sticks.CAR -> Motion(x = right.x, y = right.y)
                Sticks.DRONE -> Motion(x = right.x, y = right.y, turn = left.x, lift = left.y)
                Sticks.HELICOPTER -> Motion(turn = right.x, y = right.y, lift = left.y)
            }
        }
        DisposableEffect(d.id) { onDispose { app.rest() } }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (toy.sticks == Sticks.HELICOPTER) {
                Throttle(T.STICK_LEFT(l), left.y) { left = Offset(0f, it); tell() }
            } else if (toy.sticks == Sticks.DRONE) Stick(T.STICK_LEFT(l), Modifier.weight(1f, false).widthIn(max = 200.dp), left) { left = it; tell() }
            Stick(if (toy.sticks == Sticks.CAR) d.name else T.STICK_RIGHT(l), Modifier.weight(1f, false).widthIn(max = if (toy.sticks == Sticks.CAR) 300.dp else 200.dp), right) { right = it; tell() }
        }
        if (toy.sticks != Sticks.CAR || toy.way == Toy.Way.IR) {
            Pad(Key.STOP.label(l), Modifier.widthIn(max = 420.dp).fillMaxWidth().height(60.dp), text = Key.STOP.label(l)) { left = Offset.Zero; right = Offset.Zero; app.rest() }
        }
        Text(when (toy.sticks) { Sticks.CAR -> T.STICK_CAR(l); Sticks.DRONE -> T.STICK_DRONE(l); Sticks.HELICOPTER -> T.STICK_HELI(l) }, Modifier.widthIn(max = 420.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** A stick that springs back. Values go from -1 to 1, up is positive. */
@Composable private fun Stick(label: String, modifier: Modifier, at: Offset, move: (Offset) -> Unit) {
    val now by rememberUpdatedState(move)
    BoxWithConstraints(modifier.aspectRatio(1f).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
        .semantics { contentDescription = label; role = Role.Button }
        .pointerInput(Unit) {
            awaitEachGesture {
                val half = size.width / 2f
                fun tell(p: Offset) {
                    var o = Offset((p.x - half) / (half * 0.7f), (half - p.y) / (half * 0.7f))
                    val far = hypot(o.x, o.y)
                    o = if (far < 0.12f) Offset.Zero else if (far > 1f) o / far else o
                    now(o)
                }
                val id = awaitFirstDown().also { it.consume(); tell(it.position) }.id
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: break
                    c.consume()
                    if (!c.pressed) break
                    tell(c.position)
                }
                now(Offset.Zero)
            }
        }, contentAlignment = Alignment.Center) {
        val reach = maxWidth * 0.35f
        Box(Modifier.offset { IntOffset((reach.toPx() * at.x).roundToInt(), (-reach.toPx() * at.y).roundToInt()) }
            .fillMaxSize(0.36f).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
    }
}

/** The rotor lever: 0 at the bottom, stays where it is put. */
@Composable private fun Throttle(label: String, value: Float, move: (Float) -> Unit) {
    val now by rememberUpdatedState(move)
    Box(Modifier.width(76.dp).height(230.dp).clip(RoundedCornerShape(38.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
        .semantics { contentDescription = label; progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f) }
        .pointerInput(Unit) {
            awaitEachGesture {
                fun tell(p: Offset) { val v = 1f - (p.y - 38.dp.toPx()) / (size.height - 76.dp.toPx()); now(if (v < 0.03f) 0f else v.coerceAtMost(1f)) }
                val id = awaitFirstDown().also { it.consume(); tell(it.position) }.id
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: break
                    c.consume()
                    if (!c.pressed) break
                    tell(c.position)
                }
            }
        }, contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.offset { IntOffset(0, -(154.dp.toPx() * value).roundToInt()) }.padding(6.dp).size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Text("${(value * 100).roundToInt()}", color = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

// ---------------------------------------------------------------- learning

private val teachKeys: (String) -> List<Key> = { kind ->
    when (kind) {
        "fan", "heater" -> listOf(Key.POWER, Key.SPEED, Key.SPEED_UP, Key.SPEED_DOWN, Key.SWING, Key.TIMER, Key.MODE, Key.TEMP_UP, Key.TEMP_DOWN, Key.LIGHT)
        "light" -> listOf(Key.POWER, Key.POWER_ON, Key.POWER_OFF, Key.BRIGHT_UP, Key.BRIGHT_DOWN, Key.WHITE, Key.RED, Key.GREEN, Key.BLUE, Key.YELLOW, Key.MODE)
        "vacuum", "toy" -> listOf(Key.POWER, Key.UP, Key.DOWN, Key.LEFT, Key.RIGHT, Key.OK, Key.PLAY, Key.STOP, Key.DOCK, Key.SPEED, Key.MODE, Key.TIMER)
        else -> listOf(Key.POWER, Key.SOURCE, Key.VOL_UP, Key.VOL_DOWN, Key.MUTE, Key.CH_UP, Key.CH_DOWN, Key.UP, Key.DOWN, Key.LEFT, Key.RIGHT, Key.OK, Key.BACK, Key.HOME,
            Key.MENU, Key.EXIT, Key.PLAY, Key.PAUSE, Key.STOP) + Key.digits
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun TeachScreen(app: AppState, kind: String) {
    val l = app.lang
    val codes = remember { mutableStateMapOf<Key, IrCode>() }
    var waiting by remember { mutableStateOf<Key?>(null) }
    var none by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { app.teachStop() } }
    Page {
        AdapterLine(app)
        Text(T.TEACH_STEP(l))
        if (waiting != null) { LinearProgressIndicator(Modifier.fillMaxWidth()); Status("${waiting!!.label(l)}: ${T.TEACH_WAIT(l)}", false) }
        else if (none) Status(T.TEACH_NONE(l), false)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            teachKeys(kind).forEach { k ->
                val on = k in codes
                Pad(k.label(l), Modifier.padding(vertical = 4.dp).widthIn(min = 96.dp), text = (if (on) "✓ " else "") + k.label(l),
                    color = if (k == waiting) MaterialTheme.colorScheme.primaryContainer else if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    tint = if (k == waiting) MaterialTheme.colorScheme.onPrimaryContainer else if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) {
                    app.teachStop(); waiting = k; none = false
                    app.teach { c -> waiting = null; if (c != null) { codes[k] = c; if (app.prefs.vibrate) app.phone.vibrate() } else none = true }
                }
            }
        }
        Button({ app.teachStop(); waiting = null; name = kindName(kind)(l) }, Modifier.fillMaxWidth().height(60.dp), enabled = codes.isNotEmpty(), shape = RoundedCornerShape(20.dp)) { Text(T.SAVE(l)) }
    }
    name?.let { n ->
        AlertDialog({ name = null }, { TextButton({ app.addTaught(kind, n.ifBlank { kindName(kind)(l) }, IrRemote(codes.toMap(), emptyList())) }) { Text(T.SAVE(l)) } }, dismissButton = { TextButton({ name = null }) { Text(T.CANCEL(l)) } },
            title = { Text(T.NAME(l)) }, text = { OutlinedTextField(n, { name = it }, singleLine = true) })
    }
}

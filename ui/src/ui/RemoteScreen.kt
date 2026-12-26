package urc.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import urc.core.Key
import urc.core.ir.AcState
import urc.core.ir.IrCode
import urc.core.net.Driver
import urc.core.net.Level
import urc.core.net.Pairing
import urc.core.net.Problem
import kotlin.math.roundToInt

@Composable fun RemoteScreen(app: AppState, d: Device) {
    val l = app.lang
    LaunchedEffect(d.id) {
        app.connect(d)
        if (d.via == "bt") app.phone.bluetooth?.let { b -> b.start { if (it) d.creds["address"]?.let(b::connect) } }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (d.via == "net") LinkLine(app, d)
        if (d.via == "bt") {
            val on = app.phone.bluetooth?.connected
            Status(on?.let { "${T.READY(l)}: $it" } ?: T.BT_WAIT(l), on != null)
        }
        if (d.via == "ir") AdapterLine(app)
        app.message?.let { Status(it(l), false) }
        Column(Modifier.widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (d.kind == "ac") AcRemote(app, d) else Keys(app, d)
        }
    }
}

@Composable internal fun LinkLine(app: AppState, d: Device) {
    val l = app.lang
    val driver = Driver.of(d.driver)
    when (app.link) {
        Link.READY -> Status(T.READY(l), true)
        Link.WAKING -> { Status(T.WAKING(l), false); TextButton({ if (d.via == "toy") app.startVehicle(d) else app.connect(d) }) { Text(T.RETRY(l)) } }
        Link.ERROR -> {
            Status((app.linkProblem ?: Problem.UNREACHABLE).text()(l), false)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ if (d.via == "toy") app.startVehicle(d) else app.connect(d) }) { Text(T.RETRY(l)) }
                if (app.linkProblem == Problem.NEEDS_PAIRING || app.linkProblem == Problem.CHANGED_DEVICE)
                    Button({ app.pairAgain(d) }) { Text(T.PAIR_AGAIN(l)) }
            }
        }
        else -> Status(if (driver?.pairing == Pairing.ACCEPT_ON_SCREEN && d.creds.keys.none { it in setOf("token", "key") }) T.CONNECTING(l) + " " + T.ACCEPT(l) else T.CONNECTING(l), false)
    }
}

@Composable fun Status(text: String, good: Boolean) {
    Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (good) Color(0xFF4FB477) else MaterialTheme.colorScheme.primary))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable fun Notice(title: String, text: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Spacer(Modifier.height(4.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Keys(app: AppState, d: Device) {
    val l = app.lang
    val keys = app.keysOf(d)
    val shown = HashSet<Key>()
    val send = { k: Key -> { fresh: Boolean -> app.press(d, k, fresh) } }
    val rest = MaterialTheme.colorScheme.surfaceVariant

    @Composable fun K(k: Key, m: Modifier = Modifier, color: Color = rest, tint: Color = MaterialTheme.colorScheme.onSurface) {
        if (k in keys) { shown += k; Pad(k.label(l), m, k.icon(), repeat = k in Key.repeating, color = color, tint = tint, onPress = send(k)) }
    }

    // Power and source
    val power = listOf(Key.POWER, Key.POWER_ON, Key.POWER_OFF).filter { it in keys }.let { p -> if (Key.POWER in p) listOf(Key.POWER) else p }
    if (Key.POWER in keys) { shown += Key.POWER_ON; shown += Key.POWER_OFF }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            power.forEach { K(it, Modifier.size(64.dp), if (it == Key.POWER_OFF) rest else MaterialTheme.colorScheme.primary,
                if (it == Key.POWER_OFF) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { K(Key.LIGHT); K(Key.APPS); K(Key.FIND); K(Key.DOCK); K(Key.SOURCE) }
    }

    if (app.level != null && d.via == "net") {
        Column(Modifier.fillMaxWidth()) {
            Text(if (app.levelKind == Level.Kind.BRIGHTNESS) T.BRIGHTNESS(l) else T.VOLUME(l), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var pos by remember(app.level) { mutableStateOf(app.level!!.toFloat()) }
            Slider(pos, { pos = it }, valueRange = 0f..100f, onValueChangeFinished = { app.setLevel(d, pos.roundToInt()) })
        }
    }
    if (app.hasColor && d.via == "net") {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(T.COLOR(l), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (c in listOf(0xFFB46B, 0xFF3B30, 0xFF9500, 0x34C759, 0x32ADE6, 0x3355FF, 0xBF5AF2))
                    Box(Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF000000 or c.toLong())).press("${T.COLOR(l)} ${c.toString(16).uppercase().padStart(6, '0')}", false) { app.setColor(d, c) })
            }
        }
    }

    // Arrows
    if (Key.UP in keys && Key.DOWN in keys && Key.LEFT in keys && Key.RIGHT in keys) {
        Box(Modifier.size(232.dp).clip(CircleShape).background(rest)) {
            val a = Modifier.size(78.dp)
            K(Key.UP, a.align(Alignment.TopCenter), Color.Transparent); K(Key.DOWN, a.align(Alignment.BottomCenter), Color.Transparent)
            K(Key.LEFT, a.align(Alignment.CenterStart), Color.Transparent); K(Key.RIGHT, a.align(Alignment.CenterEnd), Color.Transparent)
            if (Key.OK in keys) { shown += Key.OK
                Pad("OK", Modifier.size(84.dp).align(Alignment.Center), text = "OK", shape = CircleShape,
                    color = MaterialTheme.colorScheme.background, onPress = send(Key.OK)) }
        }
    }
    val nav = listOf(Key.BACK, Key.HOME, Key.MENU, Key.SETTINGS, Key.EXIT).filter { it in keys }
    if (nav.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { nav.forEach { K(it, Modifier.weight(1f)) } }

    // Rockers
    val rockers = listOf(Triple(Key.VOL_UP, Key.VOL_DOWN, T.VOLUME(l)), Triple(Key.CH_UP, Key.CH_DOWN, "CH"), Triple(Key.TEMP_UP, Key.TEMP_DOWN, "°C"),
        Triple(Key.SPEED_UP, Key.SPEED_DOWN, Key.SPEED.label(l)), Triple(Key.BRIGHT_UP, Key.BRIGHT_DOWN, T.BRIGHTNESS(l)), Triple(Key.BASS_UP, Key.BASS_DOWN, "Bass"))
        .filter { it.first in keys && it.second in keys }
        // A lamp with a slider needs no plus and minus as well.
        .filterNot { it.first == Key.BRIGHT_UP && app.level != null && app.levelKind == Level.Kind.BRIGHTNESS }
        .also { if (app.levelKind == Level.Kind.BRIGHTNESS) { shown += Key.BRIGHT_UP; shown += Key.BRIGHT_DOWN } }
    if (rockers.isNotEmpty() || Key.MUTE in keys) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        @Composable fun Rocker(up: Key, down: Key, name: String) = Column(
            Modifier.weight(1f, false).widthIn(max = 104.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(rest), horizontalAlignment = Alignment.CenterHorizontally) {
            K(up, Modifier.fillMaxWidth().height(60.dp), Color.Transparent)
            Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            K(down, Modifier.fillMaxWidth().height(60.dp), Color.Transparent)
        }
        rockers.firstOrNull()?.let { Rocker(it.first, it.second, it.third) }
        K(Key.MUTE, Modifier.size(64.dp))
        rockers.drop(1).take(3).forEach { Rocker(it.first, it.second, it.third) }
    }

    // Playback
    val media = listOf(Key.PREV, Key.REWIND, Key.PLAY, Key.PLAY_PAUSE, Key.PAUSE, Key.STOP, Key.FORWARD, Key.NEXT).filter { it in keys }
        .let { m -> if (Key.PLAY in m && Key.PAUSE in m) m - Key.PLAY_PAUSE else m }
    if (Key.PLAY in keys && Key.PAUSE in keys) shown += Key.PLAY_PAUSE
    media.chunked(if (media.size > 5) (media.size + 1) / 2 else 5).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { row.forEach { K(it, Modifier.weight(1f)) } }
    }

    // Colour keys
    val colours = listOf(Key.RED to Color(0xFFD93A32), Key.GREEN to Color(0xFF2E9E57), Key.YELLOW to Color(0xFFE0B020), Key.BLUE to Color(0xFF2F6FDE)).filter { it.first in keys }
    if (colours.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        colours.forEach { (k, c) -> shown += k; Pad(k.label(l), Modifier.weight(1f).height(56.dp).padding(vertical = 10.dp), text = " ", color = c, shape = CircleShape, onPress = send(k)) }
    }

    // Streaming shortcuts
    val apps = listOf(Key.YOUTUBE, Key.NETFLIX, Key.PRIME).filter { it in keys }
    if (apps.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { apps.forEach { K(it, Modifier.weight(1f)) } }

    // Digits are folded away unless there is little else
    val digits = Key.digits.filter { it in keys }
    shown += digits
    if (digits.isNotEmpty()) Folding(T.NUMBERS(l), digits.size == keys.size) {
        (listOf(listOf(Key.N1, Key.N2, Key.N3), listOf(Key.N4, Key.N5, Key.N6), listOf(Key.N7, Key.N8, Key.N9)) + listOf(listOf(null, Key.N0, null))).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { k -> if (k != null && k in keys) K(k, Modifier.weight(1f)) else Spacer(Modifier.weight(1f)) }
            }
        }
    }

    val more = keys.filter { it !in shown }.sortedBy { it.ordinal }
    if (more.isNotEmpty() || d.extras.isNotEmpty()) Folding(T.MORE(l), keys.size < 6) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            more.forEach { k -> Pad(k.label(l), Modifier.padding(vertical = 4.dp).widthIn(min = 76.dp), k.icon(), onPress = send(k)) }
            d.extras.forEach { e -> Pad(e.name, Modifier.padding(vertical = 4.dp).widthIn(min = 76.dp, max = 160.dp), text = e.name) { fresh ->
                app.send(IrCode(e.code), fresh); if (app.prefs.vibrate) app.phone.vibrate() } }
        }
    }
}

@Composable private fun Folding(title: String, open: Boolean, content: @Composable ColumnScope.() -> Unit) {
    var shown by rememberSaveable(title) { mutableStateOf(open) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { shown = !shown }.padding(vertical = 14.dp, horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(if (shown) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
        }
        if (shown) content()
    }
}

@Composable private fun AcRemote(app: AppState, d: Device) {
    val l = app.lang
    val codes = remember(d.id) { app.acCodes(d.id) } ?: return
    val ac = d.ac ?: return
    val s = ac.state()
    val temps = codes.temps(s.mode, s.fan, s.swing)
    val set = { n: AcState -> app.acSet(d, n) }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (ac.on) acWord(s.mode, l) else T.OFF(l), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val i = temps.indexOf(s.temp)
            Pad(Key.TEMP_DOWN.label(l), Modifier.size(64.dp), Icons.Filled.Remove, shape = CircleShape, color = MaterialTheme.colorScheme.background) { if (it && i > 0) set(s.copy(temp = temps[i - 1])) }
            Text(if (s.temp.isEmpty()) "–" else "${s.temp}°", Modifier.widthIn(min = 132.dp), fontSize = 64.sp, fontWeight = FontWeight.Light, textAlign = TextAlign.Center,
                color = if (ac.on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .55f))
            Pad(Key.TEMP_UP.label(l), Modifier.size(64.dp), Icons.Filled.Add, shape = CircleShape, color = MaterialTheme.colorScheme.background) { if (it && i in 0 until temps.lastIndex) set(s.copy(temp = temps[i + 1])) }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pad(T.ON(l), Modifier.weight(1f).height(64.dp), text = T.ON(l), color = MaterialTheme.colorScheme.primary, tint = MaterialTheme.colorScheme.onPrimary) { app.acPower(d, true) }
        Pad(T.OFF(l), Modifier.weight(1f).height(64.dp), text = T.OFF(l)) { app.acPower(d, false) }
    }
    Choice(T.AC_MODE(l), codes.modes, s.mode, { acWord(it, l) }) { set(s.copy(mode = it)) }
    val fans = codes.fans(s.mode)
    if (fans.size > 1) Choice(T.AC_FAN(l), fans, s.fan, { acWord(it, l) }) { set(s.copy(fan = it)) }
    val swings = codes.swings(s.mode, s.fan)
    if (swings.size > 1) Choice(T.AC_SWING(l), swings, s.swing, { acWord(it, l) }) { set(s.copy(swing = it)) }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable fun <V> Choice(title: String, all: List<V>, now: V?, name: (V) -> String, pick: (V) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            all.forEach { v ->
                FilterChip(v == now, { pick(v) }, { Text(name(v), Modifier.padding(vertical = 10.dp)) }, shape = RoundedCornerShape(14.dp),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer, selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer))
            }
        }
    }
}

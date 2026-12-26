package urc.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import urc.core.Key
import urc.core.ir.IrModel
import urc.core.ir.probe
import urc.core.net.*

@Composable fun UrcApp(app: AppState) {
    val l = app.lang
    Column(Modifier.fillMaxSize()) {
        when (val s = app.screen) {
            Screen.Home -> { Bar(app, T.MY_DEVICES(l)) { IconButton({ app.open(Screen.Settings) }) { Icon(Icons.Filled.Settings, T.SETTINGS(l)) } }; Home(app) }
            Screen.Add -> { Bar(app, T.ADD(l)); AddScreen(app) }
            Screen.IrKind -> { Bar(app, T.WHAT(l)); IrKind(app) }
            is Screen.IrBrand -> { Bar(app, kindName(s.kind)(l)); IrBrand(app, s.kind) }
            is Screen.IrTry -> { Bar(app, T.TRY_TITLE(l)); IrTry(app, s) }
            Screen.Scan -> { Bar(app, T.VIA_WIFI(l)); Scan(app) }
            Screen.Manual -> { Bar(app, T.MANUAL(l)); Manual(app) }
            is Screen.Pair -> { Bar(app, s.found.name.ifBlank { s.found.driver.title }); PairScreen(app, s.found) }
            Screen.Vehicles -> { Bar(app, T.VEHICLE(l)); VehiclesScreen(app) }
            is Screen.VehicleSetup -> { Bar(app, s.toy.title); VehicleSetup(app, s.toy) }
            Screen.VehicleScan -> { Bar(app, T.VEHICLE(l)); VehicleScan(app) }
            is Screen.Teach -> { Bar(app, T.TEACH(l)); TeachScreen(app, s.kind) }
            Screen.Bluetooth -> { Bar(app, T.VIA_BT(l)); BtScreen(app) }
            Screen.Settings -> { Bar(app, T.SETTINGS(l)); SettingsScreen(app) }
            is Screen.Remote -> app.device(s.id)?.let { d -> Bar(app, d.name) { DeviceMenu(app, d) }; if (d.via == "toy") DriveScreen(app, d) else RemoteScreen(app, d) }
        }
    }
}

@Composable private fun Bar(app: AppState, title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (app.screen != Screen.Home) IconButton({ app.back() }) { Icon(Icons.Filled.ArrowBack, T.BACK(app.lang)) } else Spacer(Modifier.width(12.dp))
        Text(title, Modifier.weight(1f).padding(start = 4.dp), style = if (app.screen == Screen.Home) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable private fun DeviceMenu(app: AppState, d: Device) {
    val l = app.lang
    var open by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<String?>(null) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Filled.MoreVert, T.MORE(l)) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(T.RENAME(l)) }, { open = false; ask = "rename" })
            DropdownMenuItem({ Text(T.DELETE(l)) }, { open = false; ask = "delete" })
        }
    }
    when (ask) {
        "rename" -> { var n by remember { mutableStateOf(d.name) }
            AlertDialog({ ask = null }, { TextButton({ app.rename(d.id, n); ask = null }) { Text(T.SAVE(l)) } }, dismissButton = { TextButton({ ask = null }) { Text(T.CANCEL(l)) } },
                title = { Text(T.RENAME(l)) }, text = { OutlinedTextField(n, { n = it }, singleLine = true) }) }
        "delete" -> AlertDialog({ ask = null }, { TextButton({ ask = null; app.delete(d.id) }) { Text(T.DELETE(l)) } }, dismissButton = { TextButton({ ask = null }) { Text(T.CANCEL(l)) } },
            title = { Text(d.name) }, text = { Text(T.DELETE_Q(l)) })
    }
}

@Composable private fun Home(app: AppState) {
    val l = app.lang
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        if (app.devices.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Filled.SettingsRemote, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(20.dp))
            Text(T.EMPTY_TITLE(l), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Text(T.EMPTY_TEXT(l), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        } else LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(app.devices, { it.id }) { d ->
                Column(Modifier.clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable { app.open(Screen.Remote(d.id)) }.padding(18.dp).fillMaxWidth().heightIn(min = 104.dp),
                    verticalArrangement = Arrangement.SpaceBetween) {
                    Icon(kindIcon(d.kind), null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(d.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(when (d.via) { "ir" -> T.VIA_IR(l); "net" -> T.VIA_WIFI(l); "bt" -> T.VIA_BT(l); else -> Toy.of(d.driver)?.title.orEmpty() }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Button({ app.open(Screen.Add) }, Modifier.fillMaxWidth().padding(vertical = 16.dp).height(60.dp), shape = RoundedCornerShape(20.dp)) {
            Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(T.ADD(l), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable internal fun Row2(icon: ImageVector, title: String, text: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick).padding(18.dp).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable internal fun Page(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable private fun AddScreen(app: AppState) = Page {
    val l = app.lang
    Text(T.HOW(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row2(Icons.Filled.SettingsRemote, T.VIA_IR(l), T.VIA_IR_TEXT(l)) { app.open(Screen.IrKind) }
    Row2(Icons.Filled.Wifi, T.VIA_WIFI(l), T.VIA_WIFI_TEXT(l)) { app.open(Screen.Scan) }
    Row2(kindIcon("vehicle"), T.VEHICLE(l), T.VEHICLE_TEXT(l)) { app.open(Screen.Vehicles) }
    if (app.phone.bluetooth != null) Row2(Icons.Filled.Bluetooth, T.VIA_BT(l), T.VIA_BT_TEXT(l)) { app.open(Screen.Bluetooth) }
    Row2(Icons.Filled.FolderOpen, T.VIA_FILE(l), T.VIA_FILE_TEXT(l)) { app.importFile() }
    app.message?.let { Status(it(l), false) }
}

// ---------------------------------------------------------------- infrared

/** Says which adapter is in use, or what to do about one that cannot be used yet. */
@Composable internal fun AdapterLine(app: AppState) {
    val l = app.lang
    val a = app.phone.adapter
    when {
        app.prefs.sender != "phone" -> {}
        a?.sender != null -> Status("${T.ADAPTER_READY(l)}: ${a.name}", true)
        a?.allow != null -> Button({ a.allow.invoke() }, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(20.dp)) { Text(T.ADAPTER_ALLOW(l)) }
        a != null -> Notice(T.ADAPTER_UNKNOWN(l), a.details)
    }
    if (app.sender == null && a == null) Notice(T.NO_IR(l), T.NO_IR_TEXT(l))
}

@Composable private fun IrKind(app: AppState) = Page {
    val l = app.lang
    AdapterLine(app)
    kindOrder.filter { it in app.phone.db.kinds }.forEach { k -> Row2(kindIcon(k), kindName(k)(l)) { app.open(Screen.IrBrand(k)) } }
}

@Composable private fun IrBrand(app: AppState, kind: String) {
    val l = app.lang
    var q by remember { mutableStateOf("") }
    val brands = remember(kind) { app.phone.db.brands(kind) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text(T.SEARCH(l)) }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true, shape = RoundedCornerShape(18.dp)) }
        if (app.sender is IrLearner && kind != "ac") item { TextButton({ app.open(Screen.Teach(kind)) }, Modifier.heightIn(min = 52.dp)) { Text(T.TEACH(l)) } }
        item { TextButton({ app.open(Screen.IrTry(kind, null)) }, Modifier.heightIn(min = 52.dp)) { Text(T.UNKNOWN_BRAND(l)) } }
        items(brands.filter { fold(q) in fold(it) }) { b ->
            Text(b, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { app.open(Screen.IrTry(kind, b)) }.padding(vertical = 16.dp, horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Lets "arcelik" find "Arçelik". */
private fun fold(s: String) = buildString {
    for (c in s.trim().lowercase()) { val i = FROM.indexOf(c); if (i >= 0) append(TO[i]) else if (c.isLetterOrDigit() || c == ' ') append(c) }
}
private const val FROM = "ıəçşğöüáàâäãåéèêëíìîïóòôõúùûñýßžščřń"
private const val TO = "iecsgouaaaaaaeeeeiiiioooouuunyszscrn"

@Composable private fun IrTry(app: AppState, s: Screen.IrTry) {
    val l = app.lang
    val db = app.phone.db
    val list by produceState<List<IrModel>?>(null, s) { value = withContext(Dispatchers.Default) { db.candidates(s.kind, s.brand) } }
    var i by remember(s) { mutableStateOf(0) }
    var auto by remember(s) { mutableStateOf(false) }
    var stopped by remember(s) { mutableStateOf(false) }
    var name by remember(s) { mutableStateOf<String?>(null) }
    val all = list ?: return
    if (all.isEmpty()) return
    val m = all[i]
    fun send(off: Boolean = false) {
        if (s.kind == "ac") { val c = db.climate(all[i]); if (off) app.send(c.off) else { c.on?.let { app.send(it) }; app.send(c.signal(app.acStart(c))) } }
        else db.remote(all[i]).probe()?.let { app.send(it.second) }
        if (app.prefs.vibrate) app.phone.vibrate()
    }
    LaunchedEffect(auto) {
        while (auto) { send(); delay(if (s.kind == "ac") 3000 else 1800); if (i < all.lastIndex) i++ else auto = false }
    }
    Page {
        AdapterLine(app)
        Text(T.TRY_TEXT(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("${i + 1} / ${all.size}", style = MaterialTheme.typography.titleLarge)
            Text((if (s.brand == null) m.brand + " · " else "") + m.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (s.kind == "ac") Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Pad(T.AC_ON_TEST(l), Modifier.weight(1f).height(72.dp), text = T.AC_ON_TEST(l), color = MaterialTheme.colorScheme.primary, tint = MaterialTheme.colorScheme.onPrimary) { send() }
                Pad(T.AC_OFF_TEST(l), Modifier.weight(1f).height(72.dp), text = T.AC_OFF_TEST(l), color = MaterialTheme.colorScheme.background) { send(true) }
            } else {
                val r = remember(m) { db.remote(m) }
                val p = r.probe()
                val key = p?.first?.let { n -> Key.entries.firstOrNull { it.name == n } }
                Pad(key?.label(l) ?: p?.first.orEmpty(), Modifier.size(104.dp), key?.icon(), text = key?.label(l) ?: p?.first, shape = CircleShape, color = MaterialTheme.colorScheme.primary, tint = MaterialTheme.colorScheme.onPrimary) { send() }
                val also = listOf(Key.VOL_UP, Key.MUTE, Key.CH_UP, Key.SPEED, Key.BRIGHT_UP).filter { it in r.keys && it != key }.take(3)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { also.forEach { k -> Pad(k.label(l), text = k.label(l), color = MaterialTheme.colorScheme.background) { fresh -> app.send(r.keys.getValue(k), fresh) } } }
            }
        }
        app.message?.let { Status(it(l), false) }
        if (auto) Button({ auto = false; stopped = true }, Modifier.fillMaxWidth().height(64.dp), shape = RoundedCornerShape(20.dp)) { Text(T.TRY_STOP(l)) }
        else {
            if (stopped) Text(T.TRY_AFTER(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button({ name = (s.brand ?: m.brand).takeIf { it != "Unknown" }?.let { "$it " }.orEmpty() + kindName(s.kind)(l).let { if (s.brand == null && m.brand == "Unknown") it else it.lowercase() } }, Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(20.dp)) { Text(T.TRY_YES(l)) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ i--; send() }, Modifier.weight(1f).height(56.dp), enabled = i > 0, shape = RoundedCornerShape(20.dp)) { Text(T.TRY_PREV(l)) }
                OutlinedButton({ i++; send() }, Modifier.weight(1f).height(56.dp), enabled = i < all.lastIndex, shape = RoundedCornerShape(20.dp)) { Text(T.TRY_NEXT(l)) }
            }
            if (all.size > 3) TextButton({ stopped = false; auto = true }, Modifier.fillMaxWidth().height(52.dp)) { Text(T.TRY_AUTO(l)) }
        }
    }
    name?.let { n ->
        AlertDialog({ name = null }, { TextButton({ app.addIr(s.kind, m, n.ifBlank { m.brand }) }) { Text(T.SAVE(l)) } }, dismissButton = { TextButton({ name = null }) { Text(T.CANCEL(l)) } },
            title = { Text(T.NAME(l)) }, text = { OutlinedTextField(n, { name = it }, singleLine = true) })
    }
}

// ---------------------------------------------------------------- network

@Composable private fun Scan(app: AppState) {
    val l = app.lang
    var run by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    val found = remember { mutableStateListOf<Found>() }
    val net = remember(run) { app.phone.network() }
    LaunchedEffect(run) {
        busy = true; found.clear()
        val scope = this
        if (net != null) withContext(app.io) { runCatching { app.phone.multicast { Discovery.run(net.first, net.second, app.phone.canAskEverybody) { f -> scope.launch(Dispatchers.Main) {
            // The same device can answer twice, once with its real name.
            val i = found.indexOfFirst { it.driver == f.driver && it.host == f.host }
            if (i < 0) found += f else if (found[i].name.length < f.name.length) found[i] = f.copy(creds = found[i].creds + f.creds)
        } } } } }
        busy = false
    }
    Page {
        if (net == null) Notice(T.NO_WIFI(l), T.SCAN_NONE(l))
        else if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(T.SCAN(l), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else if (found.isEmpty()) Text(T.SCAN_NONE(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
        found.sortedWith(compareBy({ it.driver.ordinal }, { it.name })).forEach { f ->
            Row2(kindIcon(when (f.driver.category) { Driver.Category.TV -> "tv"; Driver.Category.BOX -> "box"; Driver.Category.AUDIO -> "audio"; Driver.Category.VACUUM -> "vacuum"; else -> "light" }),
                f.name.ifBlank { f.driver.title }, "${f.driver.title} · ${f.host}") { app.open(Screen.Pair(f)) }
        }
        if (!busy) OutlinedButton({ run++ }, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(20.dp)) { Text(T.SCAN_AGAIN(l)) }
        TextButton({ app.open(Screen.Manual) }, Modifier.fillMaxWidth().height(52.dp)) { Text(T.MANUAL(l)) }
    }
}

@Composable private fun Manual(app: AppState) = Page {
    val l = app.lang
    var d by remember { mutableStateOf(Driver.ANDROID_TV) }
    var host by remember { mutableStateOf("") }
    OutlinedTextField(host, { host = it.trim() }, Modifier.fillMaxWidth(), label = { Text(T.ADDRESS(l)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    Choice(T.KIND(l), Driver.entries.filter { it.manual }, d, { it.title }) { d = it }
    Button({ app.open(Screen.Pair(Found(d, host, d.port, d.title))) }, Modifier.fillMaxWidth().height(60.dp), enabled = host.isNotEmpty(), shape = RoundedCornerShape(20.dp)) { Text(T.CONNECT(l)) }
}

@Composable private fun PairScreen(app: AppState, f: Found) {
    val l = app.lang
    val scope = rememberCoroutineScope()
    val cfg = remember(f) { DeviceConfig(f.host, f.port, f.creds) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<T?>(null) }
    var pairing by remember { mutableStateOf<CodePairing?>(null) }
    var code by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    DisposableEffect(f) { onDispose { val p = pairing; if (p != null) CoroutineScope(app.io).launch { runCatching { p.close() } } } }

    fun work(block: () -> Unit, after: () -> Unit) {
        busy = true; error = null
        scope.launch {
            val e = withContext(app.io) { runCatching { block() }.exceptionOrNull() }
            busy = false
            if (e == null) after() else error = ((e as? RemoteException)?.problem ?: Problem.UNREACHABLE).text()
        }
    }
    /** Proves that the device really answers before it is saved. */
    fun finish() = work({ f.driver.open(cfg).use { it.connect() } }) { app.addNet(f, cfg) }
    fun showCode() = work({ pairing?.close(); pairing = f.driver.pair!!(cfg) }) { code = "" }

    LaunchedEffect(f) { when (f.driver.pairing) { Pairing.CODE_ON_SCREEN -> showCode(); Pairing.NONE, Pairing.ACCEPT_ON_SCREEN -> finish(); else -> {} } }

    Page {
        Text("${f.driver.title} · ${f.host}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(if (f.driver == Driver.ADB) T.ACCEPT_ADB(l) else if (f.driver.pairing == Pairing.ACCEPT_ON_SCREEN) T.ACCEPT(l) else T.CONNECTING(l)) }
        error?.let { Status(it(l), false) }
        when (f.driver.pairing) {
            Pairing.CODE_ON_SCREEN -> if (pairing != null) {
                OutlinedTextField(code, { code = it.trim() }, Modifier.fillMaxWidth(), label = { Text(T.CODE(l)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (f.driver == Driver.ANDROID_TV) KeyboardType.Ascii else KeyboardType.Number))
                Button({ val c = code; work({ pairing!!.finish(c) }) { finish() } }, Modifier.fillMaxWidth().height(60.dp), enabled = !busy && code.length >= 4, shape = RoundedCornerShape(20.dp)) { Text(T.CONNECT(l)) }
            }
            Pairing.TOKEN -> {
                Text(T.TOKEN_TEXT(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(code, { code = it.trim() }, Modifier.fillMaxWidth(), label = { Text(T.TOKEN(l)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                Button({ cfg["token"] = code; finish() }, Modifier.fillMaxWidth().height(60.dp), enabled = !busy && code.length == 32, shape = RoundedCornerShape(20.dp)) { Text(T.CONNECT(l)) }
            }
            Pairing.PRESS_BUTTON -> {
                Text(if (f.driver == Driver.ROOMBA) T.ROOMBA_STEP(l) else T.BRIDGE_BUTTON(l))
                Button({ work({ f.driver.pair!!(cfg).use { it.finish("") } }) { finish() } }, Modifier.fillMaxWidth().height(60.dp), enabled = !busy, shape = RoundedCornerShape(20.dp)) { Text(T.CONNECT(l)) }
            }
            Pairing.LOGIN -> {
                Text(T.LOGIN_HINT(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text(T.USER(l)) }, singleLine = true)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(T.PASSWORD(l)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Button({ cfg["user"] = user; cfg["password"] = password; finish() }, Modifier.fillMaxWidth().height(60.dp), enabled = !busy, shape = RoundedCornerShape(20.dp)) { Text(T.CONNECT(l)) }
            }
            else -> {}
        }
        if (error != null && !busy) OutlinedButton({ if (f.driver.pairing == Pairing.CODE_ON_SCREEN) showCode() else finish() }, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(20.dp)) { Text(T.RETRY(l)) }
    }
}

// ---------------------------------------------------------------- bluetooth, settings

@Composable private fun BtScreen(app: AppState) = Page {
    val l = app.lang
    val b = app.phone.bluetooth
    var ok by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { if (b == null) ok = false else b.start { ok = it } }
    if (ok == false) Notice(T.BT_NONE(l), T.VIA_WIFI_TEXT(l))
    if (ok == true && b != null) {
        Text(T.BT_STEP1(l)); Text(T.BT_STEP2(l))
        Button({ b.makeVisible() }, Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(20.dp)) { Text(T.BT_VISIBLE(l)) }
        Status(b.connected?.let { "${T.READY(l)}: $it" } ?: T.BT_WAIT(l), b.connected != null)
        if (b.connected != null) Button({ app.addBt() }, Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(20.dp)) { Text(T.SAVE(l)) }
    }
}

@Composable private fun SettingsScreen(app: AppState) = Page {
    val l = app.lang
    val p = app.prefs
    val scope = rememberCoroutineScope()
    var boxes by remember { mutableStateOf<List<Broadlink.Found>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf(if (p.sender == "tasmota") p.senderHost else "") }
    Choice(T.LANGUAGE(l), Lang.entries, l, { it.title }) { app.change(p.copy(language = it.code)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(T.VIBRATE(l), Modifier.weight(1f)); Switch(p.vibrate, { app.change(p.copy(vibrate = it)) })
    }
    Divider()
    Text(T.IR_SENDER(l), fontWeight = FontWeight.SemiBold)
    for ((id, name) in listOf("phone" to T.IR_PHONE(l)) + (if (app.phone.sound != null) listOf("sound" to T.IR_SOUND(l)) else emptyList()))
        Row(Modifier.fillMaxWidth().clickable { app.change(p.copy(sender = id)) }, verticalAlignment = Alignment.CenterVertically) { RadioButton(p.sender == id, null, Modifier.padding(12.dp)); Text(name) }
    app.phone.adapter.let { a ->
        if (a == null) Text(T.ADAPTER_NONE(l), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else { AdapterLine(app); if (a.sender != null) Text("${T.ADAPTER(l)}: ${a.details}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (p.sender == "broadlink") Status("${T.READY(l)}: ${p.senderName} · ${p.senderHost}", true)
    OutlinedButton({ busy = true; scope.launch { boxes = withContext(app.io) { runCatching { app.phone.multicast { Broadlink.discover(app.neighbours()) } }.getOrDefault(emptyList()) }.filter { Broadlink.isRemote(it.type) }; busy = false } },
        Modifier.fillMaxWidth().height(56.dp), enabled = !busy, shape = RoundedCornerShape(20.dp)) { Text(T.IR_FIND(l)) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    boxes?.let { b -> if (b.isEmpty()) Text(T.SCAN_NONE(l), color = MaterialTheme.colorScheme.onSurfaceVariant)
        b.forEach { x -> Row2(Icons.Filled.SettingsRemote, x.name.ifBlank { "Broadlink" }, if (x.locked) T.IR_LOCKED(l) else x.host) {
            app.change(p.copy(sender = "broadlink", senderHost = x.host, senderName = x.name, senderCreds = mapOf("type" to "${x.type}", "mac" to x.mac))); boxes = null } } }
    OutlinedTextField(host, { host = it.trim() }, Modifier.fillMaxWidth(), label = { Text(T.IR_TASMOTA(l)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        trailingIcon = { if (host.isNotEmpty()) IconButton({ app.change(p.copy(sender = "tasmota", senderHost = host, senderName = "Tasmota")) }) { Icon(Icons.Filled.Check, T.SAVE(l), tint = if (p.sender == "tasmota" && p.senderHost == host) MaterialTheme.colorScheme.primary else LocalContentColor.current) } })
    Divider()
    Text(T.ABOUT(l), fontWeight = FontWeight.SemiBold)
    Text(T.ABOUT_TEXT(l), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

package urc.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import urc.core.Key

/** The remote's body is graphite, keys sit slightly above it, and one ember colour marks power and choices. */
private val Dark = darkColorScheme(
    primary = Color(0xFFFF6B45), onPrimary = Color(0xFF2A0B02), primaryContainer = Color(0xFF4A2116), onPrimaryContainer = Color(0xFFFFDACF),
    secondary = Color(0xFF9DB4C6), onSecondary = Color(0xFF0F1D27), secondaryContainer = Color(0xFF2C3944), onSecondaryContainer = Color(0xFFD6E5F0),
    background = Color(0xFF14161A), onBackground = Color(0xFFECEDEF), surface = Color(0xFF14161A), onSurface = Color(0xFFECEDEF),
    surfaceVariant = Color(0xFF23272E), onSurfaceVariant = Color(0xFFB5BBC4), outline = Color(0xFF474E59), error = Color(0xFFFFB4A9), onError = Color(0xFF680003),
)
private val Light = lightColorScheme(
    primary = Color(0xFFC23A16), onPrimary = Color.White, primaryContainer = Color(0xFFFFDACF), onPrimaryContainer = Color(0xFF3B0B00),
    secondary = Color(0xFF46606F), onSecondary = Color.White, secondaryContainer = Color(0xFFD5E3ED), onSecondaryContainer = Color(0xFF122029),
    background = Color(0xFFE9EBEE), onBackground = Color(0xFF191C20), surface = Color(0xFFE9EBEE), onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFFFFFFF), onSurfaceVariant = Color(0xFF4B525C), outline = Color(0xFFB4BAC3), error = Color(0xFFBA1A1A), onError = Color.White,
)

@Composable fun UrcTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (dark) Dark else Light) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
    }

/** Presses once at the touch, then repeats while held when [repeat] is set. TalkBack gets an ordinary click. */
fun Modifier.press(label: String, repeat: Boolean, onDown: (fresh: Boolean) -> Unit): Modifier = composed {
    val act by rememberUpdatedState(onDown)
    var down by remember { mutableStateOf(false) }
    val veil = LocalContentColor.current.copy(alpha = if (down) 0.16f else 0f)
    this.drawWithContent { drawContent(); drawRect(veil) }
        .semantics(mergeDescendants = true) { role = Role.Button; contentDescription = label; onClick { act(true); true } }
        .pointerInput(repeat) {
            coroutineScope {
                detectTapGestures(onPress = {
                    down = true
                    act(true)
                    val job = if (repeat) launch { delay(450); while (true) { act(false); delay(170) } } else null
                    try { tryAwaitRelease() } finally { job?.cancel(); down = false }
                })
            }
        }
}

@Composable fun Pad(
    label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, text: String? = null, repeat: Boolean = false,
    color: Color = MaterialTheme.colorScheme.surfaceVariant, tint: Color = MaterialTheme.colorScheme.onSurface,
    shape: Shape = RoundedCornerShape(20.dp), onPress: (Boolean) -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides tint) {
        Box(modifier.defaultMinSize(minWidth = 56.dp, minHeight = 56.dp).clip(shape).background(color).press(label, repeat, onPress).padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, Modifier.size(26.dp))
            else Text(text ?: label, Modifier.clearAndSetSemantics { }, fontSize = if ((text ?: label).length > 3) 13.sp else 20.sp,
                fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
        }
    }
}

fun Key.icon(): ImageVector? = when (this) {
    Key.POWER, Key.POWER_OFF -> Icons.Filled.PowerSettingsNew
    Key.SOURCE -> Icons.Filled.Input
    Key.BACK -> Icons.Filled.ArrowBack
    Key.EXIT -> Icons.Filled.Close
    Key.HOME -> Icons.Filled.Home
    Key.MENU -> Icons.Filled.Menu
    Key.SETTINGS -> Icons.Filled.Settings
    Key.INFO -> Icons.Filled.Info
    Key.GUIDE -> Icons.Filled.List
    Key.VOL_UP, Key.CH_UP, Key.BRIGHT_UP, Key.SPEED_UP, Key.TEMP_UP, Key.BASS_UP -> Icons.Filled.Add
    Key.VOL_DOWN, Key.CH_DOWN, Key.BRIGHT_DOWN, Key.SPEED_DOWN, Key.TEMP_DOWN, Key.BASS_DOWN -> Icons.Filled.Remove
    Key.MUTE -> Icons.Filled.VolumeOff
    Key.UP -> Icons.Filled.KeyboardArrowUp
    Key.DOWN -> Icons.Filled.KeyboardArrowDown
    Key.LEFT -> Icons.Filled.KeyboardArrowLeft
    Key.RIGHT -> Icons.Filled.KeyboardArrowRight
    Key.PLAY -> Icons.Filled.PlayArrow
    Key.PAUSE -> Icons.Filled.Pause
    Key.PLAY_PAUSE -> Icons.Filled.PlayArrow
    Key.STOP -> Icons.Filled.Stop
    Key.REWIND -> Icons.Filled.FastRewind
    Key.FORWARD -> Icons.Filled.FastForward
    Key.PREV -> Icons.Filled.SkipPrevious
    Key.NEXT -> Icons.Filled.SkipNext
    Key.RECORD -> Icons.Filled.FiberManualRecord
    Key.EJECT -> Icons.Filled.Eject
    Key.APPS -> Icons.Filled.Apps
    Key.SUBTITLE -> Icons.Filled.Subtitles
    Key.LIGHT -> Icons.Filled.Lightbulb
    Key.TIMER -> Icons.Filled.Timer
    Key.BLUETOOTH -> Icons.Filled.Bluetooth
    Key.DOCK -> Icons.Filled.Home
    Key.FIND -> Icons.Filled.LocationOn
    else -> null
}

fun kindIcon(kind: String): ImageVector = when (kind) {
    "tv" -> Icons.Filled.Tv
    "ac" -> Icons.Filled.AcUnit
    "audio" -> Icons.Filled.Speaker
    "box" -> Icons.Filled.SettingsInputHdmi
    "disc" -> Icons.Filled.Album
    "projector" -> Icons.Filled.Videocam
    "fan" -> Icons.Filled.Air
    "heater" -> Icons.Filled.LocalFireDepartment
    "light" -> Icons.Filled.Lightbulb
    "vacuum" -> Icons.Filled.CleaningServices
    "toy" -> Icons.Filled.SmartToy
    "vehicle" -> Icons.Filled.SportsEsports
    else -> Icons.Filled.SettingsRemote
}

fun kindName(kind: String): T = when (kind) {
    "tv" -> T.KIND_TV; "ac" -> T.KIND_AC; "audio" -> T.KIND_AUDIO; "box" -> T.KIND_BOX; "disc" -> T.KIND_DISC
    "projector" -> T.KIND_PROJECTOR; "fan" -> T.KIND_FAN; "heater" -> T.KIND_HEATER; "light" -> T.KIND_LIGHT; "vacuum" -> T.KIND_VACUUM; "toy" -> T.KIND_TOY; "vehicle" -> T.VEHICLE; else -> T.KIND_OTHER
}
val kindOrder = listOf("tv", "ac", "audio", "box", "light", "fan", "vacuum", "projector", "disc", "heater", "toy", "other")

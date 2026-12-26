package urc.core

import kotlinx.serialization.json.Json

/** Every button the app can draw itself. Anything else a remote has is kept under its own name. */
enum class Key {
    POWER, POWER_ON, POWER_OFF, SOURCE,
    UP, DOWN, LEFT, RIGHT, OK, BACK, EXIT, HOME, MENU, SETTINGS, INFO, GUIDE,
    VOL_UP, VOL_DOWN, MUTE, CH_UP, CH_DOWN,
    N0, N1, N2, N3, N4, N5, N6, N7, N8, N9,
    RED, GREEN, YELLOW, BLUE,
    PLAY, PAUSE, PLAY_PAUSE, STOP, REWIND, FORWARD, PREV, NEXT, RECORD, EJECT,
    SUBTITLE, AUDIO, TELETEXT, ASPECT, SLEEP,
    HDMI1, HDMI2, HDMI3, HDMI4, NETFLIX, YOUTUBE, PRIME, APPS,
    BASS_UP, BASS_DOWN, BLUETOOTH,
    SPEED_UP, SPEED_DOWN, SPEED, SWING, TIMER, MODE, TEMP_UP, TEMP_DOWN,
    LIGHT, BRIGHT_UP, BRIGHT_DOWN, WHITE, FLASH, STROBE, FADE, SMOOTH;

    companion object {
        val digits = listOf(N0, N1, N2, N3, N4, N5, N6, N7, N8, N9)
        /** Keys that make sense to repeat while held. */
        val repeating = setOf(
            VOL_UP, VOL_DOWN, CH_UP, CH_DOWN, UP, DOWN, LEFT, RIGHT,
            TEMP_UP, TEMP_DOWN, BRIGHT_UP, BRIGHT_DOWN, BASS_UP, BASS_DOWN,
        )

        private val byName: Map<String, Key> by lazy {
            val text = Key::class.java.getResourceAsStream("/keynames.json")!!.bufferedReader().readText()
            val table = Json.decodeFromString<Map<String, List<String>>>(text)
            buildMap { for ((k, names) in table) for (n in names) putIfAbsent(clean(n), valueOf(k)) }
        }

        /** Same rules as `clean()` in tools/build_irdb.py. */
        fun clean(name: String): String {
            var s = name.lowercase().replace("+", " up ").replace("▲", " up ").replace("▼", " down ")
            s = Regex("-\\s*$").replace(s, " down ")
            s = s.filter { it in 'a'..'z' || it in '0'..'9' }
            return if (s.length > 3 && s.startsWith("cmd")) s.drop(3) else s
        }

        fun fromName(name: String): Key? = byName[clean(name)]
    }
}

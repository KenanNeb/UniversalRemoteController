package urc.core.net

/** How the first connection is confirmed. */
enum class Pairing {
    NONE,
    /** The device asks on its own screen; connecting simply waits for "yes". */
    ACCEPT_ON_SCREEN,
    /** The device shows a code that has to be typed into the app. */
    CODE_ON_SCREEN,
    /** A button on the device has to be pressed. */
    PRESS_BUTTON,
    /** User name and password, set in the device's own settings; may be empty. */
    LOGIN,
    /** A secret the owner has to look up elsewhere. */
    TOKEN,
}

/** Every kind of network device the app can talk to. [id] is stored with saved devices, so it must not change. */
enum class Driver(
    val id: String, val title: String, val category: Category, val port: Int, val pairing: Pairing,
    val open: (DeviceConfig) -> Remote, val pair: ((DeviceConfig) -> CodePairing)? = null,
) {
    ANDROID_TV("androidtv", "Android TV / Google TV", Category.TV, 6466, Pairing.CODE_ON_SCREEN, ::AndroidTv, { AndroidTv.pair(it) }),
    SAMSUNG("samsung", "Samsung (2016+)", Category.TV, 8002, Pairing.ACCEPT_ON_SCREEN, { SamsungTizen(it) }),
    SAMSUNG_OLD("samsung-legacy", "Samsung (2010–2013)", Category.TV, 55000, Pairing.ACCEPT_ON_SCREEN, ::SamsungLegacy),
    LG("lg", "LG webOS (2014+)", Category.TV, 3001, Pairing.ACCEPT_ON_SCREEN, { LgWebOs(it) }),
    SONY("sony", "Sony Bravia", Category.TV, 80, Pairing.CODE_ON_SCREEN, ::SonyBravia, { SonyBravia.pair(it) }),
    PHILIPS("philips", "Philips (2010–2015)", Category.TV, 1925, Pairing.NONE, ::PhilipsJointSpace),
    PANASONIC("panasonic", "Panasonic Viera", Category.TV, 55000, Pairing.NONE, ::PanasonicViera),
    VIZIO("vizio", "Vizio SmartCast", Category.TV, 7345, Pairing.CODE_ON_SCREEN, ::VizioSmartCast, { VizioSmartCast.pair(it) }),
    ROKU("roku", "Roku", Category.BOX, 8060, Pairing.NONE, ::Roku),
    ADB("adb", "Fire TV / Android box (ADB)", Category.BOX, 5555, Pairing.ACCEPT_ON_SCREEN, { AdbRemote(it) }),
    KODI("kodi", "Kodi", Category.BOX, 8080, Pairing.LOGIN, ::Kodi),
    ENIGMA2("enigma2", "Enigma2 (Dreambox, VU+)", Category.BOX, 80, Pairing.LOGIN, ::Enigma2),
    UPNP("upnp", "DLNA / UPnP", Category.AUDIO, 80, Pairing.NONE, ::UpnpRenderer),
    YAMAHA("yamaha", "Yamaha MusicCast", Category.AUDIO, 80, Pairing.NONE, ::YamahaMusicCast),
    DENON("denon", "Denon / Marantz", Category.AUDIO, 23, Pairing.NONE, ::DenonMarantz),
    ONKYO("onkyo", "Onkyo / Pioneer / Integra", Category.AUDIO, 60128, Pairing.NONE, ::OnkyoIscp),
    HUE("hue", "Philips Hue", Category.LIGHT, 80, Pairing.PRESS_BUTTON, ::HueBridge, { HueBridge.pair(it) }),
    YEELIGHT("yeelight", "Yeelight / Xiaomi", Category.LIGHT, 55443, Pairing.NONE, ::Yeelight),
    WIZ("wiz", "WiZ", Category.LIGHT, 38899, Pairing.NONE, ::Wiz),
    LIFX("lifx", "LIFX", Category.LIGHT, 56700, Pairing.NONE, ::Lifx),
    TASMOTA("tasmota", "Tasmota", Category.LIGHT, 80, Pairing.NONE, ::Tasmota),
    SHELLY("shelly", "Shelly", Category.LIGHT, 80, Pairing.NONE, ::Shelly),
    VALETUDO("valetudo", "Valetudo", Category.VACUUM, 80, Pairing.LOGIN, ::Valetudo),
    ROOMBA("roomba", "iRobot Roomba", Category.VACUUM, 8883, Pairing.PRESS_BUTTON, ::Roomba, { Roomba.pair(it) }),
    MI_VACUUM("mi-vacuum", "Xiaomi / Roborock", Category.VACUUM, 54321, Pairing.TOKEN, ::MiVacuum);

    enum class Category { TV, BOX, AUDIO, LIGHT, VACUUM }

    /** Discovery alone cannot supply what a DLNA player needs typed by hand. */
    val manual get() = this != UPNP

    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
}

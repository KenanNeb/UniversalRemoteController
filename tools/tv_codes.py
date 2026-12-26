"""Hand-written table of the infrared codes shared by whole TV families.

Each family is (protocol, address, {key: command}); commands are plain numbers from the public protocol
descriptions. `BRANDS` says which families a brand's sets are known to use, most likely first. The app tries
them in that order when the user looks for the right code.
"""

def digits(first, zero=None, step=1):
    d = {f"N{i}": first + (i - 1) * step for i in range(1, 10)}
    d["N0"] = first - 1 if zero is None else zero
    return d

FAMILIES = {
    "samsung": ("Samsung32", 0x07, {
        "POWER": 0x02, "POWER_ON": 0x99, "POWER_OFF": 0x98, "SOURCE": 0x01, "VOL_UP": 0x07, "VOL_DOWN": 0x0B,
        "MUTE": 0x0F, "CH_UP": 0x12, "CH_DOWN": 0x10, "UP": 0x60, "DOWN": 0x61, "LEFT": 0x65, "RIGHT": 0x62,
        "OK": 0x68, "BACK": 0x58, "EXIT": 0x2D, "MENU": 0x1A, "HOME": 0x79, "INFO": 0x1F, "GUIDE": 0x4F,
        "N1": 0x04, "N2": 0x05, "N3": 0x06, "N4": 0x08, "N5": 0x09, "N6": 0x0A, "N7": 0x0C, "N8": 0x0D,
        "N9": 0x0E, "N0": 0x11, "RED": 0x6C, "GREEN": 0x14, "YELLOW": 0x15, "BLUE": 0x16,
        "PLAY": 0x47, "PAUSE": 0x4A, "STOP": 0x46, "REWIND": 0x45, "FORWARD": 0x48, "TELETEXT": 0x2C,
        "SETTINGS": 0x4B, "SLEEP": 0x03}),
    "lg": ("NEC", 0x04, {
        "POWER": 0x08, "POWER_ON": 0xC4, "POWER_OFF": 0xC5, "SOURCE": 0x0B, "VOL_UP": 0x02, "VOL_DOWN": 0x03,
        "MUTE": 0x09, "CH_UP": 0x00, "CH_DOWN": 0x01, "UP": 0x40, "DOWN": 0x41, "LEFT": 0x07, "RIGHT": 0x06,
        "OK": 0x44, "BACK": 0x28, "EXIT": 0x5B, "MENU": 0x43, "HOME": 0x7C, "INFO": 0xAA, "GUIDE": 0xAB,
        "RED": 0x72, "GREEN": 0x71, "YELLOW": 0x63, "BLUE": 0x61, "PLAY": 0xB0, "PAUSE": 0xBA, "STOP": 0xB1,
        "REWIND": 0x8F, "FORWARD": 0x8E, "TELETEXT": 0x20, "SUBTITLE": 0x39, "SLEEP": 0x0E,
        "HDMI1": 0xCE, "HDMI2": 0xCC, "HDMI3": 0xE9, **digits(0x11)}),
    "sony": ("SIRC", 0x01, {
        "POWER": 0x15, "POWER_ON": 0x2E, "POWER_OFF": 0x2F, "SOURCE": 0x25, "VOL_UP": 0x12, "VOL_DOWN": 0x13,
        "MUTE": 0x14, "CH_UP": 0x10, "CH_DOWN": 0x11, "UP": 0x74, "DOWN": 0x75, "LEFT": 0x34, "RIGHT": 0x33,
        "OK": 0x65, "HOME": 0x60, "INFO": 0x3A, "SLEEP": 0x36, **digits(0x00, zero=0x09),
        "BACK": ("SIRC15", 0x97, 0x23), "SETTINGS": ("SIRC15", 0x97, 0x36), "RED": ("SIRC15", 0x97, 0x25),
        "GREEN": ("SIRC15", 0x97, 0x26), "YELLOW": ("SIRC15", 0x97, 0x27), "BLUE": ("SIRC15", 0x97, 0x24),
        "PLAY": ("SIRC15", 0x97, 0x1A), "PAUSE": ("SIRC15", 0x97, 0x19), "STOP": ("SIRC15", 0x97, 0x18),
        "REWIND": ("SIRC15", 0x97, 0x1B), "FORWARD": ("SIRC15", 0x97, 0x1C), "GUIDE": ("SIRC15", 0xA4, 0x5B)}),
    "philips_rc6": ("RC6", 0x00, {
        "POWER": 0x0C, "SOURCE": 0x38, "VOL_UP": 0x10, "VOL_DOWN": 0x11, "MUTE": 0x0D, "CH_UP": 0x20,
        "CH_DOWN": 0x21, "UP": 0x58, "DOWN": 0x59, "LEFT": 0x5A, "RIGHT": 0x5B, "OK": 0x5C, "BACK": 0x0A,
        "HOME": 0x54, "INFO": 0x0F, "RED": 0x6D, "GREEN": 0x6E, "YELLOW": 0x6F, "BLUE": 0x70, "PLAY": 0x2C,
        "PAUSE": 0x30, "STOP": 0x31, "REWIND": 0x2B, "FORWARD": 0x28, "TELETEXT": 0x3C, "SUBTITLE": 0x4B,
        "GUIDE": 0xCC, "SETTINGS": 0x40, "ASPECT": 0xF5, **digits(0x01)}),
    "rc5": ("RC5", 0x00, {
        "POWER": 0x0C, "SOURCE": 0x38, "VOL_UP": 0x10, "VOL_DOWN": 0x11, "MUTE": 0x0D, "CH_UP": 0x20,
        "CH_DOWN": 0x21, "INFO": 0x0F, "SLEEP": 0x26, "TELETEXT": 0x3C, "RED": 0x37, "GREEN": 0x36,
        "YELLOW": 0x32, "BLUE": 0x34, **digits(0x01)}),
    # Bit 6 of a Panasonic command is part of what ".ir" files call the address, hence the 0x01… rows.
    # The Vestel factory builds sets for dozens of European and Turkish brands with this remote.
    "vestel": ("RC5", 0x01, {
        "POWER": 0x0C, "SOURCE": 0x38, "VOL_UP": 0x10, "VOL_DOWN": 0x11, "MUTE": 0x0D, "CH_UP": 0x20,
        "CH_DOWN": 0x21, "MENU": 0x30, "UP": 0x14, "DOWN": 0x13, "LEFT": 0x15, "RIGHT": 0x16, "OK": 0x35,
        "BACK": 0x0A, "INFO": 0x12, "RED": 0x37, "GREEN": 0x36, "YELLOW": 0x32, "BLUE": 0x34, **digits(0x01)}),
    "panasonic": ("Kaseikyo", 0x00200280, {
        **{k: v << 4 for k, v in {
            "POWER": 0x3D, "SOURCE": 0x05, "VOL_UP": 0x20, "VOL_DOWN": 0x21, "MUTE": 0x32, "CH_UP": 0x34,
            "CH_DOWN": 0x35, "INFO": 0x39, **digits(0x10, zero=0x19)}.items()},
        **{k: ("Kaseikyo", 0x01200280, v << 4) for k, v in {
            "UP": 0x0A, "DOWN": 0x0B, "LEFT": 0x0E, "RIGHT": 0x0F, "OK": 0x09, "MENU": 0x12,
            "RED": 0x30, "GREEN": 0x31, "YELLOW": 0x32, "BLUE": 0x33}.items()}}),
    "toshiba": ("NEC", 0x40, {
        "POWER": 0x12, "SOURCE": 0x0F, "VOL_UP": 0x1A, "VOL_DOWN": 0x1E, "MUTE": 0x10, "CH_UP": 0x1B,
        "CH_DOWN": 0x1F, "INFO": 0x1C, "RED": 0x48, "GREEN": 0x49, "YELLOW": 0x4A, "BLUE": 0x4B, **digits(0x01)}),
    "hisense": ("NECext", 0xBF00, {k: v | ((~v & 0xFF) << 8) for k, v in {
        "POWER": 0x0D, "VOL_UP": 0x44, "VOL_DOWN": 0x43, "MUTE": 0x0E, "CH_UP": 0x4A, "CH_DOWN": 0x4B,
        "UP": 0x16, "DOWN": 0x17, "LEFT": 0x19, "RIGHT": 0x18, "OK": 0x15, "BACK": 0x48,
        "MENU": 0x14, "SOURCE": 0x12}.items()}),
    "tcl_rca": ("RCA", 0x0F, {
        "POWER": 0x54, "VOL_UP": 0xF4, "VOL_DOWN": 0x74, "MUTE": 0xFC, "CH_UP": 0xB4, "CH_DOWN": 0x34,
        "SOURCE": 0xC5, "UP": 0x9A, "DOWN": 0x1A, "LEFT": 0x6A, "RIGHT": 0xEA, "OK": 0x2F, "BACK": 0xE4,
        "HOME": 0x10}),
    "roku_tv": ("NECext", 0xC7EA, {k: v | ((~v & 0xFF) << 8) for k, v in {
        "POWER": 0x17, "VOL_UP": 0x0F, "VOL_DOWN": 0x10, "MUTE": 0x20, "UP": 0x19, "DOWN": 0x33, "LEFT": 0x1E,
        "RIGHT": 0x2D, "OK": 0x2A, "BACK": 0x66, "HOME": 0x03, "PLAY_PAUSE": 0x4C, "REWIND": 0x34,
        "FORWARD": 0x55, "SETTINGS": 0x61}.items()}),
    "sanyo": ("NEC", 0x38, {
        "POWER": 0x12, "SOURCE": 0x13, "VOL_UP": 0x0E, "VOL_DOWN": 0x0F, "MUTE": 0x18, "CH_UP": 0x0A,
        "CH_DOWN": 0x0B, **digits(0x01)}),
    "hitachi": ("NEC", 0x50, {
        "POWER": 0x17, "VOL_UP": 0x12, "VOL_DOWN": 0x15, "MUTE": 0x0B}),
    "jvc": ("JVC", 0x03, {
        "POWER": 0x17, "VOL_UP": 0x1E, "VOL_DOWN": 0x1F, "MUTE": 0x1C, "CH_UP": 0x18, "CH_DOWN": 0x19,
        "SOURCE": 0x13, **digits(0x21, zero=0x20)}),
    "sharp": ("Sharp", 0x01, {
        "POWER": 0x16, "VOL_UP": 0x14, "VOL_DOWN": 0x15, "MUTE": 0x17, "CH_UP": 0x11, "CH_DOWN": 0x12,
        "SOURCE": 0x13, **digits(0x01, zero=0x0A)}),
}

_BOTH = ["vestel", "rc5"]
BRANDS = {
    "Samsung": ["samsung"], "LG": ["lg"], "GoldStar": ["lg"], "Vizio": ["lg"], "Sony": ["sony"],
    "Philips": ["philips_rc6", "rc5", "roku_tv"], "Magnavox": ["philips_rc6", "rc5"], "Panasonic": ["panasonic", "vestel"],
    "Toshiba": ["toshiba", "vestel", "hisense"], "Hisense": ["hisense", "lg", "roku_tv"], "TCL": ["tcl_rca", "roku_tv"],
    "Thomson": ["tcl_rca", "vestel"], "RCA": ["tcl_rca", "roku_tv"], "Roku TV": ["roku_tv"], "Onn": ["roku_tv"],
    "Sanyo": ["sanyo", "roku_tv", "vestel"], "Hitachi": ["hitachi", "vestel", "roku_tv"],
    "JVC": ["jvc", "vestel", "roku_tv"], "Sharp": ["sharp", "lg", "vestel", "roku_tv"], "Haier": ["lg"],
    "Grundig": ["rc5", "vestel"], "Beko": ["rc5", "vestel"], "Arçelik": ["rc5", "vestel"], "Loewe": ["rc5"],
    **{b: _BOTH for b in ("Vestel", "Finlux", "Telefunken", "Regal", "SEG", "Medion", "Bush", "Techwood", "Digihome",
                          "Technika", "Gogen", "Continental Edison", "EdenWood", "Orion")},
}

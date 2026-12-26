#!/usr/bin/env python3
"""Builds app/src/main/assets/irdb from openly licensed collections of infrared codes.

    git clone --filter=blob:none https://github.com/Lucaslhm/Flipper-IRDB
    git clone --depth 1 https://github.com/smartHomeHub/SmartIR
    git clone --depth 1 https://github.com/bengtmartensson/GirrLib
    python3 tools/build_irdb.py --flipper Flipper-IRDB --smartir SmartIR --girr GirrLib

Only the files of Flipper-IRDB that were added after its CC0 licence came into force are used
(see LICENSES.md). Output: `index.json` (types, brands, models) and `data.bin` (one deflated JSON per model).
"""
import argparse, base64, collections, glob, json, os, re, subprocess, sys, zlib
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import tv_codes

ROOT = os.path.dirname(HERE)
FLIPPER_CC0_SINCE = "2319685f2cbf0cd3f809609622cade14d24fb819"
MAX_US = 1_900_000  # Android refuses bursts of two seconds and more

KEYNAMES = {}
for line in open(os.path.join(ROOT, "core/src/commonMain/kotlin/urc/core/KeyNames.kt"), encoding="utf8"):
    m = re.fullmatch(r"([A-Z0-9_]+): (.+)", line.rstrip("\n"))
    if m: KEYNAMES[m[1]] = m[2].split(" | ")


def clean(name):
    s = name.lower().replace("+", " up ").replace("▲", " up ").replace("▼", " down ")
    s = re.sub(r"-\s*$", " down ", s)
    s = re.sub(r"[^a-z0-9]", "", s)
    return s[3:] if len(s) > 3 and s.startswith("cmd") else s


BY_NAME = {}
for _k, _names in KEYNAMES.items():
    for _n in _names:
        BY_NAME.setdefault(clean(_n), _k)


def key_of(name):
    return BY_NAME.get(clean(name))


# ---------------------------------------------------------------- signals

PROTOCOLS = {p.lower(): p for p in (
    "NEC NECext NEC42 NEC42ext Samsung32 RC5 RC5X RC6 SIRC SIRC15 SIRC20 RCA Pioneer Kaseikyo").split()}


def parsed(protocol, address, command):
    return f"{protocol}:{address:X}:{command:X}"


def raw(freq, values):
    out, total = [], 0
    for v in values:
        v = abs(int(round(float(v))))
        if v == 0:
            continue
        total += v
        if total > MAX_US:
            break
        out.append(v)
    if len(out) < 6 or not 20_000 <= freq <= 60_000:
        return None
    # A trailing pause longer than 100 ms only wastes time.
    if len(out) % 2 == 0:
        out[-1] = min(out[-1], 100_000)
    return f"R{freq}:" + ",".join(map(str, out))


def broadlink(b):
    if len(b) < 6 or b[0] != 0x26:  # 0xb2/0xd7 are radio codes, a phone cannot send those
        return None
    end, i, out = min(len(b), 4 + b[2] + 256 * b[3]), 4, []
    while i < end:
        v = b[i]; i += 1
        if v == 0:
            if i + 1 >= end:
                break
            v = b[i] * 256 + b[i + 1]; i += 2
        out.append(round(v * 8192 / 269))
    return out


def pronto(text):
    w = [int(x, 16) for x in text.split()]
    if len(w) < 6 or w[0] != 0 or w[1] == 0:
        return None
    unit = w[1] * 0.241246
    once, rep = w[2] * 2, w[3] * 2
    body = w[4:4 + once] + (w[4 + once:4 + once + rep] if not once else [])
    return round(1_000_000 / unit), [max(1, round(x * unit)) for x in body]


# ---------------------------------------------------------------- Flipper ".ir"

def read_ir(text):
    out, b = [], {}

    def flush():
        try:
            if b.get("type") == "parsed":
                p = PROTOCOLS.get(b["protocol"].strip().lower())
                le = lambda s: sum(int(x, 16) << (8 * i) for i, x in enumerate(s.split()))
                if p:
                    out.append((b["name"], parsed(p, le(b["address"]), le(b["command"]))))
            elif b.get("type") == "raw":
                code = raw(int(b.get("frequency", 38000)), b["data"].split())
                if code:
                    out.append((b["name"], code))
        except (KeyError, ValueError):
            pass

    for line in text.splitlines():
        if line.startswith("#") or ":" not in line:
            continue
        k, v = line.split(":", 1)
        k, v = k.strip().lower(), v.strip()
        if k == "name":
            flush(); b = {}
        b[k] = v
    flush()
    return out


FLIPPER_TYPES = {
    "TVs": "tv", "Projectors": "projector", "Audio_and_Video_Receivers": "audio", "SoundBars": "audio",
    "Speakers": "audio", "CD_Players": "audio", "MiniDisc": "audio", "Head_Units": "audio", "Car_Multimedia": "audio",
    "Blu-Ray": "disc", "DVD_Players": "disc", "VCR": "disc", "Laserdisc": "disc", "Cable_Boxes": "box",
    "DVB-T": "box", "TV_Tuner": "box", "Streaming_Devices": "box", "Multimedia": "box", "Consoles": "box",
    "Computers": "box", "Fans": "fan", "ACs": "fan", "Air_Purifiers": "fan", "Humidifiers": "fan", "Heaters": "heater",
    "Fireplaces": "heater", "LED_Lighting": "light", "Monitors": "projector", "Touchscreen_Displays": "projector",
    "Digital_Signs": "projector", "Whiteboards": "projector", "Vacuum_Cleaners": "other", "Cameras": "other",
    "Picture_Frames": "other", "Converters": "other", "KVMs": "other", "Clocks": "other", "Miscellaneous": "other",
    "CCTV": "other", "Videoconferencing": "other", "Toys": "other",
}


def flipper(root):
    git = lambda *a: subprocess.check_output(["git", "-C", root, *a], text=True, encoding="utf8")
    old = {l.split()[2] for l in git("ls-tree", "-r", FLIPPER_CC0_SINCE).splitlines()}
    old_paths = {l.split("\t", 1)[1] for l in git("-c", "core.quotepath=off", "ls-tree", "-r", FLIPPER_CC0_SINCE).splitlines()}
    for l in git("-c", "core.quotepath=off", "ls-tree", "-r", "HEAD").splitlines():
        meta, path = l.split("\t", 1)
        if not path.endswith(".ir") or path.startswith("_") or meta.split()[2] in old or path in old_paths:
            continue
        parts = path.split("/")
        kind = FLIPPER_TYPES.get(parts[0])
        if not kind:
            continue
        stem = parts[-1][:-3].replace("_", " ").strip()
        brand = parts[1].replace("_", " ") if len(parts) > 2 else stem.split()[0]
        model = re.sub("^" + re.escape(brand) + r"[\s-]*", "", stem, flags=re.I).strip() or stem
        yield kind, brand, model, read_ir(open(os.path.join(root, path), encoding="utf8", errors="replace").read())


# ---------------------------------------------------------------- Girr

GIRR = "{http://www.harctoolbox.org/Girr}"
GIRR_SKIP = ("homebrew", "aircon", "all_sony", "keyboard", "Disney", "Generic", "mce", "Gemini")
GIRR_TYPES = [("audio", "audio cd av receiver soundbar speaker preamp tuner amplifier tape mini"), ("tv", "tv"),
              ("projector", "projector"), ("disc", "dvd blu bluray bd vcr ld laserdisc"),
              ("box", "sat dbox stb media hdd player pvr dvb cable apple roku")]


def girr_code(protocol, p, ccf):
    d, s, f = p.get("D"), p.get("S"), p.get("F")
    q = protocol.lower()
    if d is not None and f is not None:
        if q in ("nec", "nec1", "nec2"):
            if s is None or s == 255 - d:
                return parsed("NEC", d, f)
            return parsed("NECext", d | s << 8, f | (255 - f) << 8)
        if q.startswith("nec1-f16"):
            return parsed("NECext", d | (s if s is not None else 255 - d) << 8, f)
        if q == "sony12": return parsed("SIRC", d, f)
        if q == "sony15": return parsed("SIRC15", d, f)
        if q == "sony20" and s is not None: return parsed("SIRC20", d | s << 5, f)
        if q == "rc5": return parsed("RC5", d, f)
        if q == "rc6": return parsed("RC6", d, f)
        if q == "denon": return parsed("Denon", d, f)
        if q == "sharp": return parsed("Sharp", d, f)
        if q == "panasonic" and s is not None:
            # M=2,N=32: device and subdevice are the genre bits of the Kaseikyo frame
            return None if ccf is None else raw(*pronto(ccf)) if pronto(ccf) else None
    if ccf:
        r = pronto(ccf)
        return raw(*r) if r else None
    return None


def girr(root):
    for path in sorted(glob.glob(os.path.join(root, "Girr", "**", "*.girr"), recursive=True)):
        if any(x.lower() in path.lower() for x in GIRR_SKIP):
            continue
        for remote in ET.parse(path).getroot().iter(GIRR + "remote"):
            brand = remote.get("manufacturer") or os.path.basename(os.path.dirname(path)).replace("_", " ")
            stem = os.path.basename(path)[:-5].replace("_", " ")
            model = remote.get("model") or remote.get("displayName") or stem
            words = " ".join(filter(None, (remote.get("deviceClass"), stem, remote.get("displayName")))).lower()
            kind = next((t for t, ws in GIRR_TYPES if any(re.search(r"\b" + w, words) for w in ws.split())), "other")
            buttons = []
            for cs in remote.iter(GIRR + "commandSet"):
                base, proto = {}, None
                for par in cs.findall(GIRR + "parameters"):
                    proto = par.get("protocol")
                    base = {x.get("name"): int(x.get("value"), 0) for x in par.findall(GIRR + "parameter")}
                for c in cs.findall(GIRR + "command"):
                    p, pr = dict(base), proto
                    for par in c.findall(GIRR + "parameters"):
                        pr = par.get("protocol") or pr
                        p.update({x.get("name"): int(x.get("value"), 0) for x in par.findall(GIRR + "parameter")})
                    if c.get("F"):
                        p["F"] = int(c.get("F"), 0)
                    ccf = c.findtext(GIRR + "ccf")
                    code = girr_code(pr or "", p, ccf)
                    if code:
                        buttons.append((c.get("displayName") or c.get("name"), code))
            yield kind, brand, model, buttons


# ---------------------------------------------------------------- SmartIR

def smartir_signal(value, enc):
    """List of (freq, times) — SmartIR sometimes needs several bursts for one action."""
    if isinstance(value, list):
        out = [x for v in value for x in smartir_signal(v, enc)]
        return out
    if not isinstance(value, str) or len(value) < 8:
        return []
    try:
        if enc == "Base64":
            t = broadlink(base64.b64decode(value + "=" * (-len(value) % 4)))
            return [(38_000, t)] if t else []
        if enc == "Pronto":
            r = pronto(value)
            return [r] if r else []
        if enc == "Raw":
            t = [abs(int(x)) for x in re.findall(r"-?\d+", value)] if re.match(r"^[\[\d\s,\-\]]+$", value) else None
            return [(38_000, t)] if t else []
    except ValueError:
        pass
    return []


def one_burst(value, enc):
    s = smartir_signal(value, enc)
    if not s:
        return None
    f, t = s[0][0], list(s[0][1])
    for _, more in s[1:]:
        if len(t) % 2:
            t.append(100_000)
        t += more
    if sum(t) > MAX_US:  # too many repeats inside one capture: keep the first ones
        total, keep = 0, []
        for v in t:
            total += v
            if total > MAX_US:
                break
            keep.append(v)
        t = keep
    return (f, t) if len(t) >= 6 else None


SMART_KEYS = {"off": "POWER_OFF", "on": "POWER_ON", "previousChannel": "CH_DOWN", "nextChannel": "CH_UP",
              "volumeDown": "VOL_DOWN", "volumeUp": "VOL_UP", "mute": "MUTE", "brighten": "BRIGHT_UP",
              "dim": "BRIGHT_DOWN"}
SMART_NAMES = {"night": "Night light", "colder": "Colder light", "warmer": "Warmer light"}


def smartir_simple(root):
    for sub, kind in (("media_player", "tv"), ("fan", "fan"), ("light", "light")):
        for path in sorted(glob.glob(os.path.join(root, "codes", sub, "*.json"))):
            d = json.load(open(path, encoding="utf8"))
            enc, buttons = d["commandsEncoding"], []

            def walk(o, name):
                if isinstance(o, dict):
                    for k, v in o.items():
                        walk(v, (name + [k]) if k not in ("sources", "default", "forward") else name)
                else:
                    r = one_burst(o, enc)
                    code = raw(*r) if r else None
                    if code:
                        n = " ".join(name)
                        buttons.append((SMART_KEYS.get(n) or SMART_NAMES.get(n) or n, code))
            walk(d["commands"], [])
            if len(buttons) < 2:
                continue
            on, off = (next((c for n, c in buttons if n == k), None) for k in ("POWER_ON", "POWER_OFF"))
            if on and off and same(on, off):
                buttons = [("POWER", on)] + [b for b in buttons if b[0] not in ("POWER_ON", "POWER_OFF")]
            models = [m for m in d["supportedModels"] if m]
            text = (d["manufacturer"] + " " + " ".join(models)).lower()
            k = kind
            if sub == "media_player" and re.search(r"jbl|jvc|yamaha|cambridge|denon|onkyo|edifier|logitech|kanto|rme|"
                                                   r"soundbar|pioneer|rx-v|receiver|audio", text):
                k = "audio"
            elif re.search(r"optoma|epson|projector", text):
                k = "projector"
            elif re.search(r"zte|sky|pace|turbox|dialog", text):
                k = "box"
            yield k, d["manufacturer"], ", ".join(models), buttons


def is_raw(code):
    return re.match(r"R\d", code) is not None


def times(code):
    return [int(x) for x in code.split(":", 1)[1].split(",")]


def same(a, b):
    """Two captures of one signal: equal length and every time within 25 %."""
    if not (is_raw(a) and is_raw(b)):
        return a == b
    x, y = times(a), times(b)
    n = min(len(x), len(y), 60)
    return abs(len(x) - len(y)) <= 2 and all(abs(p - q) <= 0.25 * max(p, q) + 60 for p, q in zip(x[:n], y[:n]))


FAN = {"mid": "medium", "med": "medium", "middle": "medium", "min": "low", "silence": "quiet", "silent": "quiet",
       "l2": "level2", "l4": "level4", "super high": "highest", "superhigh": "highest", "top": "highest",
       "mediumhigh": "medium high", "mediumlow": "medium low", "lowmedium": "medium low", "hi_power": "powerful",
       "hi-power": "powerful", "": "auto", "maximum": "max"}
MODES = {"cold": "cool"}
SYMBOLS = "0123456789abcdefghijklmnopqrstuvwxyz"


def quantize(frames):
    """Groups the slightly different times of many captures into one common time per symbol."""
    count = collections.Counter(v for f in frames for v in f)
    groups, cur = [], []
    for v in sorted(count):
        if cur and v > cur[-1] * 1.13 + 25:
            groups.append(cur); cur = []
        cur.append(v)
    groups.append(cur)
    if len(groups) > len(SYMBOLS) or any(g[-1] > g[0] * 2.4 and g[0] > 150 for g in groups):
        return None
    table, where = [], {}
    for i, g in enumerate(groups):
        n = sum(count[v] for v in g)
        mean = round(sum(v * count[v] for v in g) / n)
        if any(abs(v - mean) > 0.25 * mean + 90 for v in g):
            return None  # jitter too wild to average safely
        table.append(mean)
        where.update({v: SYMBOLS[i] for v in g})
    return table, where


def smartir_climate(root, report):
    for path in sorted(glob.glob(os.path.join(root, "codes", "climate", "*.json"))):
        d = json.load(open(path, encoding="utf8"))
        enc, cells, cmds = d["commandsEncoding"], [], d["commands"]
        off = one_burst(cmds.get("off"), enc)
        on = one_burst(cmds.get("on"), enc)

        def leaf(mode, fan, swing, temp, v):
            r = one_burst(v, enc)
            if r:
                cells.append(((mode, fan, swing, temp), r))

        for mode in d["operationModes"]:
            byfan = cmds.get(mode)
            m = MODES.get(mode.lower(), mode.lower())
            if m == "off" or byfan is None:
                continue
            if isinstance(byfan, str):
                leaf(m, "", "", "", byfan); continue
            for fan, x in byfan.items():
                fn = FAN.get(fan.strip().lower(), fan.strip().lower())
                if not isinstance(x, dict):
                    leaf(m, fn, "", "", x); continue
                for k2, y in x.items():
                    if isinstance(y, dict):
                        for t, v in y.items():
                            leaf(m, fn, k2.strip().lower(), t, v)
                    elif re.match(r"^\d+(\.\d+)?$", k2):
                        leaf(m, fn, "", k2, y)
                    else:
                        leaf(m, fn, k2.strip().lower(), "", y)
        if len(cells) < 4 or off is None:
            report.append(f"{os.path.basename(path)}: skipped ({enc}, {len(cells)} states, off={'yes' if off else 'no'})")
            continue
        frames = [r[1] for _, r in cells] + [off[1]] + ([on[1]] if on else [])
        q = quantize(frames)
        if q:
            table, where = q
            pack = lambda t: "".join(where[v] for v in t)
        else:
            table, pack = [], lambda t: ",".join(map(str, t))
        # Equal states (fan speed has no effect in "dry" etc.) share one string.
        pool, order = {}, []
        def ref(t):
            s = pack(t)
            if s not in pool:
                pool[s] = len(order); order.append(s)
            return pool[s]
        states = {"|".join(k): ref(r[1]) for k, r in cells}
        entry = {"f": cells[0][1][0], "t": table, "s": order, "c": states, "off": ref(off[1])}
        if on:
            entry["on"] = ref(on[1])
        yield d["manufacturer"], ", ".join(m for m in d["supportedModels"] if m), entry, len(states)


# ---------------------------------------------------------------- output

BRAND_FIX = {"dalkin": "Daikin", "mitsubishi heavy industries": "Mitsubishi Heavy", "ggeneral electric": "General Electric",
             "hyndai": "Hyundai", "grunding": "Grundig", "fosi_audio": "Fosi Audio", "fossi audio": "Fosi Audio",
             "mitsubishi electric starmex": "Mitsubishi Electric", "sharp": "Sharp", "fujitsu": "Fujitsu",
             "optoma": "Optoma", "brandunknown": "Unknown", "unknown-brand": "Unknown", "continentaledison": "Continental Edison", "dvd players": "Unknown", "asus": "Asus", "kanto yu": "Kanto", "montgomeryward": "Montgomery Ward", "polkaudio": "Polk Audio", "-": "Unknown", "iris_ohyama": "Iris Ohyama", "iris ohyama": "Iris Ohyama"}


def brand_name(b):
    b = re.sub(r"\s+", " ", b.replace("_", " ")).strip()
    b = re.sub(r"\s*\(.*\)$", "", b)
    return BRAND_FIX.get(b.lower(), b)


def remote_entry(buttons):
    keys, extra, seen = {}, [], set()
    for name, code in buttons:
        k = name if name in KEYNAMES else key_of(name)
        if k and k not in keys:
            keys[k] = code
        elif k and keys[k] == code:
            continue
        elif (name, code) not in seen:
            seen.add((name, code)); extra.append([name.replace("_", " ").strip(), code])
    return {"k": keys, "x": extra}


def main():
    ap = argparse.ArgumentParser()
    for a in ("flipper", "smartir", "girr"):
        ap.add_argument("--" + a, required=True)
    ap.add_argument("--out", default=os.path.join(ROOT, "app/src/main/assets/irdb"))
    args = ap.parse_args()
    report, items = [], []  # items: (kind, brand, model, entry)

    for brand, fams in tv_codes.BRANDS.items():
        for n, fam in enumerate(fams, 1):
            proto, addr, table = tv_codes.FAMILIES[fam]
            keys = {}
            for k, v in table.items():
                keys[k] = parsed(proto, addr, v) if isinstance(v, int) else parsed(*v)
            items.append(("tv", brand, f"TV {n}", {"k": keys, "x": []}))
    counts = collections.Counter(own=len(items))
    for name, src in (("smartir", smartir_simple(args.smartir)), ("flipper", flipper(args.flipper)), ("girr", girr(args.girr))):
        for kind, brand, model, buttons in src:
            e = remote_entry(buttons)
            if len(e["k"]) + len(e["x"]) == 0:
                report.append(f"{name}: {brand} {model}: no usable codes"); continue
            items.append((kind, brand_name(brand), model, e)); counts[name] += 1
    for brand, model, e, n in smartir_climate(args.smartir, report):
        items.append(("ac", brand_name(brand), model, e)); counts["smartir-ac"] += 1; counts["ac-states"] += n

    # One spelling per brand, and no exact duplicates.
    spelling = {}
    for _, b, _, _ in items:
        spelling.setdefault(b.lower(), b)
    os.makedirs(args.out, exist_ok=True)
    index, blob, known = collections.defaultdict(lambda: collections.defaultdict(list)), bytearray(), set()
    for kind, brand, model, e in items:
        text = json.dumps(e, ensure_ascii=False, separators=(",", ":"), sort_keys=False)
        brand = spelling[brand.lower()]
        if (kind, brand, text) in known:
            continue
        known.add((kind, brand, text))
        z = zlib.compress(text.encode("utf8"), 9)
        model = model.strip(" -_") or "Model"
        index[kind][brand].append([model[:90], len(blob), len(z)])
        blob += z
    out = {k: {b: v for b, v in sorted(bs.items(), key=lambda x: x[0].lower())} for k, bs in sorted(index.items())}
    json.dump(out, open(os.path.join(args.out, "index.json"), "w", encoding="utf8"), ensure_ascii=False, separators=(",", ":"))
    open(os.path.join(args.out, "data.bin"), "wb").write(blob)
    print(dict(counts))
    for k, bs in out.items():
        print(f"{k}: {len(bs)} brands, {sum(map(len, bs.values()))} models")
    print(f"data.bin {len(blob) / 1e6:.2f} MB")
    print("\n".join(report))


if __name__ == "__main__":
    main()

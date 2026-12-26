package urc.core.ir

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import urc.core.Key
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/** Reads a slice of data.bin. On Android this is an asset, in tests a plain file. */
fun interface ByteSource {
    fun read(offset: Int, length: Int): ByteArray
}

data class IrModel(val kind: String, val brand: String, val name: String, val offset: Int, val length: Int) {
    val id get() = "$kind/$brand/$name"
}

/** The database made by tools/build_irdb.py. */
class IrDb(indexJson: String, private val data: ByteSource) {
    private val index: Map<String, Map<String, List<IrModel>>> =
        Json.parseToJsonElement(indexJson).jsonObject.mapValues { (kind, brands) ->
            brands.jsonObject.mapValues { (brand, models) ->
                models.jsonArray.map {
                    val m = it.jsonArray
                    IrModel(kind, brand, m[0].jsonPrimitive.content, m[1].jsonPrimitive.int, m[2].jsonPrimitive.int)
                }
            }
        }

    val kinds get() = index.keys
    fun brands(kind: String): List<String> = index[kind]?.keys?.toList().orEmpty()
    fun models(kind: String, brand: String): List<IrModel> = index[kind]?.get(brand).orEmpty()
    fun all(kind: String): List<IrModel> = index[kind]?.values?.flatten().orEmpty()

    fun remote(m: IrModel): IrRemote {
        val o = load(m)
        val keys = LinkedHashMap<Key, IrCode>()
        o["k"]!!.jsonObject.forEach { (k, v) -> keys[Key.valueOf(k)] = IrCode(v.jsonPrimitive.content) }
        val extras = o["x"]!!.jsonArray.map { it.jsonArray }.map { it[0].jsonPrimitive.content to IrCode(it[1].jsonPrimitive.content) }
        return IrRemote(keys, extras)
    }

    fun climate(m: IrModel): AcCodes = AcCodes(load(m))

    /** The stored text of one model, so a saved device keeps working when a later version reorders the database. */
    fun text(m: IrModel): String = load(m).toString()

    /** The candidates worth trying, one per distinct power code, in database order. */
    fun candidates(kind: String, brand: String?): List<IrModel> {
        val list = if (brand != null) models(kind, brand) else all(kind)
        if (kind == "ac") return list
        val seen = HashSet<String>()
        return list.filter { m ->
            val r = remote(m)
            // Same power code but another set of buttons is still a different remote for a known brand.
            val probe = r.probe() ?: return@filter brand != null
            seen.add(if (brand != null) probe.second.text + r.keys.values.joinToString { it.text } else probe.second.text)
        }
    }

    private fun load(m: IrModel): JsonObject {
        val inf = Inflater()
        inf.setInput(data.read(m.offset, m.length))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && inf.needsInput()) break
            out.write(buf, 0, n)
        }
        inf.end()
        return Json.parseToJsonElement(out.toString("UTF-8")).jsonObject
    }
}

/** The button used to find out whether a device reacts. */
fun IrRemote.probe(): Pair<String, IrCode>? {
    for (k in listOf(Key.POWER, Key.POWER_OFF, Key.MUTE, Key.VOL_UP, Key.POWER_ON, Key.LIGHT, Key.PLAY, Key.OK))
        keys[k]?.let { return k.name to it }
    return keys.entries.firstOrNull()?.let { it.key.name to it.value } ?: extras.firstOrNull()
}

/** What an air conditioner should do. Its remote always sends the whole state, not single key presses. */
data class AcState(val mode: String, val fan: String, val swing: String, val temp: String)

class AcCodes(o: JsonObject) {
    constructor(text: String) : this(Json.parseToJsonElement(text).jsonObject)

    private val frequency = o["f"]!!.jsonPrimitive.int
    private val table = o["t"]!!.jsonArray.map { it.jsonPrimitive.int }
    private val signals = o["s"]!!.jsonArray.map { it.jsonPrimitive.content }
    private val cells: Map<AcState, Int> = o["c"]!!.jsonObject.entries.associate { (k, v) ->
        val (m, f, s, t) = k.split('|')
        AcState(m, f, s, t) to v.jsonPrimitive.int
    }
    val off: IrSignal = signal(o["off"]!!.jsonPrimitive.int)
    /** Few models need a separate "on" burst before the state. */
    val on: IrSignal? = o["on"]?.let { signal(it.jsonPrimitive.int) }

    val states get() = cells.keys
    val modes: List<String> = cells.keys.map { it.mode }.distinct()
    fun fans(mode: String): List<String> = cells.keys.filter { it.mode == mode }.map { it.fan }.distinct()
    fun swings(mode: String, fan: String): List<String> =
        cells.keys.filter { it.mode == mode && it.fan == fan }.map { it.swing }.distinct()
    fun temps(mode: String, fan: String, swing: String): List<String> =
        cells.keys.filter { it.mode == mode && it.fan == fan && it.swing == swing }.map { it.temp }.distinct()
            .sortedBy { it.toDoubleOrNull() ?: 0.0 }

    /** Closest state this model really has: keeps the mode, then fan, swing and the nearest temperature. */
    fun nearest(want: AcState): AcState {
        val mode = want.mode.takeIf { it in modes } ?: modes.firstOrNull { it == "cool" } ?: modes.first()
        val fans = fans(mode)
        val fan = want.fan.takeIf { it in fans } ?: fans.firstOrNull { it == "auto" } ?: fans.first()
        val swings = swings(mode, fan)
        val swing = want.swing.takeIf { it in swings } ?: swings.first()
        val temps = temps(mode, fan, swing)
        val t = want.temp.toDoubleOrNull() ?: 24.0
        val temp = temps.minByOrNull { Math.abs((it.toDoubleOrNull() ?: t) - t) }!!
        return AcState(mode, fan, swing, temp)
    }

    fun signal(state: AcState): IrSignal? = cells[state]?.let { signal(it) }

    private fun signal(i: Int): IrSignal {
        val s = signals[i]
        val times = if (table.isEmpty()) s.split(',').map { it.toInt() } else s.map { table[Character.digit(it, 36)] }
        return IrSignal.raw(frequency, times)
    }
}

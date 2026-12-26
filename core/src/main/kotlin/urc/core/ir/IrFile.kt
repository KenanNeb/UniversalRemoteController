package urc.core.ir

import urc.core.Key

/** A remote made of single-button codes: known keys plus extra buttons under their original names. */
data class IrRemote(val keys: Map<Key, IrCode>, val extras: List<Pair<String, IrCode>>) {
    val size get() = keys.size + extras.size
}

/** Reader for ".ir" files of the Flipper Zero format, so people can import remotes they find or record. */
object IrFile {
    fun parse(text: String): IrRemote {
        val keys = LinkedHashMap<Key, IrCode>()
        val extras = ArrayList<Pair<String, IrCode>>()
        val seen = HashSet<String>()
        fun flush(b: Map<String, String>) {
            val name = b["name"]?.trim().orEmpty()
            val code = code(b) ?: return
            if (name.isEmpty()) return
            val key = Key.fromName(name)
            if (key != null && key !in keys) keys[key] = code
            else if (seen.add(name + code.text)) extras += name.replace('_', ' ') to code
        }
        var block = HashMap<String, String>()
        for (line in text.lineSequence()) {
            val i = line.indexOf(':')
            if (line.startsWith("#") || i < 0) continue
            val k = line.substring(0, i).trim().lowercase()
            if (k == "name") { flush(block); block = HashMap() }
            block[k] = line.substring(i + 1).trim()
        }
        flush(block)
        return IrRemote(keys, extras)
    }

    private fun code(b: Map<String, String>): IrCode? = runCatching {
        when (b["type"]?.lowercase()) {
            "parsed" -> {
                val p = b.getValue("protocol")
                val name = IrProtocol.names.firstOrNull { it.equals(p, true) } ?: return null
                IrCode("$name:${hex(b.getValue("address"))}:${hex(b.getValue("command"))}")
            }
            "raw" -> {
                val f = b["frequency"]?.toIntOrNull()?.takeIf { it in 20_000..60_000 } ?: 38_000
                val d = b.getValue("data").trim().split(Regex("\\s+")).map { it.toInt() }.filter { it > 0 }
                if (d.size < 4) null else IrCode("R$f:" + limit(d).joinToString(","))
            }
            else -> null
        }
    }.getOrNull()

    /** Android refuses bursts longer than two seconds. */
    private fun limit(d: List<Int>): List<Int> {
        var sum = 0L
        val out = d.takeWhile { sum += it; sum < 1_900_000 }
        return if (out.size == d.size) d else out
    }

    /** "04 00 00 00" is a little-endian number. */
    private fun hex(v: String): String =
        v.trim().split(Regex("\\s+")).foldRight(0L) { b, acc -> (acc shl 8) or b.toLong(16) }.toString(16).uppercase()
}

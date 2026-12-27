@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package urc.ios

import kotlinx.cinterop.*
import platform.Foundation.*
import platform.darwin.*
import platform.posix.AF_INET
import platform.posix.sockaddr_in
import urc.core.ir.IrDb
import urc.core.sys.*

object AppleFiles {
    private val folder: String by lazy {
        val d = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
        NSFileManager.defaultManager.createDirectoryAtPath(d, true, null, null); d
    }
    fun read(name: String): String? = NSData.dataWithContentsOfFile("$folder/$name")?.toBytes()?.decodeToString()
    fun write(name: String, text: String?) {
        if (text == null) NSFileManager.defaultManager.removeItemAtPath("$folder/$name", null)
        else text.encodeToByteArray().data().writeToFile("$folder/$name", true)
    }

    fun db(): IrDb {
        val at = NSBundle.mainBundle.resourcePath + "/irdb"
        // Read piece by piece from disk, as on Android.
        val all = NSData.dataWithContentsOfFile("$at/data.bin", NSDataReadingMappedIfSafe, null) ?: throw IOException("no database", null)
        return IrDb(NSData.dataWithContentsOfFile("$at/index.json")!!.toBytes().decodeToString()) { offset, length ->
            all.subdataWithRange(NSMakeRange(offset.convert(), length.convert())).toBytes()
        }
    }

    /** The Wi-Fi address. On an iPhone Wi-Fi is always "en0". */
    fun network(): Pair<String, Int>? = memScoped {
        val list = allocPointerTo<ifaddrs>()
        if (getifaddrs(list.ptr) != 0) return null
        try {
            var p = list.value
            while (p != null) {
                val i = p.pointed
                if (i.ifa_name?.toKString() == "en0" && i.ifa_addr?.pointed?.sa_family?.toInt() == AF_INET && i.ifa_netmask != null) {
                    fun number(a: CPointer<*>) = a.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr
                    val a = number(i.ifa_addr!!)
                    return listOf(a and 255u, (a shr 8) and 255u, (a shr 16) and 255u, a shr 24).joinToString(".") to number(i.ifa_netmask!!).countOneBits()
                }
                p = i.ifa_next
            }
            null
        } finally { freeifaddrs(list.value) }
    }
}

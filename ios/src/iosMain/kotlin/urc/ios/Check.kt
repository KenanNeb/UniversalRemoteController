package urc.ios

import kotlinx.coroutines.*
import platform.Foundation.NSProcessInfo
import urc.app.ui.*
import urc.core.ir.*
import urc.core.net.*
import urc.core.sys.*

/** Runs inside the app in the simulator on GitHub; each line of its answer is read there. */
internal object Check {
    private fun env(n: String) = NSProcessInfo.processInfo.environment[n] as? String

    fun run(what: String, app: AppState, phone: ApplePhone) {
        if (what == "core") { Sys.thread("check") { core(phone) }; return }
        MainScope().launch {
            delay(800)
            when (what) {
                "add" -> app.open(Screen.Add)
                "vehicles" -> app.open(Screen.Vehicles)
                "helicopter" -> app.addVehicle(Toy.SYMA_A, "Syma", "")
                "brands" -> app.open(Screen.IrBrand("tv"))
                "try" -> app.open(Screen.IrTry("tv", "Arçelik"))
                "settings" -> app.open(Screen.Settings)
            }
        }
    }

    private fun core(phone: ApplePhone) {
        fun test(name: String, block: () -> String) = println("CHECK $name: " + runCatching(block).fold({ "ok $it" }, { "FAILED $it" }))
        test("database") {
            val db = phone.db; val m = db.models("tv", db.brands("tv").first()).first()
            "${db.kinds}, first remote ${m.brand}: ${db.remote(m).probe()?.first}"
        }
        test("files") {
            phone.write("check", "abc"); check(phone.read("check") == "abc")
            phone.write("check", null); check(phone.read("check") == null); ""
        }
        test("network") { "${phone.network()}" }
        test("tls") {
            // The server asks for a certificate, as Google TV does, and answers each line backwards.
            Sys.connect("127.0.0.1", env("URC_PORT")!!.toInt(), 8000, Tls(Identity.create()) { it.size > 100 }).use { w ->
                w.write("hello\n".encodeToByteArray())
                "certificate of ${w.certificate?.size} bytes, answer " + w.line()
            }
        }
        test("tls with another certificate") {
            val e = runCatching { Sys.connect("127.0.0.1", env("URC_PORT")!!.toInt(), 8000, Tls { false }) }.exceptionOrNull()
            check(e is NotAccepted) { "$e" }; "refused"
        }
        test("sound") { phone.sound.send(IrSignal(38_000, intArrayOf(9000, 4500, 560, 560, 560, 1690, 560, 40_000))); "" }
        println("CHECK end")
    }
}

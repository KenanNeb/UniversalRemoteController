@file:OptIn(ExperimentalForeignApi::class)

package urc.ios

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.*
import platform.Foundation.NSBundle
import urc.core.ir.IrSignal
import urc.core.net.*
import urc.core.sys.*

/** Adapters that are only a sound plug with light diodes: the signal is played as sound. */
class AppleSound : IrSender {
    override fun send(s: IrSignal) {
        val x = IrSound.samples(s)
        val w = Bytes()
        w.write("RIFF".encodeToByteArray()).le(36 + x.size * 2, 4).write("WAVEfmt ".encodeToByteArray()).le(16, 4).le(1, 2).le(2, 2)
            .le(48_000, 4).le(48_000 * 4, 4).le(4, 2).le(16, 2).write("data".encodeToByteArray()).le(x.size * 2, 4)
        for (v in x) w.le(v.toInt(), 2)
        val a = AVAudioSession.sharedInstance()
        a.setCategory(AVAudioSessionCategoryPlayback, null); a.setActive(true, null)
        val p = AVAudioPlayer(w.done().data(), null)
        if (!p.play()) throw RemoteException(Problem.UNREACHABLE, "sound")
        val end = Sys.now() + x.size / 96 + 500
        while (p.playing && Sys.now() < end) Sys.sleep(5)
    }
}

@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package urc.ios

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.Foundation.*
import platform.UIKit.*
import urc.app.ui.*

fun main(args: Array<String>) {
    memScoped {
        val all = listOf("UniversalPult") + args
        val argv = allocArrayOf(all.map { it.cstr.ptr } + null)
        autoreleasepool { UIApplicationMain(all.size, argv, null, NSStringFromClass(AppDelegate)) }
    }
}

class AppDelegate @OverrideInit constructor() : UIResponder(), UIApplicationDelegateProtocol {
    companion object : UIResponderMeta(), UIApplicationDelegateProtocolMeta

    private var _window: UIWindow? = null
    override fun window() = _window
    override fun setWindow(window: UIWindow?) { _window = window }

    private lateinit var phone: ApplePhone
    private lateinit var app: AppState

    override fun application(application: UIApplication, didFinishLaunchingWithOptions: Map<Any?, *>?): Boolean {
        phone = ApplePhone()
        app = AppState(phone, MainScope(), Dispatchers.IO)
        val c = ComposeUIViewController {
            UrcTheme { Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()) { UrcApp(app) } }
        }
        phone.top = c
        _window = UIWindow(frame = UIScreen.mainScreen.bounds).apply { rootViewController = c; makeKeyAndVisible() }
        // The check on GitHub starts the app with a test name; on a phone there is none.
        NSProcessInfo.processInfo.environment["URC_CHECK"]?.let { Check.run(it as String, app, phone) }
        return true
    }

    override fun applicationDidBecomeActive(application: UIApplication) = phone.look()
    /** Nothing may keep driving while the app cannot be seen. */
    override fun applicationWillResignActive(application: UIApplication) = app.rest()
}

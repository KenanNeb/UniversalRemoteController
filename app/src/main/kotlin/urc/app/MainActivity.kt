package urc.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import urc.app.ui.AppState
import urc.app.ui.UrcApp
import urc.app.ui.UrcTheme

class Holder(context: Context) : ViewModel() {
    val phone = AndroidPhone(context.applicationContext)
    val app = AppState(phone, viewModelScope, Dispatchers.IO)
    override fun onCleared() = phone.close()
}

class MainActivity : ComponentActivity() {
    private lateinit var holder: Holder

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(holder.phone::fileChosen) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { holder.phone.bt?.permission(it.values.all { ok -> ok }) }
    private val blePermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { holder.phone.blePermission(it.values.all { ok -> ok }) }
    private val visible = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        holder = ViewModelProvider(this, viewModelFactory { initializer { Holder(this@MainActivity) } })[Holder::class.java]
        holder.phone.openFile = { openFile.launch(arrayOf("*/*")) }
        holder.phone.bt?.askPermission = permission::launch
        holder.phone.bt?.launch = visible::launch
        holder.phone.askBle = blePermission::launch
        holder.phone.switchOn = visible::launch
        val app = holder.app
        setContent {
            UrcTheme {
                BackHandler { if (!app.back()) finish() }
                Box(Modifier.safeDrawingPadding().imePadding()) { UrcApp(app) }
            }
        }
    }

    /** Opened by plugging the adapter in, or brought back with it in place. */
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); holder.phone.usb.look() }
    override fun onResume() { super.onResume(); holder.phone.usb.look() }
    /** Nothing may keep driving while the app cannot be seen. */
    override fun onStop() { holder.app.rest(); super.onStop() }

    override fun onDestroy() {
        holder.phone.openFile = {}
        holder.phone.bt?.askPermission = {}
        holder.phone.bt?.launch = {}
        holder.phone.askBle = {}
        holder.phone.switchOn = {}
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> holder.app.volumeKey(true) || super.onKeyDown(keyCode, event)
        KeyEvent.KEYCODE_VOLUME_DOWN -> holder.app.volumeKey(false) || super.onKeyDown(keyCode, event)
        else -> super.onKeyDown(keyCode, event)
    }
}

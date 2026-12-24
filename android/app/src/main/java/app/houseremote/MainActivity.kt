package app.houseremote

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.houseremote.protocol.Press

class MainActivity : ComponentActivity() {

    private val remotes
        get() = (application as App).remotes

    /** Goes up for as long as a volume button is down. */
    private var volumeTouches by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { RemoteScreen(remotes) { volumeTouches } }
    }

    override fun onStart() {
        super.onStart()
        remotes.show()
    }

    override fun onStop() {
        super.onStop()
        remotes.hide()
    }

    /** The phone's volume buttons change the TV's volume: at once, and held after a moment. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val tv = tvForVolume(keyCode) ?: return super.onKeyDown(keyCode, event)
        volumeTouches++
        when (event.repeatCount) {
            0 -> tv.press(keyCode, Press.Tap)
            // Android goes on repeating a held button. The connection has its own pace.
            1 -> tv.press(keyCode, Press.Down)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val tv = tvForVolume(keyCode) ?: return super.onKeyUp(keyCode, event)
        tv.press(keyCode, Press.Up)
        return true
    }

    /** Until a TV has been added, the buttons change the phone's own volume. */
    private fun tvForVolume(keyCode: Int) =
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN -> remotes.current.value?.connection
            else -> null
        }
}

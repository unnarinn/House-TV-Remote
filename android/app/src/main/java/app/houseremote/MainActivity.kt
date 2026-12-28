package app.houseremote

import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.houseremote.protocol.Press

class MainActivity : ComponentActivity() {

    private val remotes
        get() = (application as App).remotes

    private var volumeTouch by mutableStateOf<VolumeTouch?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { RemoteScreen(remotes) { volumeTouch } }
    }

    /** The icons of the status bar have to be seen on the other background too. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onStart() {
        super.onStart()
        remotes.show()
    }

    override fun onStop() {
        super.onStop()
        remotes.hide()
    }

    /** The phone's volume buttons change the TV's volume. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val tv = tvForVolume(keyCode) ?: return super.onKeyDown(keyCode, event)
        volumeTouch = VolumeTouch(isDown = true)
        tv.volumeButton(keyCode, event.repeatCount)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val tv = tvForVolume(keyCode) ?: return super.onKeyUp(keyCode, event)
        volumeTouch = VolumeTouch(isDown = false)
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

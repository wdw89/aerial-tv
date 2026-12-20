package app.orchard.tv.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Bumped whenever either Xiaomi sign-in changes, so the camera page rereads its status even when
 * the change came from the phone page and the TV never left the settings sheet.
 */
object CameraAuthState {
    var version by mutableIntStateOf(0); private set

    fun changed() { version++ }
}

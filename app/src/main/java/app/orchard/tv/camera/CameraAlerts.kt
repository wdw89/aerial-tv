package app.orchard.tv.camera

import android.os.Build
import app.orchard.tv.BuildConfig
import app.orchard.tv.settings.AerialSettings

/**
 * Xiaomi camera alerts: a cloud event (a baby cry, a person) brings up a small live view over
 * whatever is playing.
 *
 * Aerial stays a launcher for everyone else: the flag is off until the owner turns it on, the
 * camera flavor is the only build that carries the Go bridge, and the feature is neither offered
 * nor started below Android 8.0. Full support targets Android 11+; see
 * openspec/changes/add-camera-alert-popup/design.md.
 */
object CameraAlerts {
    /** Android 8.0, API 26: the foreground service and codec behaviour the feature needs. */
    const val MIN_SDK = Build.VERSION_CODES.O

    /** The Android version the camera engine can run on. */
    fun atLeastOreo(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= MIN_SDK

    /** Whether alerts can run in this build, on this TV: camera flavor, Android 8 or newer. */
    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean = BuildConfig.CAMERA_BUILD && atLeastOreo(sdk)

    /** Whether alerts should run: supported here and turned on. */
    val enabled: Boolean get() = supported() && AerialSettings.cameraAlerts
}

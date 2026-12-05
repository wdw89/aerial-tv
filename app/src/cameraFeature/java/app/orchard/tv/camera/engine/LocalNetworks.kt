package app.orchard.tv.camera.engine

import android.content.Context
import android.net.ConnectivityManager
import app.orchard.tv.camera.CameraBridgeImpl
import java.net.Inet4Address

/**
 * Android 11+ stops an app from listing its own network interfaces, which the bridge needs to
 * broadcast a search for a camera, so the addresses are read here and handed over.
 */
object LocalNetworks {
    fun publish(context: Context? = null) {
        val manager = (context ?: CameraStreamContext.get())?.getSystemService(ConnectivityManager::class.java) ?: return
        val network = manager.activeNetwork ?: return
        val properties = manager.getLinkProperties(network) ?: return
        val blocks = properties.linkAddresses
            .filter { it.address is Inet4Address && !it.address.isLoopbackAddress && it.prefixLength in 8..30 }
            .joinToString(",") { "${it.address.hostAddress}/${it.prefixLength}" }
        runCatching { CameraBridgeImpl.setLocalNetworks(blocks) }
    }
}

/** The process context the stream worker uses for its one OS network lookup. */
object CameraStreamContext {
    @Volatile private var context: Context? = null
    fun set(value: Context) { context = value.applicationContext }
    fun get(): Context? = context
}

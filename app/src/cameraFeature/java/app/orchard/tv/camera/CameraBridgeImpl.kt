package app.orchard.tv.camera

/** The only class that names the gomobile package; the camera flavor source set compiles it. */
object CameraBridgeImpl {
    @JvmStatic
    fun call(method: String, request: String): String = xmbridge.Xmbridge.call(method, request)

    @JvmStatic
    fun openStream(request: String): xmbridge.Stream = xmbridge.Xmbridge.openStream(request)

    @JvmStatic
    fun setLocalNetworks(cidrs: String) = xmbridge.Xmbridge.setLocalNetworks(cidrs)
}

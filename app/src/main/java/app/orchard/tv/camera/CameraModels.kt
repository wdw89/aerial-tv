package app.orchard.tv.camera

/**
 * What a camera model can do. The alert catalog is separate: a model can stream without raising
 * events, and the overlay only offers pan/tilt when the model has a motor. The C700 has MIoT
 * service 2 property 10 (`ptz-camera`), even though the reference viewer's older list missed it.
 */
object CameraModels {
    private val MOTORISED = setOf(
        "chuangmi.camera.81ac1", // C700 (China); the global 081ae2 shares the hardware
        "chuangmi.camera.081ae2",
        "xiaomi.camera.c302", // 4C 3.5K; MIoT ptz-camera = true
        "mxiang.camera.moc001",
        "mxiang.camera.moc006",
        "isa.camera.700sa",
    ) + setOf("cw300", "cw500", "cw700s").map { suffix -> "mxiang.camera.$suffix" }
    private val DUAL_LENS = setOf("cw500", "500dh", "hlmax")

    fun motorised(model: String): Boolean =
        model in MOTORISED || MOTORISED.any { model.contains(it, ignoreCase = true) }

    fun dualLens(model: String): Boolean = DUAL_LENS.any { model.contains(it, ignoreCase = true) }

    /** Battery cameras (doorbells) are offline until someone rings or moves in front. */
    fun battery(model: String): Boolean = model.contains(".cateye.", ignoreCase = true) ||
        model.contains("doorbell", ignoreCase = true)

    /** Models whose H.265 profile is too heavy for this TV's hardware decoder: use the software one. */
    fun prefersSoftware(model: String): Boolean = model == "xiaomi.camera.c302" ||
        model.contains("c302", ignoreCase = true)

    /** A model with no entry in `camera_events.json`: video and manual control only, no alerts. */
    fun videoOnly(model: String): Boolean = !model.startsWith("chuangmi.camera.81ac1") &&
        !model.startsWith("chuangmi.camera.081ae2")
}

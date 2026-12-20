package app.orchard.tv.camera

import app.orchard.tv.R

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

    /**
     * One quality the camera can be asked for. [request] goes to the bridge (`sd`/`hd` resolve per
     * model there; a literal profile number passes through), and [width]/[height] are the stream
     * the model answers with, used to choose Auto and to label the quality list.
     */
    data class QualityOption(val id: String, val request: String, val width: Int, val height: Int)

    /**
     * The model's live streams, measured or taken from its MIoT `resolution-types`:
     * C700: 848×480, 1920×1080 (profile 2) and 3840×2160 (profile 0);
     * 4C 3.5K: 848×480 and 3200×1800 (profile 2, no 1080p stream exists on that camera);
     * 4C C302 global: 848×480 and 2304×1296;
     * the 2K family (C200/C300/CW300/CW400/CW500/CW700S): 848×480 and 2560×1440.
     * Everything else keeps the usual SD/HD profiles.
     */
    fun qualityOptions(model: String): List<QualityOption> {
        val m = model.lowercase()
        return when {
            m.contains("81ac1") || m.contains("081ae2") -> listOf(
                QualityOption("sd", "sd", 848, 480),
                QualityOption("hd", "hd", 1920, 1080),
                QualityOption("uhd", "0", 3840, 2160),
            )
            m.contains("c302n") -> listOf(
                QualityOption("sd", "sd", 848, 480),
                QualityOption("hd", "hd", 2304, 1296),
            )
            m.contains("c302") -> listOf(
                QualityOption("sd", "sd", 848, 480),
                QualityOption("hd", "hd", 3200, 1800),
            )
            listOf(
                "046c04", "72ac1", "hlc8", "500dh", "mod11", "moc006", "moc001",
                "700sa", "cw300", "cw500", "cw700s",
            ).any { m.contains(it) } -> listOf(
                QualityOption("sd", "sd", 848, 480),
                QualityOption("hd", "hd", 2560, 1440),
            )
            else -> listOf(
                QualityOption("sd", "sd", 848, 480),
                QualityOption("hd", "hd", 1920, 1080),
            )
        }
    }

    fun qualityOption(model: String, id: String): QualityOption? =
        qualityOptions(model).firstOrNull { it.id == id }

    /**
     * Auto asks for the clearest stream the chosen decoder can keep up with. Software HEVC on
     * these TVs is smooth up to 1080p; hardware decoding takes the camera's largest stream.
     */
    fun autoQuality(model: String, software: Boolean): QualityOption {
        val options = qualityOptions(model)
        if (!software) return options.last()
        return options.lastOrNull { it.width <= 1920 && it.height <= 1088 } ?: options.first()
    }

    /**
     * The quality name of a decoded picture, judged by its actual resolution rather than by the
     * profile that was asked for: 480p is SD, 1080p HD, 1440p 2.5K, 1800p 3.5K and 2160p 4K.
     */
    fun qualityClass(width: Int, height: Int): String = when {
        width <= 0 || height <= 0 -> "auto"
        width >= 3600 || height >= 2000 -> "4k"
        width >= 3000 || height >= 1700 -> "35k"
        width >= 2200 || height >= 1250 -> "25k"
        height >= 700 -> "hd"
        else -> "sd"
    }

    fun qualityLabelRes(width: Int, height: Int): Int = when (qualityClass(width, height)) {
        "4k" -> R.string.cam_quality_4k
        "35k" -> R.string.cam_quality_35k
        "25k" -> R.string.cam_quality_25k
        "hd" -> R.string.cam_quality_hd
        "sd" -> R.string.cam_quality_sd
        else -> R.string.cam_quality_auto
    }
}

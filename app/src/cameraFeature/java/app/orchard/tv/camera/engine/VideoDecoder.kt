package app.orchard.tv.camera.engine

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import kotlin.concurrent.thread

// Decoder for the camera's Annex-B stream, rendering straight into a surface. Frames are shown the moment they are decoded, because a live view has no use for a jitter buffer.
// The camera views ask for the platform software decoder: the TV has two hardware instances and a
// video app left in the background keeps one of them, so asking for the other makes the system
// take that app's decoder away from it.
class VideoDecoder(
    surface: Surface,
    h265: Boolean,
    private val onSize: (width: Int, height: Int) -> Unit,
    preferSoftware: Boolean = false,
    /** Decoded pictures released to the surface in the last one-second window. */
    private val onFps: (Int) -> Unit = {},
) {
    private val codec: MediaCodec
    private val drain: Thread

    @Volatile
    private var running = true

    private val inputs = java.util.concurrent.atomic.AtomicLong()
    private val drops = java.util.concurrent.atomic.AtomicLong()
    private var lastPts = 0L
    @Volatile
    private var ptsSum = 0L
    @Volatile
    private var ptsCount = 0

    init {
        val mime = if (h265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        // The real size comes from the stream's own parameter sets; the maximums let the decoder cope with whichever profile the camera picks.
        val format = MediaFormat.createVideoFormat(mime, 1920, 1080).apply {
            setInteger(MediaFormat.KEY_MAX_WIDTH, 3840)
            setInteger(MediaFormat.KEY_MAX_HEIGHT, 2160)
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        codec = if (preferSoftware) softwareCodec(mime) else MediaCodec.createDecoderByType(mime)
        codec.configure(format, surface, null, 0)
        codec.start()
        // What the TV handed out, not what was asked for: createDecoderByType moves on to the
        // platform decoder when the hardware one cannot be created.
        android.util.Log.i("CameraStream", "decoder ${codec.name} ${if (isSoftware(codec.name)) "software" else "hardware"}")
        drain = thread(name = "video-output", isDaemon = true) { drainOutput() }
    }

    private fun isSoftware(name: String): Boolean {
        val info = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { it.name == name }
        }.getOrNull()
        if (info != null && Build.VERSION.SDK_INT >= 29) return info.isSoftwareOnly
        val lower = name.lowercase()
        return lower.startsWith("c2.android.") || lower.startsWith("omx.google.")
    }

    private fun softwareCodec(mime: String): MediaCodec {
        val list = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrDefault(emptyArray())
        val info = list.firstOrNull { candidate ->
            !candidate.isEncoder && candidate.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                if (Build.VERSION.SDK_INT >= 29) candidate.isSoftwareOnly
                else candidate.name.contains("google", ignoreCase = true) || candidate.name.contains("c2.android", ignoreCase = true)
        }
        return info?.let { runCatching { MediaCodec.createByCodecName(it.name) }.getOrNull() }
            ?: MediaCodec.createDecoderByType(mime)
    }

    // Returns false when the decoder had no room, in which case the frame is dropped.
    fun queue(data: ByteArray, ptsMs: Long, keyframe: Boolean): Boolean {
        if (!running) return false
        inputs.incrementAndGet()
        if (lastPts != 0L && ptsMs > lastPts) {
            ptsSum += ptsMs - lastPts
            ptsCount++
        }
        lastPts = ptsMs
        val queued = try {
            val index = codec.dequeueInputBuffer(20_000)
            if (index < 0) false
            else {
                val buffer = codec.getInputBuffer(index)
                if (buffer == null || data.size > buffer.capacity()) {
                    if (buffer != null) codec.queueInputBuffer(index, 0, 0, ptsMs * 1000, 0)
                    false
                } else {
                    buffer.clear()
                    buffer.put(data)
                    val flags = if (keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    codec.queueInputBuffer(index, 0, data.size, ptsMs * 1000, flags)
                    true
                }
            }
        } catch (e: IllegalStateException) {
            false
        }
        if (!queued) drops.incrementAndGet()
        return queued
    }

    private fun drainOutput() {
        val info = MediaCodec.BufferInfo()
        var frames = 0
        var seenInputs = 0L
        var seenDrops = 0L
        var lastPtsSum = 0L
        var lastPtsCount = 0
        var windowStart = System.nanoTime()
        while (running) {
            try {
                val index = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    index >= 0 -> {
                        codec.releaseOutputBuffer(index, true)
                        frames++
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> reportSize(codec.outputFormat)
                }
            } catch (e: IllegalStateException) {
                return
            }
            val now = System.nanoTime()
            if (now - windowStart >= FRAME_WINDOW_NS) {
                // How many pictures a second this decoder really keeps up with, and how many the
                // stream sent vs dropped because no input buffer was free.
                val totalInputs = inputs.get()
                val totalDrops = drops.get()
                val totalPtsSum = ptsSum
                val totalPtsCount = ptsCount
                android.util.Log.i(
                    "CameraStream",
                    "decoder ${codec.name}: $frames fps, received ${totalInputs - seenInputs}, dropped ${totalDrops - seenDrops}, pts ${if (totalPtsCount > lastPtsCount) (totalPtsSum - lastPtsSum) / (totalPtsCount - lastPtsCount) else 0} ms",
                )
                runCatching { onFps(frames) }
                seenInputs = totalInputs
                seenDrops = totalDrops
                lastPtsSum = totalPtsSum
                lastPtsCount = totalPtsCount
                frames = 0
                windowStart = now
            }
        }
    }

    // The visible picture, which is smaller than the coded one when the stream is cropped.
    private fun reportSize(format: MediaFormat) {
        var width = format.getInteger(MediaFormat.KEY_WIDTH)
        var height = format.getInteger(MediaFormat.KEY_HEIGHT)
        if (format.containsKey("crop-left") && format.containsKey("crop-right")) {
            width = format.getInteger("crop-right") - format.getInteger("crop-left") + 1
        }
        if (format.containsKey("crop-top") && format.containsKey("crop-bottom")) {
            height = format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
        }
        onSize(width, height)
    }

    fun release() {
        running = false
        try {
            drain.join(500)
            codec.stop()
        } catch (e: Exception) {
            // Already stopped or never started: nothing left to release cleanly.
        }
        try {
            codec.release()
        } catch (e: Exception) {
            // Same.
        }
    }

    private companion object {
        const val FRAME_WINDOW_NS = 1_000_000_000L
    }
}

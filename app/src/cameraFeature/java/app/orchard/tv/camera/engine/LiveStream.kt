package app.orchard.tv.camera.engine

import android.view.Surface
import app.orchard.tv.camera.CameraBridgeImpl
import app.orchard.tv.camera.CameraDevice
import app.orchard.tv.camera.CameraModels
import app.orchard.tv.camera.MiHomeAuth
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import xmbridge.Stream

sealed interface StreamState {
    data object Connecting : StreamState
    data object WaitingPicture : StreamState
    data object Streaming : StreamState
    data class Retrying(val seconds: Int, val reason: String) : StreamState
    data class Failed(val message: String) : StreamState
}

/**
 * One live session with a camera: connect, read access units, render into a Surface, and reconnect
 * with backoff when the camera drops it. The camera allows one session; [stop] is what releases it.
 * Callbacks arrive on the stream's own thread.
 */
class LiveStream(
    private val camera: CameraDevice,
    private val auth: MiHomeAuth,
    private val quality: String,
    private val onState: (StreamState) -> Unit,
    private val onVideoSize: (width: Int, height: Int) -> Unit,
    private val onAudioUnsupported: () -> Unit,
    private val preferSoftwareDecoder: Boolean = CameraModels.prefersSoftware(camera.model),
    /** 1 for a grid preview: try once, then show offline instead of reconnecting forever. */
    private val maxAttempts: Int = Int.MAX_VALUE,
) {
    private val lock = Any()
    private val commands = Executors.newSingleThreadExecutor()
    private var worker: Thread? = null

    @Volatile private var running = false

    @Volatile private var current: Stream? = null

    @Volatile private var surface: Surface? = null

    @Volatile private var listening = false

    private var decoder: VideoDecoder? = null
    private var decoderCodec = 0
    private var audio: AudioOut? = null

    fun start() {
        if (running) return
        running = true
        worker = thread(name = "camera-stream", isDaemon = true) { run() }
    }

    fun stop() {
        running = false
        current?.close()
        worker?.join(1500)
        commands.shutdownNow()
        synchronized(lock) {
            releaseDecoder()
            releaseAudio()
        }
    }

    /** The picture can only be drawn while there is a surface; a lost one waits for the next keyframe. */
    fun setSurface(value: Surface?) {
        surface = value
        if (value == null) synchronized(lock) { releaseDecoder() }
    }

    fun setListening(on: Boolean) {
        listening = on
        if (!on) synchronized(lock) { releaseAudio() }
    }

    /** One step per press: the camera moves a fixed amount and stops by itself. */
    fun step(direction: String) {
        val stream = current ?: return
        commands.execute {
            stream.command(JSONObject().put("method", "ptz.step").put("direction", direction).toString())
        }
    }

    private fun run() {
        var failures = 0
        var attempts = 0
        while (running) {
            onState(StreamState.Connecting)
            LocalNetworks.publish()
            val stream = CameraBridgeImpl.openStream(openRequest())
            if (!stream.opened()) {
                val response = parse(stream.response())
                val reason = response.optString("error", "unknown error")
                if (response.optBoolean("permanent") || ++attempts >= maxAttempts) {
                    onState(StreamState.Failed(reason))
                    return
                }
                failures++
                if (!wait(minOf(2 + failures * 2, 15), reason)) return
                continue
            }
            attempts = 0
            failures = 0
            current = stream
            onState(StreamState.WaitingPicture)
            var reason = ""
            try {
                readLoop(stream)
            } catch (e: Exception) {
                reason = e.message ?: ""
            } finally {
                current = null
                stream.close()
                synchronized(lock) { releaseDecoder() }
            }
            if (running && !wait(2, reason)) return
        }
    }

    private fun wait(seconds: Int, reason: String): Boolean {
        for (left in seconds downTo 1) {
            if (!running) return false
            onState(StreamState.Retrying(left, reason))
            Thread.sleep(1000)
        }
        return running
    }

    private fun readLoop(stream: Stream) {
        while (running) {
            val frame = stream.read()
            val data = frame.data()
            when (frame.kind().toInt()) {
                KIND_VIDEO -> handleVideo(frame.codec().toInt(), frame.keyframe(), frame.ptsMs(), data)
                KIND_AUDIO -> handleAudio(frame.codec().toInt(), frame.sampleRate().toInt(), data)
            }
        }
    }

    private fun handleVideo(codec: Int, keyframe: Boolean, ptsMs: Long, data: ByteArray) {
        synchronized(lock) {
            if (decoder != null && decoderCodec != codec) releaseDecoder()
            if (decoder == null) {
                val target = surface
                if (!keyframe || target == null) return
                decoder = try {
                    VideoDecoder(target, codec == CODEC_H265, { width, height ->
                        onVideoSize(width, height)
                        onState(StreamState.Streaming)
                    }, preferSoftware = preferSoftwareDecoder)
                } catch (e: Exception) {
                    running = false
                    onState(StreamState.Failed(e.message ?: e.javaClass.simpleName))
                    return
                }
                decoderCodec = codec
            }
            decoder?.queue(data, ptsMs, keyframe)
        }
    }

    private fun handleAudio(codec: Int, sampleRate: Int, data: ByteArray) {
        if (!listening) return
        synchronized(lock) {
            if (audio == null) {
                audio = AudioOut.create(codec, sampleRate)
                if (audio == null) {
                    listening = false
                    onAudioUnsupported()
                    return
                }
            }
            audio?.push(data)
        }
    }

    private fun releaseDecoder() {
        decoder?.release()
        decoder = null
        decoderCodec = 0
    }

    private fun releaseAudio() {
        audio?.release()
        audio = null
    }

    private fun openRequest(): String = JSONObject()
        .put("user_id", auth.userId)
        .put("did", camera.did)
        .put("model", camera.model)
        .put("ip", camera.ip)
        .put("channel", camera.channel)
        .put("quality", quality)
        .put("transport", "")
        .put("audio", true)
        .toString()

    private fun parse(json: String): JSONObject = try {
        JSONObject(json)
    } catch (e: Exception) {
        JSONObject()
    }

    private companion object {
        const val KIND_VIDEO = 1
        const val KIND_AUDIO = 2
        const val CODEC_H265 = 2
    }
}

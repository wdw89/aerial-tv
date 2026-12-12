package app.orchard.tv.camera

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.orchard.tv.R
import app.orchard.tv.settings.Restricted
import kotlin.concurrent.thread

/**
 * Keeps the Xiaomi cloud MQTT subscription alive while Aerial is not in front, and owns the
 * connection's diagnostics. The overlay is opened only when a qualifying event arrives; this
 * service does not hold a camera session itself.
 */
class CameraAlertService : Service() {
    private var client: CameraMqttClient? = null
    private val policy = AlertPolicy()

    override fun onCreate() {
        super.onCreate()
        current = this
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        if (!CameraAlerts.enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        val existing = client
        if (intent?.action == ACTION_RELOAD) {
            existing?.resubscribe() ?: startClient()
            return START_STICKY
        }
        if (existing == null) startClient()
        return START_STICKY
    }

    private fun startClient() {
        CameraMqttStatus.reset()
        val c = CameraMqttClient(applicationContext) { event ->
            CameraEventList.add(event)
            handle(event)
        }
        client = c
        c.start()
        // Unknown models: complete the catalog from the public MIoT spec. MQTT starts now;
        // an event that arrives before the fetch completes stays unknown and is logged.
        val models = CameraAlertConfig.cameras(applicationContext).map { it.model }
        thread(name = "camera-event-catalog", isDaemon = true) {
            CameraEventCatalog.refresh(applicationContext, models)
        }
    }

    @SuppressLint("NewApi")
    private fun handle(event: CameraEvent) {
        val camera = CameraAlertConfig.cameras(this).firstOrNull { it.did == event.did }
        val power = getSystemService(PowerManager::class.java)
        val decision = policy.decide(
            camera = camera,
            event = event,
            settings = CameraAlertPrefs.settings(this),
            screenOn = power?.isInteractive ?: true,
            restricted = Restricted.active,
        )
        when (decision) {
            is AlertDecision.Show -> {
                CameraMqttStatus.lastDecision = "show"
                // The policy has already reserved the camera's cooldown, so a burst cannot stack
                // windows; a newer event replaces the current popup.
                val shown = CameraAlertHost.show(this, decision.camera, event, decision.kind)
                Log.i(TAG, "show ${camera?.name} ${decision.kind.key} (overlay=$shown)")
                if (!shown) CameraMqttStatus.lastError = "overlay permission or camera build missing"
            }
            is AlertDecision.Suppress -> {
                CameraMqttStatus.lastDecision = "suppressed:${decision.reason}"
                CameraMqttStatus.lastSuppressed = decision.reason
                CameraMqttStatus.suppressed.incrementAndGet()
                Log.i(TAG, "suppressed ${decision.reason} for ${event.did}")
            }
        }
    }

    override fun onDestroy() {
        client?.stop()
        client = null
        if (current === this) current = null
        CameraMqttStatus.connected = false
        CameraMqttStatus.state = "stopped"
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.cam_service_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun notification(): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(R.string.cam_service_title))
            .setContentText(getString(R.string.cam_service_text))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    companion object {
        private const val CHANNEL = "camera_alerts"
        private const val NOTIFICATION_ID = 42
        private const val TAG = "CameraAlert"

        @Volatile private var current: CameraAlertService? = null

        /** Debug/testing hook: feeds an event through the same policy as a real MQTT one. */
        fun inject(event: CameraEvent): Boolean {
            val service = current ?: return false
            service.handle(event)
            return true
        }
        const val ACTION_RELOAD = "app.orchard.tv.camera.RELOAD"

        fun start(context: Context) {
            if (!CameraAlerts.enabled) return
            val intent = Intent(context, CameraAlertService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun reload(context: Context) {
            if (!CameraAlerts.enabled) return
            val intent = Intent(context, CameraAlertService::class.java).setAction(ACTION_RELOAD)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CameraAlertService::class.java))
        }
    }
}

package app.orchard.tv.camera

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.orchard.tv.R
import app.orchard.tv.wallpaper.PhoneServer
import kotlin.concurrent.thread

/**
 * The TV's QR sign-in page: a Xiaomi login QR for Mi Home (camera live view) and one for the
 * alert OAuth client, side by side. Xiaomi issues a login QR per service, and the OAuth
 * session's pass token is not guaranteed to open Mi Home, so the owner scans each code once
 * instead of typing a password on the phone page.
 *
 * If Xiaomi asks for its one-time consent page for the OAuth client, it is opened in
 * [CameraLoginActivity] with the same cookies; later logins go straight through. The QR page
 * stays alive while that page is on top so the Mi Home QR can keep waiting.
 */
class CameraQrLoginActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var hint: TextView
    private lateinit var retry: Button
    private lateinit var miHome: Side
    private lateinit var alerts: Side
    private var pendingConsent = false

    private enum class Kind { MiHome, Alerts }

    private inner class Side(val kind: Kind) {
        lateinit var pane: LinearLayout
        lateinit var qr: ImageView
        lateinit var status: TextView
        @Volatile var attempt = 0
        @Volatile var active = false
        @Volatile var done = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(13, 14, 18))
            setPadding(dp(40), dp(18), dp(40), dp(16))
        }
        title = TextView(this).apply {
            text = getString(R.string.cam_login_qr_title)
            setTextColor(Color.WHITE)
            textSize = 24f
            gravity = Gravity.CENTER
        }
        root.addView(title)
        hint = TextView(this).apply {
            text = getString(R.string.cam_qr_both_hint)
            setTextColor(Color.rgb(180, 188, 200))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(hint)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        miHome = side(Kind.MiHome, R.string.cam_qr_mihome_title)
        alerts = side(Kind.Alerts, R.string.cam_qr_alert_title)
        row.addView(miHome.pane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(alerts.pane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(TextView(this).apply {
            text = getString(R.string.cam_qr_instruction)
            setTextColor(Color.rgb(150, 156, 168))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
        })
        retry = Button(this).apply {
            text = getString(R.string.cam_qr_refresh)
            isFocusable = true
            isFocusableInTouchMode = true
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(18), dp(6), dp(18), dp(6))
            visibility = View.GONE
            setOnClickListener {
                if (!miHome.done) startSide(miHome)
                if (!alerts.done) startSide(alerts)
            }
        }
        root.addView(retry)
        setContentView(root)
        startSide(miHome)
        startSide(alerts)
    }

    private fun side(kind: Kind, titleRes: Int): Side {
        val result = Side(kind)
        val pane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        pane.addView(TextView(this).apply {
            text = getString(titleRes)
            setTextColor(Color.WHITE)
            textSize = 20f
            setPadding(0, 0, 0, dp(6))
        })
        result.qr = ImageView(this).apply {
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        pane.addView(result.qr, LinearLayout.LayoutParams(dp(280), dp(280)))
        result.status = TextView(this).apply {
            setTextColor(Color.rgb(180, 188, 200))
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 3
            minHeight = dp(40)
            setPadding(dp(4), dp(8), dp(4), 0)
        }
        pane.addView(result.status)
        result.pane = pane
        return result
    }

    private fun startSide(side: Side) {
        val mine = ++side.attempt
        side.active = true
        side.done = false
        side.qr.setImageBitmap(null)
        side.status.text = getString(R.string.cam_qr_opening)
        updateRetry()
        thread(name = "camera-qr-${side.kind.name}", isDaemon = true) {
            val client = XiaomiQrLogin(MqttAuthStore.deviceId(this))
            val challenge = runCatching {
                if (side.kind == Kind.MiHome) client.startMiHome() else client.start()
            }.getOrElse {
                Log.w(TAG, "QR start failed (${side.kind})", it)
                fail(side, mine, getString(R.string.cam_qr_failed))
                return@thread
            }
            val bitmap = runCatching { PhoneServer.qr(challenge.loginUrl, 16) }.getOrNull()
            if (!current(side, mine)) return@thread
            ui {
                if (!current(side, mine)) return@ui
                side.qr.setImageBitmap(bitmap)
                side.status.text = getString(
                    if (side.kind == Kind.MiHome) R.string.cam_qr_mihome_scan else R.string.cam_qr_alert_scan,
                )
            }

            val deadline = System.currentTimeMillis() + challenge.timeoutSeconds * 1000L
            var location: String? = null
            while (current(side, mine) && System.currentTimeMillis() < deadline) {
                location = runCatching { client.poll(challenge) }.getOrNull()
                if (location != null) break
                Thread.sleep(1000)
            }
            if (!current(side, mine)) return@thread
            if (location == null) {
                fail(side, mine, getString(R.string.cam_qr_expired))
                return@thread
            }
            ui { if (current(side, mine)) side.status.text = getString(R.string.cam_qr_approved) }
            if (side.kind == Kind.MiHome) {
                finishMiHome(side, mine, client)
            } else {
                finishAlerts(side, mine, client, location)
            }
        }
    }

    /** The Mi Home QR carries the account pass token; restore the camera session with it. */
    private fun finishMiHome(side: Side, mine: Int, client: XiaomiQrLogin) {
        val userId = client.userId()
        val passToken = client.passToken()
        if (userId.isNullOrEmpty() || passToken.isNullOrEmpty()) {
            Log.w(TAG, "Mi Home QR carried no user/pass token")
            fail(side, mine, getString(R.string.cam_qr_mihome_failed))
            return
        }
        val result = runCatching { MiHomeSession.restoreWithToken(this, userId, passToken, REGION) }
            .getOrElse {
                Log.w(TAG, "Mi Home restore failed", it)
                MiHomeLoginResult.Failure(it.message ?: "restore failed")
            }
        if (!current(side, mine)) return
        when (result) {
            is MiHomeLoginResult.Success -> {
                val devices = runCatching { MiHomeSession.devices(this) }.getOrDefault(emptyList())
                devices.forEach { CameraAlertConfig.add(this, it) }
                CameraAlertService.reload(this)
                ui {
                    if (mine != side.attempt) return@ui
                    side.active = false
                    side.done = true
                    side.status.text = getString(R.string.cam_qr_mihome_ok, devices.size)
                    updateRetry()
                    finishIfDone()
                }
            }
            is MiHomeLoginResult.Failure -> {
                Log.w(TAG, "Mi Home restore failed: ${result.message}")
                fail(side, mine, getString(R.string.cam_qr_mihome_failed))
            }
            else -> fail(side, mine, getString(R.string.cam_qr_mihome_failed))
        }
    }

    /** The OAuth QR yields the alert code, or stops once at Xiaomi's consent page. */
    private fun finishAlerts(side: Side, mine: Int, client: XiaomiQrLogin, location: String) {
        when (val resolution = client.resolve(location)) {
            is XiaomiQrLogin.Resolution.Code -> {
                val oauth = runCatching { XiaomiOAuth.exchange(this, resolution.code, REGION) }
                if (oauth.isFailure) {
                    Log.w(TAG, "OAuth exchange failed", oauth.exceptionOrNull())
                    fail(side, mine, getString(R.string.cam_login_alert_failed, oauth.exceptionOrNull()?.message ?: ""))
                    return
                }
                ui {
                    if (mine != side.attempt) return@ui
                    side.active = false
                    side.done = true
                    side.status.text = getString(R.string.cam_qr_alert_ok)
                    updateRetry()
                    finishIfDone()
                }
            }
            is XiaomiQrLogin.Resolution.Consent -> {
                ui {
                    if (mine != side.attempt) return@ui
                    side.active = false
                    side.status.text = getString(R.string.cam_login_qr_consent)
                    pendingConsent = true
                    updateRetry()
                    startActivityForResult(
                        Intent(this, CameraLoginActivity::class.java)
                            .putExtra(CameraLoginActivity.EXTRA_URL, resolution.url)
                            .putExtra(CameraLoginActivity.EXTRA_COOKIES, resolution.cookies)
                            .putExtra(CameraLoginActivity.EXTRA_FROM_QR, true),
                        REQUEST_CONSENT,
                    )
                }
            }
            is XiaomiQrLogin.Resolution.Failure -> {
                Log.w(TAG, "QR resolve failed: ${resolution.message}")
                fail(side, mine, getString(R.string.cam_qr_failed))
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CONSENT) return
        pendingConsent = false
        if (resultCode == RESULT_OK) {
            alerts.active = false
            alerts.done = true
            alerts.status.text = getString(R.string.cam_qr_alert_ok)
            updateRetry()
            finishIfDone()
        } else if (!alerts.done) {
            // The consent page was closed before it finished; let the owner scan again.
            startSide(alerts)
        }
    }

    private fun current(side: Side, mine: Int): Boolean = side.active && side.attempt == mine

    private fun fail(side: Side, mine: Int, text: String) {
        ui {
            if (mine != side.attempt) return@ui
            side.active = false
            side.status.text = text
            updateRetry()
        }
    }

    private fun updateRetry() {
        val stuck = (!miHome.done && !miHome.active) || (!alerts.done && !alerts.active)
        retry.visibility = if (!pendingConsent && stuck) View.VISIBLE else View.GONE
    }

    private fun finishIfDone() {
        if (!miHome.done || !alerts.done || isFinishing) return
        title.text = getString(R.string.cam_qr_done)
        hint.visibility = View.GONE
        main.postDelayed({ if (!isFinishing) finish() }, 1800)
    }

    private fun ui(block: () -> Unit) = main.post(block)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        if (::miHome.isInitialized) miHome.active = false
        if (::alerts.isInitialized) alerts.active = false
        super.onDestroy()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val REGION = "cn"
        const val TAG = "CameraQrLogin"
        const val REQUEST_CONSENT = 51
    }
}

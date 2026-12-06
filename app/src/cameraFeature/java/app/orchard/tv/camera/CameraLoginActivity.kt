package app.orchard.tv.camera

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.orchard.tv.R
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * One Xiaomi account sign-in for the TV: the OAuth page is opened in a WebView, and after the
 * authorization code comes back the same page's passToken is used to create the separate Mi Home
 * session. The two tokens still go to their separate stores, but the owner signs in only once.
 *
 * If Xiaomi does not leave a passToken cookie, the alert authorization is kept and the owner is
 * told to finish Mi Home on the phone page; nothing is silently half-configured.
 */
class CameraLoginActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private lateinit var status: TextView
    private var handling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val webView = runCatching { WebView(this) }.getOrNull()
        if (webView == null) {
            setContentView(TextView(this).apply {
                text = getString(R.string.cam_login_web_failed)
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
            })
            return
        }
        web = webView
        webView.apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 12; BRAVIA) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    handleRedirect(request.url.toString())

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    if (handleRedirect(url)) view.stopLoading()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (handleRedirect(request.url.toString())) view.stopLoading()
                }
            }
            webChromeClient = WebChromeClient()
        }
        root.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xE6000000.toInt())
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        top.addView(TextView(this).apply {
            text = getString(R.string.cam_login_close)
            setTextColor(Color.WHITE)
            textSize = 15f
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = pill(0x4DFFFFFF)
            setOnClickListener { finish() }
        })
        top.addView(TextView(this).apply {
            text = getString(R.string.cam_login_tv_title)
            setTextColor(Color.WHITE)
            textSize = 19f
            setPadding(dp(18), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = pill(0xE6000000.toInt())
            visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(28)
        })
        setContentView(root)
        showStatus(getString(R.string.cam_login_opening))
        runCatching {
            webView.loadUrl(XiaomiOAuth.authUrl(MqttAuthStore.deviceId(this)))
        }.onFailure {
            showStatus(getString(R.string.cam_login_web_failed))
        }
    }

    /** The OAuth redirect is deliberately an unreachable host; the code is what matters. */
    private fun handleRedirect(url: String): Boolean {
        if (handling) return true
        val uri = Uri.parse(url)
        val code = uri.getQueryParameter("code")
            ?: uri.fragment?.let { Uri.parse("?$it").getQueryParameter("code") }
            ?: return false
        if (code.isEmpty()) return false
        handling = true
        showStatus(getString(R.string.cam_login_finishing))
        val cookies = CookieManager.getInstance().getCookie("https://account.xiaomi.com").orEmpty()
            .ifEmpty { CookieManager.getInstance().getCookie("https://xiaomi.com").orEmpty() }
        thread(name = "camera-login", isDaemon = true) {
            val oauth = runCatching { XiaomiOAuth.exchange(this, code, REGION) }
            if (oauth.isFailure) {
                ui {
                    showStatus(getString(R.string.cam_login_alert_failed, oauth.exceptionOrNull()?.message ?: ""))
                    handling = false
                }
                return@thread
            }
            val passToken = cookie(cookies, "passToken")
            val userId = cookie(cookies, "userId") ?: cookie(cookies, "cUserId")
            if (passToken == null || userId == null) {
                ui { showStatus(getString(R.string.cam_login_mihome_missing)) }
                handling = false
                return@thread
            }
            val miHome = runCatching { MiHomeSession.restoreWithToken(this, userId, passToken, REGION) }.getOrNull()
            if (miHome !is MiHomeLoginResult.Success) {
                ui { showStatus(getString(R.string.cam_login_mihome_missing)) }
                handling = false
                return@thread
            }
            val cameras = runCatching { MiHomeSession.devices(this) }.getOrDefault(emptyList())
            cameras.forEach { CameraAlertConfig.add(this, it) }
            CameraAlertService.reload(this)
            ui {
                showStatus(getString(R.string.cam_login_done))
                main.postDelayed({ finish() }, 1200)
            }
        }
        return true
    }

    private fun cookie(raw: String, name: String): String? {
        val value = raw.split(';').map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=') ?: return null
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value).trim('"').takeIf { it.isNotEmpty() }
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }

    private fun ui(block: () -> Unit) = main.post(block)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (web?.canGoBack() == true) web?.goBack() else finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun pill(color: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(22).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val REGION = "cn"
        const val TAG = "CameraLogin"
    }
}

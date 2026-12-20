package app.orchard.tv.ui.phone

import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import app.orchard.tv.R
import app.orchard.tv.ui.components.Pressable
import app.orchard.tv.ui.components.consumeTaps
import app.orchard.tv.ui.components.dismissOnTap
import app.orchard.tv.ui.components.liquidGlass
import app.orchard.tv.ui.components.smoothBackground
import app.orchard.tv.ui.home.MenuRow
import app.orchard.tv.ui.theme.Glyph
import app.orchard.tv.ui.theme.GlyphIcon
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.ui.theme.Palette
import app.orchard.tv.ui.theme.Type
import app.orchard.tv.wallpaper.PhoneServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The phone page's QR code and address, for the moment a phone is actually needed: the Files
 * screen, wallpaper photos and videos, or the general "Set up from a phone" page.
 *
 * [tab] is the phone page's hash: the phone opens that tab directly (`#files`, `#looks`, `#home`).
 * The server starts when the code is shown and stays for a while after it goes, so a tab left open
 * on the phone survives a panel closing on the TV.
 */
@Composable
fun PhoneQr(
    tab: String,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    qrSize: Dp = 176.dp,
    width: Dp = 220.dp,
) {
    val context = LocalContext.current
    var baseUrl by remember(tab) { mutableStateOf<String?>(null) }
    var qr by remember(tab) { mutableStateOf<ImageBitmap?>(null) }
    var starting by remember(tab) { mutableStateOf(true) }
    var attempt by remember(tab) { mutableIntStateOf(0) }

    // One holder per visible code. A retry only asks for an address again; it does not count as
    // another code, so the port closes on the same schedule either way.
    DisposableEffect(Unit) {
        PhoneServer.hold()
        onDispose { PhoneServer.release() }
    }
    // A network that comes or goes changes the address: make the code again while it is up.
    DisposableEffect(Unit) {
        val cm = context.getSystemService<ConnectivityManager>()
        var callback: ConnectivityManager.NetworkCallback? = null
        if (cm != null && Build.VERSION.SDK_INT >= 24) {
            val main = Handler(Looper.getMainLooper())
            // Already online: the callback's first onAvailable is the current network, not a change.
            var skipFirst = cm.activeNetwork != null
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (skipFirst) { skipFirst = false; return }
                    main.post { attempt++ }
                }
                override fun onLost(network: Network) { main.post { attempt++ } }
            }
            runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { callback = cb }
        }
        onDispose {
            val cb = callback
            if (cb != null) runCatching { cm?.unregisterNetworkCallback(cb) }
        }
    }
    LaunchedEffect(tab, attempt) {
        qr = null
        baseUrl = null
        starting = true
        while (true) {
            val url = runCatching { withContext(Dispatchers.IO) { PhoneServer.start(context) } }.getOrNull()
            if (url != null) {
                val target = url + tab.takeIf { it.isNotBlank() }?.let { "#$it" }.orEmpty()
                val image = withContext(Dispatchers.Default) {
                    runCatching { PhoneServer.qr(target).asImageBitmap() }.getOrNull()
                }
                if (image != null) {
                    baseUrl = url
                    qr = image
                    starting = false
                    break
                }
            }
            // Offline, or the port is taken and the server could not listen: look again while the
            // code is on screen, and offer a retry for the case where the viewer just connected it.
            starting = false
            delay(3_000)
        }
    }

    Column(modifier.width(width).padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(qrSize).smoothBackground(Color.White, 18.dp).padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (qr != null) {
                Image(qr!!, contentDescription = null, contentScale = ContentScale.Fit, filterQuality = FilterQuality.None, modifier = Modifier.fillMaxSize())
            } else {
                GlyphIcon(Glyph.Offline, Color.Black.copy(alpha = 0.35f), 40.dp)
            }
        }
        Spacer(Modifier.height(14.dp))
        BasicText(title, style = Type.Headline.copy(textAlign = TextAlign.Center))
        Spacer(Modifier.height(4.dp))
        BasicText(
            when {
                qr != null -> body
                starting -> stringResource(R.string.phone_qr_starting)
                else -> stringResource(R.string.phone_qr_offline)
            },
            style = Type.Caption.copy(textAlign = TextAlign.Center),
        )
        if (baseUrl != null) {
            Spacer(Modifier.height(6.dp))
            // The whole address, token and all, to type into a computer's browser.
            BasicText(baseUrl!!.removePrefix("http://"), style = Type.Caption.copy(color = Palette.SecondaryLabel))
        }
        if (qr == null && !starting) {
            Spacer(Modifier.height(10.dp))
            RetryChip { attempt++ }
        }
    }
}

/** The QR over whatever asked for it: a wallpaper card, the Files screen, anywhere else. */
@Composable
fun PhoneQrDialog(
    visible: Boolean,
    tab: String,
    title: String,
    body: String,
    onClose: () -> Unit,
) {
    val close = remember { FocusRequester() }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        withFrameNanos { }
        runCatching { close.requestFocus() }
    }
    BackHandler(enabled = visible, onBack = onClose)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180, easing = Motion.EaseOut)) + scaleIn(tween(240, easing = Motion.Drawer), initialScale = 0.94f),
        exit = fadeOut(tween(140, easing = Motion.EaseOut)) + scaleOut(tween(140, easing = Motion.EaseOut), targetScale = 0.97f),
        modifier = Modifier.fillMaxSize(),
    ) {
        // No dark scrim: the card floats over the sheet with only its own glass, so opening it
        // does not flash a second layer of dimming across the screen.
        Box(
            Modifier.fillMaxSize().dismissOnTap(onClose),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .consumeTaps()
                    // The code and its close row are all there is: arrows stay inside while it is up.
                    .focusProperties { onExit = { cancelFocusChange() } }
                    .focusGroup()
                    .liquidGlass(28.dp)
                    .padding(horizontal = 28.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PhoneQr(tab, title, body, qrSize = 176.dp, width = 240.dp)
                Spacer(Modifier.height(12.dp))
                Box(Modifier.width(240.dp)) {
                    MenuRow(Glyph.ChevronLeft, stringResource(R.string.phone_qr_close), onClick = onClose, focusRequester = close)
                }
            }
        }
    }
}

@Composable
private fun RetryChip(onClick: () -> Unit) {
    Pressable(onClick = onClick, focusedScale = 1.06f) { state ->
        val bg by animateColorAsState(if (state.focused) Palette.Focus else Palette.FillStrong, tween(140, easing = Motion.EaseOut), label = "retry-bg")
        val fg = if (state.focused) Palette.OnFocus else Palette.Label
        Row(
            Modifier.clip(RoundedCornerShape(50)).drawBehind { drawRect(bg) }.height(38.dp).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            BasicText(stringResource(R.string.phone_qr_retry), style = Type.Body.copy(color = fg))
        }
    }
}

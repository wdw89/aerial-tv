package app.orchard.tv.ui.wallpaper

import android.os.Build
import androidx.activity.compose.BackHandler
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.orchard.tv.system.SystemProbe
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.orchard.tv.BuildConfig
import app.orchard.tv.WallpaperFocus
import app.orchard.tv.R
import app.orchard.tv.camera.CameraAlertConfig
import app.orchard.tv.camera.CameraAlertPrefs
import app.orchard.tv.camera.CameraAlerts
import app.orchard.tv.camera.CameraAuthState
import app.orchard.tv.camera.CameraDevice
import app.orchard.tv.camera.CameraEventCatalog
import app.orchard.tv.camera.CameraEventKind
import app.orchard.tv.camera.MiHomeAuthStore
import app.orchard.tv.camera.MqttAuthStore
import app.orchard.tv.system.HomeStatus
import app.orchard.tv.update.Updates
import app.orchard.tv.guard.HomeGuardService
import app.orchard.tv.settings.AerialSettings
import app.orchard.tv.settings.ClockHours
import app.orchard.tv.settings.Restricted
import app.orchard.tv.settings.RestrictedKind
import app.orchard.tv.settings.FocusStyle
import app.orchard.tv.settings.UiSounds
import app.orchard.tv.settings.Effects
import app.orchard.tv.system.Sounds
import app.orchard.tv.ui.components.Pressable
import app.orchard.tv.ui.components.consumeTaps
import app.orchard.tv.ui.components.dismissOnTap
import app.orchard.tv.ui.components.liquidGlass
import app.orchard.tv.ui.components.smoothBackground
import app.orchard.tv.ui.components.smoothBorder
import app.orchard.tv.ui.components.smoothCut
import app.orchard.tv.ui.phone.PhoneQr
import app.orchard.tv.ui.phone.PhoneQrDialog
import app.orchard.tv.ui.theme.Glyph
import app.orchard.tv.ui.theme.GlyphIcon
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.ui.theme.Palette
import app.orchard.tv.ui.theme.Type
import app.orchard.tv.wallpaper.AerialFormats
import app.orchard.tv.wallpaper.AerialQuality
import app.orchard.tv.wallpaper.AerialSet
import app.orchard.tv.wallpaper.AerialStream
import app.orchard.tv.wallpaper.ScreensaverMode
import app.orchard.tv.system.SystemScreensaver
import app.orchard.tv.wallpaper.Wallpaper
import app.orchard.tv.wallpaper.WallpaperKind
import app.orchard.tv.wallpaper.Wallpapers
import app.orchard.tv.weather.Weather
import app.orchard.tv.weather.WeatherKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size

/**
 * Wallpaper and screensaver, chosen on the TV. A sheet rises from the bottom and leaves the top of
 * the screen showing Home, so a new wallpaper can be seen the moment it is chosen. A QR code on the
 * right opens the same settings on a phone, where sending photos is easy.
 */
@Composable
fun WallpaperSheet(
    visible: Boolean,
    focusTarget: WallpaperFocus = WallpaperFocus.Default,
    onDismiss: () -> Unit,
    hiddenCount: Int,
    onHiddenApps: () -> Unit,
    onHomeLock: (on: Boolean) -> Unit,
    onStartScreensaver: () -> Unit,
    onPin: (on: Boolean) -> Unit,
    /** Kids and Elders mode's setup (behind the PIN). */
    onKids: () -> Unit,
    /** Whether Aerial is the home screen or guarded, for the About group. */
    homeStatus: HomeStatus,
    /** Control Center's update page, for a new version. */
    onUpdate: () -> Unit,
    /** Start a settings page from the sheet (the Home picker in About). */
    onOpen: (Intent) -> Unit,
    /** The sheet is all the way in (true) or not: Home need not draw under it then ([SheetCovers]). */
    onSettled: (Boolean) -> Unit = {},
    /** Draw the closed sheet once, nearly clear, so that its first opening is not its first draw (HomeScreen). */
    warm: Boolean = false,
) {
    val hiddenAppsFocus = remember { FocusRequester() }
    val addFromPhoneFocus = remember { FocusRequester() }
    var showPhoneQr by remember { mutableStateOf(false) }
    var qrFromAddCard by remember { mutableStateOf(false) }

    BackHandler(enabled = visible, onBack = onDismiss)

    // Back from the phone QR goes to the card that opened it, not to the rail. Wait for the
    // dialog's 160 ms fade-out: it still holds focus while it animates away.
    LaunchedEffect(showPhoneQr) {
        if (showPhoneQr || !qrFromAddCard) return@LaunchedEffect
        qrFromAddCard = false
        withFrameNanos { }
        delay(220)
        runCatching { addFromPhoneFocus.requestFocus() }
    }
    // The dialog belongs to this sheet: closing the sheet closes it too.
    LaunchedEffect(visible) { if (!visible) showPhoneQr = false }

    val shown = remember { MutableTransitionState(false) }
    shown.targetState = visible
    val settled = shown.isIdle && shown.currentState
    LaunchedEffect(settled) { onSettled(settled) }

    AnimatedVisibility(visible = visible, enter = fadeIn(tween(220, easing = Motion.EaseOut)), exit = fadeOut(tween(180, easing = Motion.EaseOut)), modifier = Modifier.fillMaxSize()) {
        // A tap above the sheet closes it, back to Control Center as Back does. Once the sheet is
        // in, the dimming stops where it starts: the sheet is opaque.
        Box(
            Modifier.fillMaxSize().dismissOnTap(onDismiss).drawBehind {
                val h = if (settled) size.height - SheetCovers.toPx() else size.height
                drawRect(Color.Black.copy(alpha = 0.25f), size = Size(size.width, h))
            },
        )
    }

    // The sheet as it opens, or (takeFocus false) drawn once nearly clear for the warm-up.
    val sheet: @Composable (takeFocus: Boolean) -> Unit = { takeFocus ->
        Row(
            Modifier
                .fillMaxWidth()
                .height(SheetHeight)
                .consumeTaps()
                // Glass made from the wallpaper itself, opaque: Home is not blurred behind
                // this sheet, so the wallpaper above it stays sharp while you choose, and the
                // app grid must not show through.
                .liquidGlass(SheetCorner, bottomCorners = false)
                .padding(start = 40.dp, end = 32.dp, top = 24.dp, bottom = 12.dp),
        ) {
            var page by remember { mutableStateOf(SettingsPage.Wallpaper) }
            val railFocus = remember { FocusRequester() }
            // Right from the rail enters the page's first item, not whatever sits nearest the
            // rail's row: the camera page's QR action is above the rail item, so a geometric
            // focus search skipped it for the "Show alerts" chips. Every page hands the same
            // requester to its first focusable control.
            val contentFocus = remember { FocusRequester() }
            val scroll = rememberScrollState()
            val scope = rememberCoroutineScope()
            // The phone page has no control on the right: Right stays on the rail.
            val contentFocusable = page != SettingsPage.Phone
            // Focus waits for the sheet to settle, then goes to the rail (or to Hidden Apps).
            LaunchedEffect(visible, settled, focusTarget) {
                if (!visible || !settled) return@LaunchedEffect
                if (focusTarget == WallpaperFocus.HiddenApps) {
                    if (page != SettingsPage.Home) page = SettingsPage.Home
                    withFrameNanos { }
                    withFrameNanos { }
                    runCatching { hiddenAppsFocus.requestFocus() }
                } else {
                    withFrameNanos { }
                    runCatching { railFocus.requestFocus() }
                }
            }
            LaunchedEffect(page) { scroll.scrollTo(0) }
            SettingsRail(
                page, onSelect = { page = it }, selectedFocus = railFocus,
                contentFocus = if (contentFocusable) contentFocus else null,
                cancelRight = !contentFocusable,
            )
            Spacer(Modifier.width(24.dp))
            // The page title stays put while the settings scroll: once the first row has focus,
            // there is nothing above it to focus, so the title could not be brought back into
            // view after reading further down.
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (page != SettingsPage.Phone) {
                    BasicText(stringResource(page.title), style = Type.Title)
                    Spacer(Modifier.height(10.dp))
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).latestBringIntoView(scroll)) {
                    // Headroom for the focused first row/card growing a little at the top edge.
                    Spacer(Modifier.height(8.dp))
                    CompositionLocalProvider(LocalRailFocus provides railFocus) {
                        when (page) {
                            SettingsPage.Wallpaper -> WallpaperSettings(
                                onAddFromPhone = {
                                    qrFromAddCard = true
                                    showPhoneQr = true
                                },
                                addFocus = addFromPhoneFocus,
                                firstFocus = contentFocus,
                            )
                            SettingsPage.Home -> HomeSettings(hiddenCount, hiddenAppsFocus, onHiddenApps, onHomeLock, contentFocus)
                            SettingsPage.Cameras -> CamerasSettings(contentFocus)
                            SettingsPage.Screensaver -> ScreensaverSettings(onStartScreensaver, contentFocus)
                            SettingsPage.Weather -> WeatherSettings(contentFocus)
                            SettingsPage.Parents -> ParentsSettings(onPin, onKids, contentFocus)
                            SettingsPage.About -> AboutSettings(homeStatus, onUpdate, onOpen, scroll, scope, contentFocus)
                            SettingsPage.Phone -> PhoneSettings()
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        // The first opening composed the sheet and gave the GPU its pictures, glyphs and shaders
        // for the first time: frames of 250 and 316 ms, 1.16 s for the slide-in, against about
        // 140 ms at worst on later openings (Xiaomi MiTV-MFTR0). Drawn once at 1% while Home is
        // idle, without focus (HomeScreen, as Control Center), the first opening is like the next.
        if (warm && !visible) Box(Modifier.graphicsLayer { alpha = 0.01f }) { sheet(false) }
        AnimatedVisibility(
            visibleState = shown,
            enter = fadeIn(tween(200, easing = Motion.EaseOut)) + slideInVertically(tween(380, easing = Motion.Drawer)) { it / 3 },
            exit = fadeOut(tween(160, easing = Motion.EaseOut)) + slideOutVertically(tween(200, easing = Motion.EaseOut)) { it / 4 },
        ) {
            sheet(true)
        }
    }

    PhoneQrDialog(
        visible = visible && showPhoneQr,
        tab = "looks",
        title = stringResource(R.string.phone_qr_wallpaper_title),
        body = stringResource(R.string.phone_qr_wallpaper_body),
        onClose = { showPhoneQr = false },
    )
}


@Composable
private fun WallpaperSettings(onAddFromPhone: () -> Unit, addFocus: FocusRequester, firstFocus: FocusRequester) {
    WallpaperGrid(onAddFromPhone, addFocus, firstFocus)
    // Only for the owner's videos: whether keys stop them. The aerial films always move.
    if (Wallpapers.isVideo()) Group { note ->
        Choices(
            R.string.st_play, stringResource(R.string.st_play_hint), note,
            listOf(false to R.string.st_play_still, true to R.string.st_play_always),
            AerialSettings.wallpaperAlwaysMoves, AerialSettings::chooseWallpaperAlwaysMoves, first = true,
        )
    }
    // Only for "My Photos, in turn": how often the next photo comes (issue #1314).
    if (Wallpapers.selectedId == Wallpapers.ROTATE_PHOTOS) Group { note ->
        Choices(
            R.string.st_photo_every, stringResource(R.string.st_photo_every_hint), note,
            AerialSettings.PHOTO_MINUTES.map { m ->
                m to when {
                    m >= AerialSettings.DAY_MINUTES -> stringResource(R.string.st_photo_every_day)
                    m >= 60 -> stringResource(R.string.kids_h, m / 60)
                    else -> stringResource(R.string.kids_m, m)
                }
            },
            AerialSettings.photoMinutes, { AerialSettings.choosePhotoMinutes(it); Wallpapers.rotateIfDue() }, first = true,
        )
    }
}

@Composable
private fun HomeSettings(
    hiddenCount: Int,
    hiddenAppsFocus: FocusRequester,
    onHiddenApps: () -> Unit,
    onHomeLock: (Boolean) -> Unit,
    firstFocus: FocusRequester,
) {
    // What is on Home and where; then the clock; then how the remote feels.
    Group { note ->
        Choices(
            R.string.st_layout, stringResource(R.string.st_home_layout_hint), note,
            listOf(true to R.string.st_home_one_row, false to R.string.st_home_standard),
            AerialSettings.oneRowHome, AerialSettings::chooseOneRowHome, first = true,
            focusRequester = firstFocus,
        )
        // Two rows show the second row whole; only one row has a peek to hide.
        if (AerialSettings.oneRowHome) Choices(
            R.string.st_peek, stringResource(R.string.st_peek_hint), note,
            listOf(true to R.string.st_peek_show, false to R.string.st_peek_hide),
            AerialSettings.peekNextRow, AerialSettings::choosePeekNextRow,
        )
        Choices(
            R.string.st_columns, stringResource(R.string.st_columns_hint), note,
            AerialSettings.HOME_COLUMNS.map { it to it.toString() },
            AerialSettings.homeColumns, AerialSettings::chooseHomeColumns,
        )
        Choices(
            R.string.st_plate, stringResource(R.string.st_plate_hint), note,
            listOf(true to R.string.st_plate_glass, false to R.string.st_plate_none),
            AerialSettings.homePlate, AerialSettings::chooseHomePlate,
        )
        Choices(
            R.string.st_names, stringResource(R.string.st_names_hint), note,
            listOf(false to R.string.st_names_focused, true to R.string.st_names_all),
            AerialSettings.showAllNames, AerialSettings::chooseShowAllNames,
        )
        // Apps taken off Home are kept with the rest of how Home looks.
        SettingRow(R.string.st_hidden_apps, stringResource(R.string.st_hidden_apps_hint), note) {
            ActionChip(
                if (hiddenCount == 0) stringResource(R.string.st_hidden_none) else stringResource(R.string.st_hidden_count, hiddenCount),
                Glyph.ChevronRight,
                onHiddenApps,
                focusRequester = hiddenAppsFocus,
            )
        }
        Choices(
            R.string.st_home_lock, stringResource(R.string.st_home_lock_hint), note,
            listOf(false to R.string.st_off, true to R.string.st_on),
            AerialSettings.homeLocked, onHomeLock,
        )
    }
    Spacer(Modifier.height(10.dp))
    Group { note ->
        Choices(
            R.string.st_clock, stringResource(R.string.st_clock_hint), note,
            listOf(false to R.string.st_clock_left, true to R.string.st_clock_right),
            AerialSettings.clockRight, AerialSettings::chooseClockRight, first = true,
        )
        Choices(
            R.string.st_clock_size, stringResource(R.string.st_clock_size_hint), note,
            listOf(false to R.string.st_clock_small, true to R.string.st_clock_large),
            AerialSettings.largeClock, AerialSettings::chooseLargeClock,
        )
        Choices(
            R.string.st_clock_hours, stringResource(R.string.st_clock_hours_hint), note,
            listOf(ClockHours.System to R.string.st_clock_hours_system, ClockHours.H24 to R.string.st_clock_hours_24, ClockHours.H12 to R.string.st_clock_hours_12),
            AerialSettings.clockHours, AerialSettings::chooseClockHours,
        )
        Choices(
            R.string.wp_weather, null, note,
            listOf(true to R.string.st_on, false to R.string.st_off),
            AerialSettings.showWeather, AerialSettings::chooseShowWeather,
        )
    }
    Spacer(Modifier.height(10.dp))
    Group { note ->
        Choices(
            R.string.st_focus_style, null, note,
            listOf(FocusStyle.HighContrast to R.string.st_focus_high, FocusStyle.Standard to R.string.st_focus_standard),
            AerialSettings.focusStyle, AerialSettings::chooseFocusStyle, first = true,
            hintOf = { stringResource(if (it == FocusStyle.HighContrast) R.string.st_focus_high_hint else R.string.st_focus_standard_hint) },
        )
        Choices(
            R.string.st_sounds, null, note,
            listOf(UiSounds.Tv to R.string.st_sounds_tv, UiSounds.Aerial to R.string.st_sounds_aerial, UiSounds.Off to R.string.st_off),
            AerialSettings.uiSounds, { AerialSettings.chooseUiSounds(it); Sounds.prepare() },
            hintOf = {
                when (it) {
                    UiSounds.Tv -> stringResource(R.string.st_sounds_tv_hint)
                    UiSounds.Aerial -> stringResource(R.string.st_sounds_hint)
                    UiSounds.Off -> null
                }
            },
        )
        Choices(
            R.string.st_effects, null, note,
            listOf(Effects.Auto to R.string.st_effects_auto, Effects.Full to R.string.st_effects_full, Effects.Lite to R.string.st_effects_lite),
            AerialSettings.effects, AerialSettings::chooseEffects,
            hintOf = {
                stringResource(
                    if (it == Effects.Auto && AerialSettings.lowEnd) R.string.st_effects_auto_lite_hint
                    else R.string.st_effects_hint,
                )
            },
        )
    }
}

@Composable
private fun ScreensaverSettings(onStartScreensaver: () -> Unit, firstFocus: FocusRequester) {
    val context = LocalContext.current
    Group { note ->
        // The note is the focused chip's (the chosen one's on "Start Now"), issue #1782.
        var focusedMode by remember { mutableStateOf<ScreensaverMode?>(null) }
        val mode = focusedMode ?: Wallpapers.screensaver
        // Whether Aerial is the TV's screensaver is a system setting: read it again
        // when the owner comes back from the TV's page.
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var tvIsAerial by remember { mutableStateOf(SystemScreensaver.isAerials(context)) }
        var tvOwnsTiming by remember { mutableStateOf(SystemScreensaver.systemOwnsTiming(context)) }
        // A configured system saver, or a TV that offers a saver page: either way the TV owns the
        // screensaver and Aerial only supplies its content. No saver at all keeps Aerial's modes.
        val hasPicker = remember {
            SystemScreensaver.hasSystemSaver(context) || SystemScreensaver.hasSaverPicker(context)
        }
        var saverLabel by remember { mutableStateOf(SystemScreensaver.currentLabel(context)) }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    tvIsAerial = SystemScreensaver.isAerials(context)
                    tvOwnsTiming = SystemScreensaver.systemOwnsTiming(context)
                    saverLabel = SystemScreensaver.currentLabel(context)
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        // The TV's screen saver is the one that starts; Aerial only supplies its content while
        // it is the chosen saver. A TV without a saver page keeps Aerial's own timer and modes.
        if (hasPicker) SettingRow(
            R.string.ss_system_saver,
            stringResource(if (tvIsAerial) R.string.ss_shown_by_on else R.string.ss_system_saver_hint),
            note, first = true,
        ) {
            ActionChip(
                saverLabel ?: stringResource(R.string.ss_system_saver_unset),
                Glyph.ChevronRight,
                onClick = {
                    val page = SystemScreensaver.settingsIntent(context)
                        ?: Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    SystemProbe.startSettingsIntent(context, page)
                },
                focusRequester = firstFocus,
            )
        }
        if (hasPicker && !tvIsAerial) {
            BasicText(
                stringResource(R.string.ss_choose_aerial),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp),
            )
        } else {
            SettingRow(
                R.string.ss_kind,
                when {
                    mode == ScreensaverMode.Videos -> stringResource(R.string.ss_videos_hint)
                    mode == ScreensaverMode.Sleep -> stringResource(R.string.ss_sleep_hint)
                    AerialSettings.backStartsScreensaver -> stringResource(R.string.ss_back_hint)
                    else -> null
                },
                note, first = !hasPicker,
            ) {
                ScreensaverChoice(
                    onStartScreensaver,
                    contentEnabled = true,
                    systemTiming = tvOwnsTiming,
                    onFocusMode = { focusedMode = it },
                    firstFocus = if (!hasPicker) firstFocus else null,
                )
            }
            // Only the qualities this TV can play; a 1080p-only TV has nothing to choose.
            val qualities = remember { AerialFormats.supported(context) }
            if (qualities.size > 1) {
                // The films kept on the TV (AerialSet, AerialStream): how many, how much
                // space at most, and how they change. In place of the quality's own note,
                // as a note shows two lines at most.
                val keeps = stringResource(
                    R.string.ss_aerial_keeps,
                    remember { android.text.format.Formatter.formatShortFileSize(context, AerialStream.keepLimit(context)) },
                    AerialSet.MAX,
                )
                Choices(
                    R.string.ss_quality, keeps, note,
                    listOf(AerialQuality.Auto to R.string.ss_quality_auto, AerialQuality.Hd to R.string.ss_quality_hd) +
                        listOf(AerialQuality.Uhd to R.string.ss_quality_uhd, AerialQuality.DolbyVision to R.string.ss_quality_dv)
                            .filter { it.first in qualities },
                    AerialSettings.aerialQuality, AerialSettings::chooseAerialQuality,
                )
            }
            // The clock screensaver is its clock, and the others show none.
            if (Wallpapers.screensaver == ScreensaverMode.Aerial || Wallpapers.screensaver == ScreensaverMode.Photos) Choices(
                R.string.ss_show_time, stringResource(R.string.ss_show_time_hint), note,
                listOf(true to R.string.st_on, false to R.string.st_off),
                AerialSettings.screensaverClock, AerialSettings::chooseScreensaverClock,
            )
            if (Wallpapers.screensaver == ScreensaverMode.Aerial || Wallpapers.screensaver == ScreensaverMode.Photos) Choices(
                R.string.ss_show_caption, stringResource(R.string.ss_show_caption_hint), note,
                listOf(true to R.string.st_on, false to R.string.st_off),
                AerialSettings.screensaverCaption, AerialSettings::chooseScreensaverCaption,
            )
            // The TV's own page sets the time while it shows Aerial; Aerial's timer would
            // only start it early (see MainActivity.restartIdleTimer).
            if (!tvOwnsTiming) Choices(
                R.string.ss_delay, null, note,
                AerialSettings.screensaverChoices.map {
                    it to if (it == AerialSettings.NEVER) stringResource(R.string.ss_never) else stringResource(R.string.ss_minutes, it)
                },
                AerialSettings.screensaverMinutes, AerialSettings::chooseScreensaverMinutes,
            )
            Choices(
                R.string.ss_back, stringResource(R.string.ss_back_choice_hint), note,
                listOf(true to R.string.ss_back_on, false to R.string.ss_back_off),
                AerialSettings.backStartsScreensaver, AerialSettings::chooseBackStartsScreensaver,
            )
        }
    }
}

@Composable
private fun WeatherSettings(firstFocus: FocusRequester) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entering by remember { mutableStateOf(false) }
    Group(stringResource(if (Weather.chosen) R.string.wp_weather_chosen else R.string.wp_weather_guessed)) { note ->
        SettingRow(R.string.wp_weather_city, null, note, first = true) { WeatherValue() }
        SettingRow(R.string.weather_city_set, stringResource(R.string.weather_city_hint), note) {
            ActionChip(stringResource(R.string.weather_city_set), Glyph.ChevronRight, onClick = { entering = true }, focusRequester = firstFocus)
        }
        if (Weather.chosen) SettingRow(R.string.weather_auto, null, note) {
            ActionChip(stringResource(R.string.weather_auto), Glyph.Globe, onClick = {
                Weather.useNetworkLocation()
                // The row goes away with the fixed city: return focus to the row that stays.
                scope.launch {
                    withFrameNanos { }
                    withFrameNanos { }
                    runCatching { firstFocus.requestFocus() }
                }
            })
        }
    }
    if (entering) WeatherCityDialog(
        onDismiss = { entering = false },
        onSubmit = { name ->
            scope.launch {
                val found = Weather.choose(name)
                entering = false
                Toast.makeText(
                    context,
                    if (found) context.getString(R.string.weather_city_saved, Weather.place ?: name) else context.getString(R.string.weather_city_none),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
    )
}

/** A TV keyboard for naming the weather city; the phone page has the same lookup. */
@Composable
private fun WeatherCityDialog(onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .width(520.dp)
                .smoothBackground(Palette.Glass, 22.dp)
                .smoothBorder(1.dp, Palette.Hairline, 22.dp)
                .padding(24.dp),
        ) {
            BasicText(stringResource(R.string.weather_city_title), style = Type.Headline)
            Spacer(Modifier.height(16.dp))
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                textStyle = Type.Body.copy(color = Palette.Label),
                cursorBrush = SolidColor(Palette.Focus),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (value.isNotBlank()) onSubmit(value.trim()) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .smoothBackground(Palette.FillStrong, 12.dp)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .focusRequester(focus),
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionChip(stringResource(R.string.files_cancel), Glyph.ChevronLeft, onClick = onDismiss)
                ActionChip(stringResource(R.string.weather_city_set), Glyph.Check, onClick = {
                    if (value.isNotBlank()) onSubmit(value.trim())
                })
            }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
}

@Composable
private fun CamerasSettings(firstFocus: FocusRequester) {
    val context = LocalContext.current
    // Both Xiaomi sessions are set up from the TV's own QR page: one code for the live view,
    // one for alerts. The phone page stays a separate entry, not a step in the camera flow.
    // The stores are reread when the owner comes back from that page, and when the phone page
    // changes them while this sheet stays open (CameraAuthState).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var statusTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) statusTick++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val authVersion = CameraAuthState.version
    val camerasVersion = CameraAlertConfig.version
    val miHome = remember(statusTick, authVersion) { MiHomeAuthStore.load(context) }
    val miHomeReauth = remember(statusTick, authVersion) { MiHomeAuthStore.needsReauth(context) }
    val alertAuth = remember(statusTick, authVersion) { MqttAuthStore.load(context) }
    val miHomeReady = miHome != null && !miHomeReauth
    val alertReady = alertAuth.authorized && !alertAuth.needsReauth
    val cameras = remember(camerasVersion) { CameraAlertConfig.cameras(context) }
    Group { note ->
        SettingRow(
            R.string.cam_status_title,
            stringResource(R.string.cam_login_qr_hint),
            note,
            first = true,
        ) {
            when {
                // Even when both are signed in the row keeps its QR action, so it stays a focus
                // target: Up from the camera list brings the whole top card back into view.
                miHomeReady && alertReady -> SignedInRow(R.string.cam_status_both, firstFocus)
                miHomeReady -> SignedInRow(R.string.cam_status_mihome_only, firstFocus)
                alertReady -> SignedInRow(R.string.cam_status_alerts_only, firstFocus)
                miHomeReauth || alertAuth.needsReauth -> SignedInRow(R.string.cam_status_reauth, firstFocus)
                else -> CameraQrChip(firstFocus)
            }
        }
    }
    // The reminder switch comes first, then one tab per camera for the events that camera can
    // actually raise (multi-select chips), then the settings shared by every popup.
    Group { note ->
        Choices(
            R.string.cam_enable, stringResource(R.string.cam_enable_hint), note,
            listOf(false to R.string.st_off, true to R.string.st_on),
            AerialSettings.cameraAlerts, AerialSettings::chooseCameraAlerts,
            first = true,
        )
    }
    if (AerialSettings.cameraAlerts) {
        if (cameras.isNotEmpty()) {
            Group(stringResource(R.string.cam_sources_hint)) { note ->
                CameraAlertFeatures(context, cameras, note)
            }
        }
        Group { note ->
            Choices(
                R.string.cam_popup_duration, null, note,
                listOf(10, 15, 25, 40).map { it to stringResource(R.string.cam_seconds, it) },
                CameraAlertPrefs.popupSeconds, { CameraAlertPrefs.setPopupSeconds(context, it) },
                first = true,
            )
            Choices(
                R.string.cam_size, null, note,
                listOf(
                    "small" to R.string.cam_size_small,
                    "medium" to R.string.cam_size_medium,
                    "large" to R.string.cam_size_large,
                ),
                CameraAlertPrefs.popupSize, { CameraAlertPrefs.setPopupSize(context, it) },
            )
            Choices(
                R.string.cam_corner, null, note,
                listOf(
                    "bottom_end" to R.string.cam_corner_bottom_end,
                    "bottom_start" to R.string.cam_corner_bottom_start,
                    "top_end" to R.string.cam_corner_top_end,
                    "top_start" to R.string.cam_corner_top_start,
                ),
                CameraAlertPrefs.corner, { CameraAlertPrefs.setCorner(context, it) },
            )
            Choices(
                R.string.cam_sound, null, note,
                listOf(false to R.string.st_off, true to R.string.st_on),
                CameraAlertPrefs.sound, { CameraAlertPrefs.setSound(context, it) },
            )
            Choices(
                R.string.cam_cooldown, null, note,
                listOf(0 to stringResource(R.string.st_off)) +
                    listOf(30, 60, 120, 300).map { it to stringResource(R.string.cam_seconds, it) },
                CameraAlertPrefs.cooldownSeconds, { CameraAlertPrefs.setCooldownSeconds(context, it) },
            )
        }
    }
    // The camera page itself: one or several live previews, which one opens full screen first,
    // and how the grid arranges and hides cameras. Moving and hiding also live in the grid itself.
    if (cameras.isNotEmpty()) Group { note ->
        Choices(
            R.string.cam_decode_fullscreen, stringResource(R.string.cam_decode_fullscreen_hint), note,
            listOf(true to R.string.cam_decode_software, false to R.string.cam_decode_hardware),
            CameraAlertPrefs.fullscreenSoftware(context), { CameraAlertPrefs.setFullscreenSoftware(context, it) },
            first = true,
        )
        Choices(
            R.string.cam_decode_grid, stringResource(R.string.cam_decode_grid_hint), note,
            listOf(true to R.string.cam_decode_software, false to R.string.cam_decode_hardware),
            CameraAlertPrefs.gridSoftware(context), { CameraAlertPrefs.setGridSoftware(context, it) },
        )
        Choices(
            R.string.cam_grid_multi, stringResource(R.string.cam_grid_multi_hint), note,
            listOf(false to R.string.st_off, true to R.string.st_on),
            CameraAlertPrefs.gridMulti(context), { CameraAlertPrefs.setGridMulti(context, it) },
        )
        CameraChipChoice(
            title = R.string.cam_default_fullscreen,
            hint = R.string.cam_default_fullscreen_hint,
            noneLabel = R.string.cam_grid,
            cameras = cameras,
            current = CameraAlertPrefs.fullscreenCamera(context),
            onChoose = { CameraAlertPrefs.setFullscreenCamera(context, it) },
            note = note,
        )
        CameraChipMultiChoice(
            title = R.string.cam_hidden_cameras,
            hint = R.string.cam_hidden_cameras_hint,
            cameras = cameras,
            selected = CameraAlertPrefs.hiddenCameras(context),
            onToggle = { did -> CameraAlertPrefs.setCameraHidden(context, did, did !in CameraAlertPrefs.hiddenCameras(context)) },
            note = note,
        )
    }
}

/** A camera list whose long names wrap onto another line instead of hiding the label. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CameraChipChoice(
    title: Int,
    hint: Int,
    noneLabel: Int,
    cameras: List<CameraDevice>,
    current: String,
    onChoose: (String) -> Unit,
    note: (String?) -> Unit,
    first: Boolean = false,
) {
    val hintText = stringResource(hint)
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) note(hintText) }
    if (!first) Box(Modifier.padding(start = 18.dp).fillMaxWidth().height(1.dp).background(Palette.Hairline))
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
            .onFocusChanged {
                if (it.hasFocus && !focused) note(hintText)
                focused = it.hasFocus
            },
    ) {
        BasicText(stringResource(title), style = Type.Body, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        val options = listOf("" to stringResource(noneLabel)) +
            cameras.map { it.did to it.name.ifBlank { it.did } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            options.forEachIndexed { index, (value, label) ->
                Chip(
                    label,
                    on = current == value,
                    rowStart = index == 0,
                    rowEnd = index == options.lastIndex,
                ) { onChoose(value) }
            }
        }
    }
}

/** Multi-select variant of [CameraChipChoice]: each camera is a toggle pill. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CameraChipMultiChoice(
    title: Int,
    hint: Int,
    cameras: List<CameraDevice>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    note: (String?) -> Unit,
    first: Boolean = false,
) {
    val hintText = stringResource(hint)
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) note(hintText) }
    if (!first) Box(Modifier.padding(start = 18.dp).fillMaxWidth().height(1.dp).background(Palette.Hairline))
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
            .onFocusChanged {
                if (it.hasFocus && !focused) note(hintText)
                focused = it.hasFocus
            },
    ) {
        BasicText(stringResource(title), style = Type.Body, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            cameras.forEachIndexed { index, camera ->
                val did = camera.did
                Chip(
                    camera.name.ifBlank { did },
                    on = did in selected,
                    rowStart = index == 0,
                    rowEnd = index == cameras.lastIndex,
                ) { onToggle(did) }
            }
        }
    }
}

/** A read-only value at the right of a setting row, like [WeatherValue]. */
@Composable
private fun StatusValue(text: String) {
    BasicText(
        text,
        style = Type.Body.copy(color = Palette.SecondaryLabel),
        modifier = Modifier.padding(end = 8.dp),
        maxLines = 1,
    )
}

/** One half of the sign-in done: show it next to the QR action that finishes the other half. */
@Composable
private fun SignedInRow(label: Int, firstFocus: FocusRequester) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusValue(stringResource(label))
        CameraQrChip(firstFocus)
    }
}

/** The only sign-in entry: the QR page asks for Mi Home and alert authorization. */
@Composable
private fun CameraQrChip(focusRequester: FocusRequester? = null) {
    val context = LocalContext.current
    ActionChip(
        stringResource(R.string.cam_login_qr_action),
        Glyph.ChevronRight,
        onClick = {
            runCatching {
                context.startActivity(
                    Intent().setClassName(context.packageName, "app.orchard.tv.camera.CameraQrLoginActivity"),
                )
            }
        },
        focusRequester = focusRequester,
    )
}

/**
 * Camera tabs with the events that camera model can actually raise. Each event is a toggle pill;
 * ticking none leaves that camera quiet (and clears its overall alert flag for the phone page).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CameraAlertFeatures(
    context: Context,
    cameras: List<CameraDevice>,
    note: (String?) -> Unit,
) {
    val hintText = stringResource(R.string.cam_sources_hint)
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) note(hintText) }
    var selectedDid by remember { mutableStateOf(cameras.firstOrNull()?.did.orEmpty()) }
    LaunchedEffect(cameras) {
        if (cameras.none { it.did == selectedDid }) selectedDid = cameras.firstOrNull()?.did.orEmpty()
    }
    // The auto-fetched catalog may not have an unfamiliar model yet; fetch it once in the
    // background and recompose when the event list changes.
    var catalogTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(cameras) {
        runCatching {
            withContext(Dispatchers.IO) { CameraEventCatalog.refresh(context, cameras.map { it.model }) }
        }
        catalogTick++
    }
    val catalog = remember(catalogTick) { CameraEventCatalog.load(context) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
            .onFocusChanged {
                if (it.hasFocus && !focused) note(hintText)
                focused = it.hasFocus
            },
    ) {
        BasicText(stringResource(R.string.cam_sources), style = Type.Body, maxLines = 1)
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            cameras.forEachIndexed { index, camera ->
                AlertCameraTab(
                    label = camera.name.ifBlank { camera.did },
                    selected = camera.did == selectedDid,
                    rowStart = index == 0,
                    rowEnd = index == cameras.lastIndex,
                ) { selectedDid = camera.did }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Hairline))
        val camera = cameras.firstOrNull { it.did == selectedDid } ?: cameras.first()
        val modelKinds = catalog.kindsFor(camera.model)
        val kinds = if (modelKinds.isNullOrEmpty()) CameraEventKind.entries else modelKinds
        val enabled = CameraAlertPrefs.kindsFor(context, camera)
        Spacer(Modifier.height(14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            kinds.forEachIndexed { index, kind ->
                val on = kind in enabled
                Chip(
                    stringResource(eventLabelRes(kind)),
                    on = on,
                    rowStart = index == 0,
                    rowEnd = index == kinds.lastIndex,
                ) {
                    val next = if (on) enabled - kind else enabled + kind
                    CameraAlertPrefs.setKindsFor(context, camera.did, next)
                    CameraAlertConfig.save(
                        context,
                        CameraAlertConfig.cameras(context).map {
                            if (it.did == camera.did) it.copy(alerts = next.isNotEmpty()) else it
                        },
                    )
                }
            }
        }
    }
}

/**
 * One tab in the camera underline bar: the selected tab keeps a white label and a short white
 * bar underneath when focus moves down to the event chips; focus itself is the usual near-white
 * plate around the label.
 */
@Composable
private fun AlertCameraTab(
    label: String,
    selected: Boolean,
    rowStart: Boolean,
    rowEnd: Boolean,
    onClick: () -> Unit,
) {
    val rail = LocalRailFocus.current
    Pressable(
        onClick = onClick,
        focusedScale = 1.06f,
        modifier = Modifier.focusProperties {
            if (rowStart) left = rail ?: FocusRequester.Cancel
            if (rowEnd) right = FocusRequester.Cancel
        },
    ) { state ->
        val plate by animateColorAsState(
            if (state.focused) Palette.Focus else Color.Transparent,
            tween(140, easing = Motion.EaseOut),
            label = "alert-tab-plate",
        )
        val indicator by animateColorAsState(
            if (selected) Palette.Label else Color.Transparent,
            tween(140, easing = Motion.EaseOut),
            label = "alert-tab-indicator",
        )
        val fg = when {
            state.focused -> Palette.OnFocus
            selected -> Palette.Label
            else -> Palette.SecondaryLabel
        }
        Column(
            Modifier.drawBehind {
                if (indicator.alpha > 0f) {
                    val inset = 12.dp.toPx()
                    val thickness = 3.dp.toPx()
                    drawRoundRect(
                        color = indicator,
                        topLeft = Offset(inset, size.height - thickness),
                        size = Size(size.width - inset * 2, thickness),
                        cornerRadius = CornerRadius(thickness / 2, thickness / 2),
                    )
                }
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .drawBehind { drawRect(plate) }
                    .height(38.dp)
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(label, style = Type.Body.copy(color = fg), maxLines = 1)
            }
            Spacer(Modifier.height(4.dp))
            Spacer(Modifier.height(3.dp))
        }
    }
}

private fun eventLabelRes(kind: CameraEventKind): Int = when (kind) {
    CameraEventKind.BabyCry -> R.string.cam_event_baby_cry
    CameraEventKind.Motion -> R.string.cam_event_motion
    CameraEventKind.Person -> R.string.cam_event_person
    CameraEventKind.LoudSound -> R.string.cam_event_loud
    CameraEventKind.Pet -> R.string.cam_event_pet
    CameraEventKind.Doorbell -> R.string.cam_event_doorbell
    CameraEventKind.SomeoneAtDoor -> R.string.cam_event_at_door
    CameraEventKind.SomeonePassedBy -> R.string.cam_event_passed_by
    CameraEventKind.Tamper -> R.string.cam_event_tamper
}

@Composable
private fun ParentsSettings(onPin: (Boolean) -> Unit, onKids: () -> Unit, firstFocus: FocusRequester) {
    // One row says what it is; a title over it would only repeat it.
    Group(stringResource(R.string.st_pin_hint)) { note ->
        SettingRow(R.string.st_pin, null, note, first = true) {
            // No scroll of its own here: About sits below now, and a scroll to the
            // bottom after the focus's own made the sheet jump on every Up (#1606).
            PinChoice(onPin, firstFocus)
        }
        SettingRow(R.string.st_kids, stringResource(R.string.st_kids_hint), note) {
            ActionChip(
                when {
                    !Restricted.enabled -> stringResource(R.string.st_off)
                    Restricted.kind == RestrictedKind.Kids -> stringResource(R.string.kids_kind_kids)
                    else -> stringResource(R.string.kids_kind_elders)
                },
                Glyph.ChevronRight,
                onKids,
            )
        }
    }
}

@Composable
private fun AboutSettings(
    homeStatus: HomeStatus,
    onUpdate: () -> Unit,
    onOpen: (Intent) -> Unit,
    scroll: ScrollState,
    scope: CoroutineScope,
    firstFocus: FocusRequester,
) {
    val context = LocalContext.current
    // About Aerial, last (issue #1606): Control Center shows only a new version.
    Group(stringResource(R.string.cc_about_version, Updates.current) + " · " + BuildConfig.FLAVOR) { note ->
        val latest = Updates.available
        SettingRow(R.string.cc_about_update, null, note, first = true) {
            // Now the last row that takes focus: bring the note under it into view too.
            Box(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { scroll.animateScrollTo(scroll.maxValue) } }) {
                ActionChip(
                    latest?.let { stringResource(R.string.cc_update_to, it) } ?: stringResource(R.string.cc_about_latest),
                    Glyph.ChevronRight,
                    // Nothing newer known: look again now.
                    onClick = { if (latest != null) onUpdate() else Updates.checkIfStale(force = true) },
                    focusRequester = firstFocus,
                )
            }
        }
        if (homeStatus == HomeStatus.NotDefault) {
            // The reminder used to be a dead row; now it takes the viewer to the TV's Home picker.
            SettingRow(R.string.cc_home_not_default, stringResource(R.string.cc_setup_body), note) {
                ActionChip(stringResource(R.string.cc_setup_home), Glyph.ChevronRight, onClick = {
                    onOpen(homePickerIntent(context))
                })
            }
        } else {
            val (dot, label) = when (homeStatus) {
                HomeStatus.Default -> Palette.Green to R.string.cc_home_default
                HomeStatus.Guarded -> Palette.Green to R.string.cc_home_guarded
                else -> Palette.Orange to R.string.cc_home_not_default
            }
            // Not a control: shown as a row of the group, without focus.
            Box(Modifier.padding(start = 18.dp).fillMaxWidth().height(1.dp).background(Palette.Hairline))
            Row(Modifier.fillMaxWidth().height(58.dp).padding(start = 18.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(stringResource(label), style = Type.Body, modifier = Modifier.weight(1f), maxLines = 1)
                Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            }
        }
    }
}

/** The TV's Home picker; the role dialog where the settings page is missing (Android 10+). */
private fun homePickerIntent(context: Context): Intent {
    SystemProbe.homeSettingsIntent(context)?.let { return it }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roles = context.getSystemService(RoleManager::class.java)
        if (roles?.isRoleAvailable(RoleManager.ROLE_HOME) == true) {
            return roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
        }
    }
    return Intent(Settings.ACTION_SETTINGS)
}

@Composable
private fun PhoneSettings() {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PhoneQr(
            tab = "home",
            title = stringResource(R.string.wp_phone_title),
            body = stringResource(R.string.wp_phone_body),
        )
    }
}

private val LocalRailFocus = staticCompositionLocalOf<FocusRequester?> { null }

private enum class SettingsPage(val title: Int) {
    Wallpaper(R.string.wp_wallpaper),
    Home(R.string.st_home_layout),
    Cameras(R.string.cam_title),
    Screensaver(R.string.wp_screensaver),
    Weather(R.string.wp_weather),
    Parents(R.string.st_parents),
    About(R.string.cc_about),
    Phone(R.string.st_phone),
}

@Composable
private fun SettingsRail(
    page: SettingsPage,
    onSelect: (SettingsPage) -> Unit,
    selectedFocus: FocusRequester,
    contentFocus: FocusRequester? = null,
    cancelRight: Boolean = false,
) {
    val categories = buildList {
        add(SettingsPage.Wallpaper)
        add(SettingsPage.Home)
        if (CameraAlerts.supported()) add(SettingsPage.Cameras)
        add(SettingsPage.Screensaver)
        add(SettingsPage.Weather)
        add(SettingsPage.Parents)
        add(SettingsPage.About)
    }
    // The categories scroll; the phone page stays pinned at the bottom. The rail holds more rows
    // than a 360 dp sheet has room for, so without its own scroll the last category sat clipped
    // under the sheet's edge and a finger on the rail could not reach it.
    val railScroll = rememberScrollState()
    Column(Modifier.width(230.dp).fillMaxHeight()) {
        BasicText(stringResource(R.string.wp_title), style = Type.LargeTitle)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.weight(1f).verticalScroll(railScroll)) {
            categories.forEachIndexed { index, item ->
                RailItem(
                    item.title, page == item, if (page == item) selectedFocus else null,
                    upCancel = index == 0, rightFocus = contentFocus, cancelRight = cancelRight,
                ) { onSelect(item) }
                Spacer(Modifier.height(2.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        RailItem(
            R.string.st_phone, page == SettingsPage.Phone,
            if (page == SettingsPage.Phone) selectedFocus else null, downCancel = true,
            rightFocus = contentFocus, cancelRight = cancelRight,
        ) { onSelect(SettingsPage.Phone) }
    }
}

@Composable
private fun RailItem(
    label: Int,
    selected: Boolean,
    focusRequester: FocusRequester?,
    upCancel: Boolean = false,
    downCancel: Boolean = false,
    rightFocus: FocusRequester? = null,
    cancelRight: Boolean = false,
    onClick: () -> Unit,
) {
    Pressable(
        onClick = onClick, focusRequester = focusRequester, focusedScale = 1.0f,
        modifier = Modifier.fillMaxWidth().focusProperties {
            if (upCancel) up = FocusRequester.Cancel
            if (downCancel) down = FocusRequester.Cancel
            if (rightFocus != null) right = rightFocus else if (cancelRight) right = FocusRequester.Cancel
        },
    ) { state ->
        val bg by animateColorAsState(
            when {
                state.focused -> Palette.Focus
                selected -> Palette.FillStrong
                else -> Color.Transparent
            },
            tween(140, easing = Motion.EaseOut), label = "rail-bg",
        )
        val fg = if (state.focused) Palette.OnFocus else Palette.Label
        Row(
            Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(9.dp)).drawBehind { drawRect(bg) }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(stringResource(label), style = Type.Body.copy(color = fg), maxLines = 1, modifier = Modifier.weight(1f))
            if (selected) GlyphIcon(Glyph.Check, fg, 14.dp)
        }
    }
}

/**
 * Every wallpaper in one row, in the order most people want them: the moving aerial, Bing's photo
 * of the day, the owner's own photos, then a few of the built-in pictures and "Follow App". Past
 * daily photos and the rest of the built-ins are left out unless one of them is the current
 * choice. The focused card's note is under the row, as under a group of settings.
 */
@Composable
private fun WallpaperGrid(onAddFromPhone: () -> Unit, addFocus: FocusRequester, firstFocus: FocusRequester) {
    val items = Wallpapers.items
    val selected = Wallpapers.selectedId
    val dailyTitle = stringResource(R.string.wp_daily_latest)
    val rotateTitle = stringResource(R.string.wp_photos_rotate)
    val videosTitle = stringResource(R.string.wp_videos_rotate)
    val list = remember(items, selected, dailyTitle, rotateTitle, videosTitle) {
        val wallpapers = buildList {
            addAll(items.filter { it.kind == WallpaperKind.Live })
            // Each video on its own, and with two or more one card that plays them in turn (#762).
            val videos = items.filter { it.kind == WallpaperKind.Video && it.id != Wallpapers.VIDEOS }
            if (videos.size > 1 || selected == Wallpapers.VIDEOS) add(Wallpaper(Wallpapers.VIDEOS, WallpaperKind.Video, videosTitle))
            addAll(videos)
            if (items.any { it.kind == WallpaperKind.Daily }) add(Wallpaper(Wallpapers.LATEST_DAILY, WallpaperKind.Daily, dailyTitle))
            addAll(items.filter { it.kind == WallpaperKind.Daily && it.id == selected })
            val photos = items.filter { it.kind == WallpaperKind.Photo }
            // With two or more, one card takes turns through all of them, one a day (#27).
            if (photos.size > 1) add(Wallpaper(Wallpapers.ROTATE_PHOTOS, WallpaperKind.Photo, rotateTitle))
            addAll(photos)
            addAll(items.filter { it.kind == WallpaperKind.Builtin && (it.id in Wallpapers.FEATURED_BUILTINS || it.id == selected) })
            addAll(items.filter { it.kind == WallpaperKind.Auto })
            // The inputs' pictures last: a choice for a home with a set-top box, not the usual one.
            addAll(items.filter { it.kind == WallpaperKind.Source })
        }
        // "Add from phone" sits where the owner's photos are, even with none yet: the only card
        // then, or the last one after the photos.
        val at = wallpapers.indexOfFirst {
            it.kind == WallpaperKind.Builtin || it.kind == WallpaperKind.Auto || it.kind == WallpaperKind.Source
        }.let { if (it < 0) wallpapers.size else it }
        ArrayList<Wallpaper?>(wallpapers.size + 1).apply {
            addAll(wallpapers)
            add(at, null)
        }
    }
    val addNote = stringResource(R.string.wp_add_from_phone_note)
    // The rail's Right goes to the first card; the add card keeps its own requester for Back
    // from the phone QR.
    val firstWallpaper = list.firstOrNull { it != null }
    var note by remember { mutableStateOf<String?>(null) }
    // The focused card's note stays above the grid, where it is visible while the focus moves
    // through the rows instead of sitting below the last row.
    Box(Modifier.fillMaxWidth().height(42.dp).padding(start = 4.dp)) {
        note?.let { BasicText(it, style = Type.Caption.copy(color = Palette.TertiaryLabel), maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 18.dp
        val columns = 3
        val cardW = (maxWidth - gap * (columns - 1).toFloat()) / columns
        val cardH = cardW * (94f / 168f)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            list.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { wp ->
                        if (wp == null) {
                            AddPhotoCard(cardW, cardH, addFocus, onAddFromPhone) { note = addNote }
                        } else {
                            val hint = wallpaperNote(wp)
                            WallpaperCard(wp, if (wp === firstWallpaper) firstFocus else null, cardW, cardH, onFocused = { note = hint })
                        }
                    }
                    // Keep the last row's cards the same size as the others.
                    repeat(columns - row.size) { Spacer(Modifier.width(cardW)) }
                }
            }
        }
    }
}

/** What a wallpaper card is, for the note under the row; null where its picture says it all. */
@Composable
private fun wallpaperNote(wp: Wallpaper): String? = when {
    wp.kind == WallpaperKind.Live -> stringResource(R.string.wp_live)
    wp.id == Wallpapers.VIDEOS -> stringResource(R.string.wp_videos_note)
    wp.kind == WallpaperKind.Video -> stringResource(R.string.wp_video_note)
    wp.kind == WallpaperKind.Source -> stringResource(R.string.wp_source_note)
    wp.id == Wallpapers.LATEST_DAILY -> stringResource(R.string.wp_daily_note)
    wp.id == Wallpapers.ROTATE_PHOTOS -> stringResource(R.string.wp_photos_rotate_note)
    wp.kind == WallpaperKind.Photo -> stringResource(R.string.wp_photo_note)
    wp.kind == WallpaperKind.Auto -> stringResource(R.string.wp_auto_note)
    wp.kind == WallpaperKind.Daily -> wp.caption
    else -> null
}

private val CardCorner = 12.dp

@Composable
private fun WallpaperCard(
    wp: Wallpaper,
    focusRequester: FocusRequester?,
    cardW: Dp = 168.dp,
    cardH: Dp = 94.dp,
    onFocused: () -> Unit,
) {
    val selected = Wallpapers.selectedId == wp.id
    // A moving wallpaper's card is made again when the frame it stopped on changes, also while the
    // sheet is open: the film stopped as the sheet opened is decoded seconds later (Xiaomi MiTV-MFTR0).
    val picture = if (wp.kind == WallpaperKind.Live || wp.kind == WallpaperKind.Video) Wallpapers.pictureVersion else 0
    // The picture is cut to the card's continuous outline once, at the size it is drawn, so the
    // card is one image draw and nothing is clipped (see SmoothCorners.kt).
    val density = LocalDensity.current
    val widthPx = with(density) { cardW.roundToPx() }
    val heightPx = with(density) { cardH.roundToPx() }
    val corner = with(density) { CardCorner.toPx() }
    val thumb by produceState<ImageBitmap?>(null, wp.id, Wallpapers.items, picture, widthPx, heightPx) {
        value = withContext(Dispatchers.Default) {
            Wallpapers.thumbnail(wp.id)?.let { smoothCut(it, widthPx, heightPx, corner).asImageBitmap() }
        }
    }
    Pressable(onClick = { Wallpapers.select(wp.id) }, focusRequester = focusRequester, focusedScale = 1.08f) { state ->
        LaunchedEffect(state.focused) { if (state.focused) onFocused() }
        Column(Modifier.width(cardW)) {
            Box(
                Modifier
                    .size(cardW, cardH)
                    .smoothBackground(if (thumb == null) Palette.Fill else Color.Transparent, CardCorner)
                    .smoothBorder(
                        if (state.focused || selected) 3.dp else 1.dp,
                        when {
                            state.focused -> Palette.Focus
                            selected -> Palette.Focus.copy(alpha = 0.55f)
                            else -> Palette.Hairline
                        },
                        CardCorner,
                    ),
            ) {
                thumb?.let {
                    Canvas(Modifier.fillMaxSize()) {
                        drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium)
                    }
                }
                if (selected) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(7.dp).size(22.dp).clip(CircleShape).background(Palette.Focus),
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.Check, Palette.OnFocus, 13.dp) }
                }
                // The aerial wallpaper moves; its card shows the last frame it stopped on.
                if (wp.kind == WallpaperKind.Live || wp.kind == WallpaperKind.Video) {
                    GlyphIcon(Glyph.Play, Color.White, 22.dp, Modifier.align(Alignment.BottomStart).padding(7.dp))
                }
                // An input's picture cannot be copied for a card: its mark over the dark picture.
                if (wp.kind == WallpaperKind.Source) {
                    GlyphIcon(Glyph.Hdmi, Color.White, 34.dp, Modifier.align(Alignment.Center))
                }
            }
            Spacer(Modifier.height(6.dp))
            BasicText(
                wp.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = Type.Caption.copy(color = if (state.focused) Palette.Label else Palette.SecondaryLabel),
            )
        }
    }
}

/**
 * The photo group's last card: a phone with a plus. It opens the QR for the phone page's Wallpaper
 * tab, where photos and screensaver videos are added; without it, a TV with no photos yet has no
 * way to get one.
 */
@Composable
private fun AddPhotoCard(
    cardW: Dp,
    cardH: Dp,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
    onFocused: () -> Unit,
) {
    Pressable(onClick = onClick, focusRequester = focusRequester, focusedScale = 1.08f) { state ->
        LaunchedEffect(state.focused) { if (state.focused) onFocused() }
        Column(Modifier.width(cardW)) {
            Box(
                Modifier
                    .size(cardW, cardH)
                    .smoothBackground(Palette.Fill, CardCorner)
                    .smoothBorder(
                        if (state.focused) 3.dp else 1.dp,
                        if (state.focused) Palette.Focus else Palette.Hairline,
                        CardCorner,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    GlyphIcon(Glyph.Phone, Palette.Label, 44.dp)
                    Box(
                        Modifier.offset(x = 10.dp, y = 8.dp).size(20.dp).clip(CircleShape).background(Palette.Focus),
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.Plus, Palette.OnFocus, 13.dp) }
                }
            }
            Spacer(Modifier.height(6.dp))
            BasicText(
                stringResource(R.string.wp_add_from_phone), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = Type.Caption.copy(color = if (state.focused) Palette.Label else Palette.SecondaryLabel),
            )
        }
    }
}

@Composable
private fun SectionTitle(title: Int) {
    BasicText(stringResource(title), style = Type.Headline, modifier = Modifier.padding(start = 4.dp))
    Spacer(Modifier.height(10.dp))
}

/**
 * A card of setting rows, as in tvOS Settings, with one note under it: the focused row's, or
 * [note] when the row has none or focus is elsewhere. The note keeps two lines of room so the
 * sheet does not shift as focus moves.
 */
@Composable
private fun Group(note: String? = null, rows: @Composable ColumnScope.(note: (String?) -> Unit) -> Unit) {
    var focusedNote by remember { mutableStateOf<String?>(null) }
    var inside by remember { mutableStateOf(false) }
    var height by remember { mutableStateOf(0f) }
    // A focused row asks the sheet to show it from its top down to the group's note: the
    // screensaver's group sits at the sheet's bottom, and showing the row alone (on TV, Compose
    // keeps a focused row about a third down) left the quality's note below the screen. One
    // request, so the sheet scrolls once; a second scroll after the focus's own made the sheet
    // jump back and forth on every press (TCL MT5879).
    val withNote = remember {
        @OptIn(ExperimentalFoundationApi::class)
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect) =
                Rect(localRect.left, localRect.top, localRect.right, maxOf(localRect.bottom, height))
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
        }
    }
    @OptIn(ExperimentalFoundationApi::class)
    Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height.toFloat() }.bringIntoViewResponder(withNote)) {
        Column(
            Modifier
                .fillMaxWidth()
                .smoothBackground(Color.White.copy(alpha = 0.05f), 16.dp)
                .onFocusChanged { inside = it.hasFocus },
        ) { rows { focusedNote = it } }
        Box(Modifier.height(38.dp).padding(start = 16.dp, top = 7.dp)) {
            (if (inside) focusedNote ?: note else note)?.let {
                BasicText(it, style = Type.Caption.copy(color = Palette.TertiaryLabel), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * One row: the setting's name on the left, its control on the right, a hairline above all but the first.
 * The note follows [hint] while the row has focus: a hint that describes one option changes as
 * focus moves along the chips or a chip is chosen (issue #1782: it stayed the one from when the
 * row took focus).
 */
@Composable
private fun SettingRow(label: Int, hint: String?, note: (String?) -> Unit, first: Boolean = false, control: @Composable () -> Unit) {
    SettingRow(stringResource(label), hint, note, first, control)
}

@Composable
private fun SettingRow(label: String, hint: String?, note: (String?) -> Unit, first: Boolean = false, control: @Composable () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused, hint) { if (focused) note(hint) }
    if (!first) Box(Modifier.padding(start = 18.dp).fillMaxWidth().height(1.dp).background(Palette.Hairline))
    Row(
        Modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(start = 18.dp, end = 10.dp)
            .onFocusChanged {
                // At once as well, so the row above's note does not show for a frame under this row.
                if (it.hasFocus && !focused) note(hint)
                focused = it.hasFocus
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, style = Type.Body, modifier = Modifier.weight(1f), maxLines = 1)
        control()
    }
}

/**
 * A row of chips for one of a few values. With [hintOf], the note is the focused chip's (the
 * chosen one's before a chip has focus), not one for the row.
 */
@Composable
private fun <T> Choices(
    label: Int,
    hint: String?,
    note: (String?) -> Unit,
    options: List<Pair<T, Any>>,
    current: T,
    choose: (T) -> Unit,
    first: Boolean = false,
    hintOf: (@Composable (T) -> String?)? = null,
    focusRequester: FocusRequester? = null,
) {
    var focusedValue by remember { mutableStateOf<T?>(null) }
    val rowHint = if (hintOf != null) hintOf(focusedValue ?: current) else hint
    SettingRow(label, rowHint, note, first) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            options.forEachIndexed { index, (value, text) ->
                Chip(
                    if (text is Int) stringResource(text) else text.toString(),
                    on = current == value,
                    onFocused = if (hintOf != null) ({ focusedValue = value }) else null,
                    rowStart = index == 0,
                    rowEnd = index == options.lastIndex,
                    focusRequester = if (index == 0) focusRequester else null,
                ) { choose(value) }
            }
        }
    }
}

/** Parental PIN on or off; either way goes through the PIN pad (issue #10). */
@Composable
private fun PinChoice(onPin: (on: Boolean) -> Unit, focusRequester: FocusRequester? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(false to R.string.st_pin_off, true to R.string.st_pin_on).forEachIndexed { index, (on, label) ->
            Chip(
                stringResource(label), on = AerialSettings.pinSet == on,
                rowStart = index == 0, rowEnd = index == 1,
                focusRequester = if (index == 0) focusRequester else null,
            ) {
                if (AerialSettings.pinSet != on) onPin(on)
            }
        }
    }
}

/** Where the weather is for and what it is now. The city can be set here or on the phone page. */
@Composable
private fun WeatherValue() {
    val w = Weather.now
    val place = Weather.place
    val kind = w?.let {
        stringResource(
            when (it.kind) {
                WeatherKind.Clear -> R.string.wx_clear
                WeatherKind.PartlyCloudy -> R.string.wx_partly_cloudy
                WeatherKind.Cloudy -> R.string.wx_cloudy
                WeatherKind.Fog -> R.string.wx_fog
                WeatherKind.Rain -> R.string.wx_rain
                WeatherKind.Snow -> R.string.wx_snow
                WeatherKind.Thunder -> R.string.wx_thunder
            },
        )
    }
    BasicText(
        if (w != null) listOfNotNull(place, stringResource(R.string.weather_temperature, w.celsius) + " $kind").joinToString(" · ") else stringResource(R.string.wp_weather_none),
        style = Type.Body.copy(color = Palette.SecondaryLabel),
        modifier = Modifier.padding(end = 8.dp),
    )
}

/** A pill to pick one of a few options: a check on the chosen one, white when focused. */
@Composable
private fun Chip(
    label: String,
    on: Boolean,
    onFocused: (() -> Unit)? = null,
    compact: Boolean = false,
    rowStart: Boolean = false,
    rowEnd: Boolean = false,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    val rail = LocalRailFocus.current
    Pressable(
        onClick = { if (enabled) onClick() }, focusRequester = focusRequester, focusedScale = 1.06f,
        modifier = Modifier.focusProperties {
            if (rowStart) left = rail ?: FocusRequester.Cancel
            if (rowEnd) right = FocusRequester.Cancel
        },
    ) { state ->
        if (onFocused != null) LaunchedEffect(state.focused) { if (state.focused) onFocused() }
        val bg by animateColorAsState(
            when {
                !enabled -> Palette.Fill
                state.focused -> Palette.Focus
                on -> Palette.FillStrong
                else -> Palette.Fill
            },
            tween(140, easing = Motion.EaseOut), label = "chip-bg",
        )
        val fg = when {
            !enabled -> Palette.Label.copy(alpha = 0.38f)
            state.focused -> Palette.OnFocus
            else -> Palette.Label
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).drawBehind { drawRect(bg) }.height(40.dp).padding(horizontal = if (compact) 15.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        ) {
            if (on) GlyphIcon(Glyph.Check, fg, 14.dp)
            BasicText(label, style = Type.Body.copy(color = fg))
        }
    }
}

/** A pill that does something rather than choosing a value: white when focused, a glyph after its label. */
@Composable
private fun ActionChip(label: String, glyph: Glyph, onClick: () -> Unit, focusRequester: FocusRequester? = null) {
    val rail = LocalRailFocus.current
    Pressable(
        onClick = onClick, focusRequester = focusRequester, focusedScale = 1.06f,
        modifier = Modifier.focusProperties {
            left = rail ?: FocusRequester.Cancel
            right = FocusRequester.Cancel
        },
    ) { state ->
        val bg by animateColorAsState(if (state.focused) Palette.Focus else Palette.FillStrong, tween(140, easing = Motion.EaseOut), label = "action-bg")
        val fg = if (state.focused) Palette.OnFocus else Palette.Label
        Row(
            Modifier.clip(RoundedCornerShape(50)).drawBehind { drawRect(bg) }.height(40.dp).padding(start = 20.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicText(label, style = Type.Body.copy(color = fg))
            GlyphIcon(glyph, fg, 18.dp)
        }
    }
}

@Composable
private fun ScreensaverChoice(
    onStart: () -> Unit,
    contentEnabled: Boolean,
    systemTiming: Boolean,
    onFocusMode: (ScreensaverMode?) -> Unit,
    firstFocus: FocusRequester? = null,
) {
    // Standby only where the guard can put the TV to sleep (issue #1436), or still chosen. While
    // the TV owns the screensaver, its own page offers sleep and the time, so Aerial does not.
    val canSleep = remember { HomeGuardService.canSleep }
    val sleep = (canSleep && !systemTiming) || Wallpapers.screensaver == ScreensaverMode.Sleep
    val modes = listOf(
        ScreensaverMode.Aerial to R.string.ss_aerial,
        ScreensaverMode.Photos to R.string.ss_photos,
        ScreensaverMode.Clock to R.string.ss_clock,
        ScreensaverMode.Videos to R.string.ss_videos,
    ).let { if (sleep) it + (ScreensaverMode.Sleep to R.string.ss_sleep) else it }
    val hasStart = Wallpapers.screensaver != ScreensaverMode.Sleep
    // The choice first, then the action that tries it.
    // Six choices with Standby: narrower chips and gaps, so the row's label keeps its room.
    Row(horizontalArrangement = Arrangement.spacedBy(if (sleep) 8.dp else 10.dp)) {
        modes.forEachIndexed { index, (mode, label) ->
            Chip(
                stringResource(label), on = Wallpapers.screensaver == mode, compact = sleep,
                onFocused = { onFocusMode(mode) },
                rowStart = index == 0, rowEnd = !hasStart && index == modes.lastIndex,
                enabled = contentEnabled,
                focusRequester = if (index == 0) firstFocus else null,
            ) { Wallpapers.chooseScreensaver(mode) }
        }
        if (!sleep) Spacer(Modifier.width(6.dp))
        // Nothing to try with Standby: starting it puts the TV to sleep. With its chip the row has
        // no room for "Start Now" in words (it wrapped to two lines and pushed the row's label out,
        // TCL MT5879): the play glyph alone then, still read out by its name.
        val start = stringResource(R.string.ss_start)
        if (hasStart) Pressable(
            onClick = onStart, focusedScale = 1.06f, label = start,
            modifier = Modifier.focusProperties { right = FocusRequester.Cancel },
        ) { state ->
            LaunchedEffect(state.focused) { if (state.focused) onFocusMode(null) }
            val bg by animateColorAsState(if (state.focused) Palette.Focus else Palette.FillStrong, tween(140, easing = Motion.EaseOut), label = "ss-start")
            val fg = if (state.focused) Palette.OnFocus else Palette.Label
            Row(
                Modifier.clip(RoundedCornerShape(50)).drawBehind { drawRect(bg) }.height(40.dp).then(if (sleep) Modifier.width(40.dp) else Modifier.padding(horizontal = 20.dp)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (sleep) Arrangement.Center else Arrangement.spacedBy(8.dp),
            ) {
                GlyphIcon(Glyph.Play, fg, 14.dp)
                if (!sleep) BasicText(start, style = Type.Body.copy(color = fg), maxLines = 1)
            }
        }
    }
}

private val SheetHeight = 360.dp
private val SheetCorner = 30.dp

/**
 * How much of the screen's bottom the settled sheet hides whole: its height less its rounded top
 * corners, under which Home shows. Home drew all of itself under the opaque sheet every frame,
 * three full-screen layers and the tiles that nobody sees (Xiaomi MiTV-MFTR0).
 */
val SheetCovers = SheetHeight - SheetCorner

package app.orchard.tv.ui.files

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.orchard.tv.R
import app.orchard.tv.files.FileStore
import app.orchard.tv.files.InstallCheck
import app.orchard.tv.files.SharedFile
import app.orchard.tv.ui.components.consumeTaps
import app.orchard.tv.ui.components.dismissOnTap
import app.orchard.tv.ui.components.liquidGlass
import app.orchard.tv.ui.home.MenuRow
import app.orchard.tv.ui.phone.PhoneQr
import app.orchard.tv.ui.theme.Glyph
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.ui.theme.Palette
import app.orchard.tv.ui.theme.Type
import app.orchard.tv.ui.wallpaper.latestBringIntoView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.text.NumberFormat
import kotlin.math.max

private sealed interface Preview {
    data class Picture(val bitmap: ImageBitmap, val name: String) : Preview
    data class Text(val body: String) : Preview
}

/**
 * The public Download/Aerial folder, as the phone page fills it. This is not a general file
 * manager: it only opens, installs (through the system installer) and deletes what the phone sent.
 */
@Composable
fun FilesScreen(visible: Boolean, onOpen: (Intent) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<SharedFile>>(emptyList()) }
    var room by remember { mutableLongStateOf(0L) }
    var needsStorage by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<SharedFile?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Preview?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableStateOf(0) }
    var askedStorage by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val firstAction = remember { FocusRequester() }
    val confirmAction = remember { FocusRequester() }
    val listScroll = rememberScrollState()
    val textScroll = rememberScrollState()

    val storage = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshKey++
    }

    LaunchedEffect(visible, refreshKey) {
        if (!visible) return@LaunchedEffect
        loading = true
        val loaded = withContext(Dispatchers.IO) {
            FileStore.list(context) to FileStore.room(context)
        }
        files = loaded.first
        room = loaded.second
        needsStorage = FileStore.needsStoragePermission(context)
        loading = false
        // A file deleted on the phone page while this screen was closed takes the detail page with it.
        selected = selected?.let { old -> files.firstOrNull { it.uri == old.uri } }
    }
    // The phone may add a file while this screen is open: show it as it arrives.
    DisposableEffect(visible) {
        if (!visible) return@DisposableEffect onDispose { }
        val listener: () -> Unit = { refreshKey++ }
        FileStore.onChange(listener)
        onDispose { FileStore.removeOnChange(listener) }
    }
    // Android 6-9: ask once when the inbox opens, as the phone page needs the permission.
    LaunchedEffect(visible, needsStorage) {
        if (!visible || !needsStorage || askedStorage) return@LaunchedEffect
        askedStorage = true
        storage.launch(FileStore.storagePermissions())
    }
    LaunchedEffect(visible, selected, confirmDelete, preview, loading, needsStorage, files) {
        if (!visible) return@LaunchedEffect
        withFrameNanos { }
        runCatching {
            when {
                confirmDelete -> confirmAction.requestFocus()
                selected == null -> first.requestFocus()
                else -> firstAction.requestFocus()
            }
        }
    }
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        delay(2600)
        message = null
    }
    BackHandler(enabled = visible) {
        when {
            preview != null -> preview = null
            confirmDelete -> confirmDelete = false
            selected != null -> selected = null
            else -> onClose()
        }
    }

    fun open(file: SharedFile) {
        runCatching { onOpen(FileStore.openIntent(context, file)) }
            .onFailure { message = context.getString(R.string.files_no_app) }
    }

    fun install(file: SharedFile) {
        scope.launch {
            val check = runCatching { withContext(Dispatchers.IO) { FileStore.install(context, file) } }
                .getOrElse { InstallCheck.Failed }
            when (check) {
                is InstallCheck.Ready -> runCatching { onOpen(check.intent) }
                    .onFailure { message = context.getString(R.string.files_no_installer) }
                is InstallCheck.NeedsPermission -> {
                    // The TV's own page is where the owner allows this; say why before leaving.
                    Toast.makeText(context, R.string.files_need_permission, Toast.LENGTH_LONG).show()
                    runCatching { onOpen(check.settings) }
                }
                InstallCheck.Invalid -> message = context.getString(R.string.files_invalid_apk)
                InstallCheck.Failed -> message = context.getString(R.string.files_install_failed)
            }
        }
    }

    fun preview(file: SharedFile) {
        when {
            file.mime.startsWith("image/") -> scope.launch {
                val bitmap = runCatching { withContext(Dispatchers.IO) { decodePicture(context, file) } }.getOrNull()
                if (bitmap != null) preview = Preview.Picture(bitmap, file.name)
                else message = context.getString(R.string.files_preview_failed)
            }
            isText(file) -> scope.launch {
                val body = runCatching { withContext(Dispatchers.IO) { readText(context, file) } }.getOrNull()
                if (body != null) preview = Preview.Text(body)
                else message = context.getString(R.string.files_preview_failed)
            }
            else -> open(file)
        }
    }

    fun delete(file: SharedFile) {
        scope.launch {
            val gone = withContext(Dispatchers.IO) { FileStore.delete(context, file.uri.toString()) }
            if (gone) {
                val next = withContext(Dispatchers.IO) { FileStore.list(context) to FileStore.room(context) }
                files = next.first
                room = next.second
                selected = null
                confirmDelete = false
                message = context.getString(R.string.files_deleted)
            } else {
                message = context.getString(R.string.files_delete_failed)
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200, easing = Motion.EaseOut)),
        exit = fadeOut(tween(160, easing = Motion.EaseOut)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            Modifier.fillMaxSize().dismissOnTap(onClose).background(Color.Black.copy(alpha = 0.28f)),
            contentAlignment = Alignment.Center,
        ) {
            val shown = preview
            if (shown != null) {
                PreviewBody(shown, textScroll)
            } else {
                Column(
                    Modifier
                        .width(840.dp)
                        .heightIn(max = 460.dp)
                        .consumeTaps()
                        .focusProperties { onExit = { cancelFocusChange() } }
                        .focusGroup()
                        .liquidGlass(24.dp)
                        .padding(24.dp),
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Column(Modifier.weight(1f)) {
                            BasicText(stringResource(R.string.files_title), style = Type.LargeTitle)
                            BasicText(
                                stringResource(R.string.files_subtitle),
                                style = Type.Caption.copy(color = Palette.SecondaryLabel),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicText(
                            stringResource(
                                R.string.files_room,
                                NumberFormat.getNumberInstance().apply {
                                    minimumFractionDigits = 1
                                    maximumFractionDigits = 1
                                }.format((room / 1_000_000_000.0).coerceAtLeast(0.0)),
                            ),
                            style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        )
                    }
                    Spacer(Modifier.height(12.dp))

                    Row(
                        Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        Column(
                            Modifier.weight(1f).fillMaxHeight().verticalScroll(listScroll).latestBringIntoView(listScroll),
                        ) {
                            val file = selected
                            if (file == null) {
                                if (needsStorage) {
                                    MenuRow(
                                        Glyph.Shield,
                                        stringResource(R.string.files_allow_storage),
                                        onClick = { storage.launch(FileStore.storagePermissions()) },
                                        focusRequester = first,
                                    )
                                    BasicText(
                                        stringResource(R.string.files_allow_storage_hint),
                                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    )
                                }
                                if (loading) {
                                    BasicText(
                                        stringResource(R.string.files_loading),
                                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                                    )
                                } else if (files.isEmpty()) {
                                    BasicText(
                                        stringResource(R.string.files_empty),
                                        style = Type.Body.copy(color = Palette.SecondaryLabel),
                                    )
                                    BasicText(
                                        stringResource(R.string.files_empty_hint),
                                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    MenuRow(
                                        Glyph.Download,
                                        stringResource(R.string.files_refresh),
                                        onClick = { refreshKey++ },
                                        focusRequester = if (needsStorage) null else first,
                                    )
                                } else {
                                    files.forEachIndexed { index, entry ->
                                        MenuRow(
                                            glyphFor(entry),
                                            entry.name,
                                            onClick = { selected = entry; confirmDelete = false },
                                            focusRequester = if (index == 0) first else null,
                                            trailing = sizeText(context, entry.size),
                                        )
                                    }
                                    MenuRow(Glyph.Download, stringResource(R.string.files_refresh), onClick = { refreshKey++ })
                                }
                            } else {
                                MenuRow(Glyph.ChevronLeft, stringResource(R.string.files_back), onClick = { selected = null })
                                Spacer(Modifier.height(8.dp))
                                BasicText(file.name, style = Type.Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                BasicText(
                                    "${sizeText(context, file.size)} · ${file.mime}",
                                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                BasicText(
                                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(file.modified)),
                                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                                )
                                Spacer(Modifier.height(12.dp))
                                val previewable = file.mime.startsWith("image/") || isText(file)
                                if (file.isApk) {
                                    MenuRow(Glyph.Bag, stringResource(R.string.files_install), onClick = { install(file) }, focusRequester = firstAction)
                                }
                                if (previewable) {
                                    MenuRow(
                                        if (file.mime.startsWith("image/")) Glyph.Photo else Glyph.Info,
                                        stringResource(R.string.files_view),
                                        onClick = { preview(file) },
                                        focusRequester = if (!file.isApk) firstAction else null,
                                    )
                                }
                                if (!file.isApk) {
                                    MenuRow(
                                        Glyph.Move,
                                        stringResource(R.string.files_open_with),
                                        onClick = { open(file) },
                                        // A file with neither Install nor View (a zip, a PDF) still needs a first control.
                                        focusRequester = if (!previewable) firstAction else null,
                                    )
                                }
                                MenuRow(Glyph.Trash, stringResource(R.string.files_delete), destructive = true, onClick = { confirmDelete = true })
                                if (confirmDelete) {
                                    BasicText(
                                        stringResource(R.string.files_delete_confirm, file.name),
                                        style = Type.Callout.copy(color = Palette.Red),
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    )
                                    MenuRow(
                                        Glyph.Trash,
                                        stringResource(R.string.files_delete),
                                        destructive = true,
                                        focusRequester = confirmAction,
                                        onClick = { delete(file) },
                                    )
                                    MenuRow(Glyph.ChevronLeft, stringResource(R.string.files_cancel), onClick = { confirmDelete = false })
                                }
                            }
                            message?.let {
                                Spacer(Modifier.height(8.dp))
                                BasicText(it, style = Type.Caption.copy(color = Palette.SecondaryLabel), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        // The phone page stays on the right the whole time: sending files and watching
                        // them arrive are the same screen.
                        Column(
                            Modifier.width(220.dp).fillMaxHeight(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            PhoneQr(
                                tab = "files",
                                title = stringResource(R.string.files_qr_title),
                                body = stringResource(R.string.files_qr_body),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewBody(preview: Preview, textScroll: androidx.compose.foundation.ScrollState) {
    when (preview) {
        is Preview.Picture -> Image(
            preview.bitmap,
            contentDescription = preview.name,
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentScale = ContentScale.Fit,
        )
        is Preview.Text -> Column(
            Modifier
                .width(760.dp)
                .heightIn(max = 480.dp)
                .consumeTaps()
                .liquidGlass(20.dp)
                .padding(24.dp),
        ) {
            BasicText(
                preview.body,
                style = Type.Callout,
                modifier = Modifier.verticalScroll(textScroll),
            )
        }
    }
}

private fun glyphFor(file: SharedFile): Glyph = when {
    file.isApk -> Glyph.Bag
    file.mime.startsWith("image/") -> Glyph.Photo
    file.mime.startsWith("video/") || file.mime.startsWith("audio/") -> Glyph.Play
    else -> Glyph.Folder
}

private fun isText(file: SharedFile): Boolean {
    if (file.mime.startsWith("text/")) return true
    val extension = file.name.substringAfterLast('.', "").lowercase()
    return extension in setOf("txt", "log", "json", "xml", "md", "csv", "srt", "ini", "conf", "yaml", "yml")
}

/** The TV's own short size (14.7 MB), with the decimal separator its language uses. */
private fun sizeText(context: Context, size: Long): String = Formatter.formatShortFileSize(context, size)

private fun decodePicture(context: Context, file: SharedFile): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(file.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1920) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = context.contentResolver.openInputStream(file.uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: return null
    return bitmap.asImageBitmap()
}

private fun readText(context: Context, file: SharedFile): String? {
    val limit = 64 * 1024
    val buffer = ByteArray(limit)
    var total = 0
    context.contentResolver.openInputStream(file.uri)?.use { input ->
        while (total < limit) {
            val read = input.read(buffer, total, limit - total)
            if (read < 0) break
            total += read
        }
    } ?: return null
    return String(buffer, 0, total, Charsets.UTF_8) + if (file.size > total) "\n…" else ""
}

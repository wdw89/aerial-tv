package app.orchard.tv.files

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.TimeUnit

/** A file in the phone page's inbox, in the TV's public Download/Aerial folder. */
data class SharedFile(
    val name: String,
    val size: Long,
    /** Milliseconds since the epoch, whichever storage API supplied it. */
    val modified: Long,
    val mime: String,
    val uri: Uri,
    /** A real path on Android 9 and below; null under scoped storage on Android 10+. */
    val path: String? = null,
) {
    val isApk: Boolean get() = mime == FileStore.APK_MIME || name.endsWith(".apk", ignoreCase = true)
}

/** The package facts the Files screen shows before handing an APK to the system installer. */
data class ApkInfo(val packageName: String, val versionName: String?, val versionCode: Long, val label: String?)

sealed interface SaveResult {
    data class Saved(val file: SharedFile) : SaveResult
    /** Android 6–9: the TV has not granted WRITE_EXTERNAL_STORAGE yet. */
    data object NeedsStorage : SaveResult
    data object TooLarge : SaveResult
    data object NoRoom : SaveResult
    data object BadName : SaveResult
    data object Failed : SaveResult
}

sealed interface InstallCheck {
    data class Ready(val intent: Intent, val info: ApkInfo) : InstallCheck
    /** Android 8+: the owner has to allow Aerial to install unknown apps first. */
    data class NeedsPermission(val settings: Intent) : InstallCheck
    data object Invalid : InstallCheck
    data object Failed : InstallCheck
}

/**
 * The general file inbox. Unlike the photos and videos, which stay in Aerial's private storage,
 * these files go in the TV's public Download/Aerial folder so the owner can also reach them with
 * the TV's own file manager or over USB. Android 10+ writes through MediaStore and needs no
 * permission; Android 5–9 writes the directory directly and asks for storage on 6–9.
 */
object FileStore {
    const val APK_MIME = "application/vnd.android.package-archive"
    const val FOLDER = "Aerial"
    /** A single film is capped at 2 GB by ScreensaverVideos; keep the inbox in the same range. */
    const val MAX_FILE_BYTES = 2_000_000_000L
    private const val KEEP_FREE_BYTES = 1024L * 1024 * 1024
    private const val MAX_NAME = 120
    private const val TAG = "AerialFiles"
    internal const val AUTHORITY_SUFFIX = ".files"
    private const val STAGE_DIR = "install"
    private const val PREFS = "files"
    private const val CREATED = "created"
    private val createdLock = Any()

    /** Told of every completed upload or delete on the main thread; the TV's Files screen listens. */
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun onChange(listener: () -> Unit) { listeners += listener }

    fun removeOnChange(listener: () -> Unit) { listeners -= listener }

    private fun changed() {
        val notify = { listeners.forEach { it() } }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else main.post(notify)
    }

    private val storagePermissions = arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE,
    )

    fun needsStoragePermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 29 && storagePermissions.any {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    fun storagePermissions(): Array<String> = storagePermissions

    /** How large one upload may be: free space less a gigabyte, capped at 2 GB. */
    fun room(context: Context): Long {
        val stat = runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath) }.getOrNull()
            ?: return MAX_FILE_BYTES
        return (stat.availableBytes - KEEP_FREE_BYTES).coerceIn(0, MAX_FILE_BYTES)
    }

    /** The TV's actual free space, for the phone page's "room left" line. */
    fun freeSpace(context: Context): Long =
        runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes }.getOrDefault(0L)

    fun list(context: Context): List<SharedFile> =
        if (Build.VERSION.SDK_INT >= 29) listFromMediaStore(context) else listFromDirectory(context)

    /**
     * Writes one upload straight to Download/Aerial. [length] is the request's Content-Length;
     * the caller has already opened the body. Returns without reading the body when it cannot fit,
     * so the HTTP layer must close that connection.
     */
    fun receive(context: Context, input: java.io.InputStream, length: Long, name: String, type: String?): SaveResult {
        if (length <= 0) return SaveResult.BadName
        if (length > MAX_FILE_BYTES) return SaveResult.TooLarge
        val clean = cleanName(name) ?: return SaveResult.BadName
        val mime = mimeOf(clean, type)
        if (length > room(context)) return SaveResult.NoRoom
        val result = if (Build.VERSION.SDK_INT >= 29) saveToMediaStore(context, input, length, clean, mime)
        else saveToDirectory(context, input, length, clean, mime)
        if (result is SaveResult.Saved) changed()
        return result
    }

    fun delete(context: Context, id: String): Boolean {
        // The id comes from the phone page. Only a file that is listed right now may be deleted.
        val file = list(context).firstOrNull { it.uri.toString() == id } ?: return false
        val gone = if (Build.VERSION.SDK_INT >= 29) {
            runCatching { context.contentResolver.delete(file.uri, null, null) > 0 }
                .onFailure { Log.w(TAG, "could not delete $id", it) }
                .getOrDefault(false)
        } else {
            val target = file.path?.let { File(it) } ?: return false
            val removed = target.delete()
            if (removed) {
                forgetCreated(context, target.name)
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
            }
            removed
        }
        if (gone) changed()
        return gone
    }

    /** Copies an APK into Aerial's cache and returns the copy, or null when it cannot be read. */
    fun stageApk(context: Context, file: SharedFile): File? {
        if (!file.isApk) return null
        val dir = File(context.cacheDir, STAGE_DIR).apply { mkdirs() }
        // A package installer may still be reading a previous copy; two days is long enough.
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val name = cleanName(file.name) ?: "app.apk"
        val target = File(dir, "${System.currentTimeMillis()}-$name")
        val copied = runCatching {
            val source = file.path?.let { File(it).takeIf { f -> f.isFile }?.inputStream() }
                ?: context.contentResolver.openInputStream(file.uri)
                ?: return null
            source.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
        }.isSuccess
        if (!copied || target.length() <= 0) {
            target.delete()
            return null
        }
        return target
    }

    fun apkInfo(context: Context, apk: File): ApkInfo? {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = runCatching { context.packageManager.getPackageArchiveInfo(apk.path, flags) }.getOrNull() ?: return null
        val app = info.applicationInfo ?: return null
        // getApplicationLabel reads the archive's resources through this path.
        app.sourceDir = apk.path
        app.publicSourceDir = apk.path
        val label = runCatching { context.packageManager.getApplicationLabel(app).toString() }.getOrNull()
        return ApkInfo(
            packageName = info.packageName,
            versionName = info.versionName,
            versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(),
            label = label,
        )
    }

    /**
     * Checks an APK and builds the system installer's intent. The APK is staged in Aerial's cache
     * and shared through the same FileProvider the self-update uses, so old Samsung/LG installers
     * do not have to understand a MediaStore URI.
     */
    fun install(context: Context, file: SharedFile): InstallCheck {
        // Asking first avoids copying a large APK only to find the owner has not allowed installs.
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return InstallCheck.NeedsPermission(settings)
        }
        val staged = stageApk(context, file) ?: return InstallCheck.Failed
        val info = apkInfo(context, staged) ?: return InstallCheck.Invalid
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, staged)
        } else {
            Uri.fromFile(staged)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return InstallCheck.Ready(intent, info)
    }

    /** Opens a received file in another app (gallery, player); Aerial previews images and text itself. */
    fun openIntent(context: Context, file: SharedFile): Intent {
        val uri = if (Build.VERSION.SDK_INT < 24) file.path?.let { Uri.fromFile(File(it)) } ?: file.uri else file.uri
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, file.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** The phone page's name, reduced to one harmless path component, or null when nothing is left. */
    internal fun cleanName(name: String): String? {
        val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
        if (base.isEmpty() || base == "." || base == "..") return null
        val cleaned = buildString {
            for (ch in base) {
                if (ch.isISOControl() || ch in "\\/:*?\"<>|") continue
                append(ch)
            }
        }.trim().trimEnd('.')
        if (cleaned.isEmpty()) return null
        if (cleaned.length <= MAX_NAME) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val extension = if (dot > 0) cleaned.substring(dot).take(16) else ""
        var end = MAX_NAME - extension.length
        // Never cut a surrogate pair in half.
        if (end in 1..cleaned.lastIndex && Character.isHighSurrogate(cleaned[end - 1])) end--
        return cleaned.substring(0, end).trimEnd() + extension
    }

    internal fun mimeOf(name: String, provided: String?): String {
        if (name.endsWith(".apk", ignoreCase = true)) return APK_MIME
        val given = provided?.substringBefore(';')?.trim()?.lowercase()
        if (!given.isNullOrEmpty() && given != "application/octet-stream") return given
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    internal fun uniqueName(dir: File, name: String): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = File(dir, "$stem ($i)$extension")
            if (!candidate.exists()) return candidate
            i++
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun listFromMediaStore(context: Context): List<SharedFile> {
        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.MIME_TYPE,
        )
        val selection = "(${MediaStore.Downloads.RELATIVE_PATH} LIKE ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)" +
            " AND ${MediaStore.Downloads.IS_PENDING} = 0"
        val args = arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/%", "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
        return runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                "${MediaStore.Downloads.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val name = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val size = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val modified = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                val mime = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                buildList {
                    while (cursor.moveToNext()) {
                        val idValue = cursor.getLong(id)
                        val nameValue = cursor.getString(name) ?: continue
                        val sizeValue = cursor.getLong(size)
                        if (sizeValue <= 0) continue
                        add(
                            SharedFile(
                                name = nameValue,
                                size = sizeValue,
                                modified = cursor.getLong(modified) * 1000L,
                                mime = cursor.getString(mime) ?: mimeOf(nameValue, null),
                                uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, idValue),
                            )
                        )
                    }
                }
            }.orEmpty()
        }.onFailure { Log.w(TAG, "could not list MediaStore downloads", it) }.getOrDefault(emptyList())
    }

    private fun listFromDirectory(context: Context): List<SharedFile> {
        val authority = context.packageName + AUTHORITY_SUFFIX
        return runCatching {
            val created = createdNames(context)
            publicDir().listFiles().orEmpty()
                .filter { it.isFile && it.name in created && !it.name.startsWith(".") && !it.name.contains(".part-") }
                .sortedByDescending { it.lastModified() }
                .mapNotNull { file ->
                    val uri = runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull()
                        ?: return@mapNotNull null
                    SharedFile(
                        name = file.name,
                        size = file.length(),
                        modified = file.lastModified(),
                        mime = mimeOf(file.name, null),
                        uri = uri,
                        path = file.absolutePath,
                    )
                }
        }.onFailure { Log.w(TAG, "could not list Download/$FOLDER", it) }.getOrDefault(emptyList())
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(context: Context, input: java.io.InputStream, length: Long, name: String, mime: String): SaveResult {
        val resolver = context.contentResolver
        val pending = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pending) }.getOrNull()
            ?: return SaveResult.Failed
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { output -> copyExactly(input, output, length) } ?: false
        }.onFailure { Log.w(TAG, "could not write $name", it) }.getOrDefault(false)
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return SaveResult.Failed
        }
        runCatching {
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        }.onFailure {
            Log.w(TAG, "could not publish $name", it)
            runCatching { resolver.delete(uri, null, null) }
            return SaveResult.Failed
        }
        return SaveResult.Saved(readOne(context, uri, name, length, mime))
    }

    private fun saveToDirectory(context: Context, input: java.io.InputStream, length: Long, name: String, mime: String): SaveResult {
        if (needsStoragePermission(context)) return SaveResult.NeedsStorage
        val dir = publicDir()
        if (!dir.isDirectory && !dir.mkdirs()) return SaveResult.Failed
        if (!dir.canWrite()) return SaveResult.Failed
        val target = uniqueName(dir, name)
        val part = File(dir, "${target.name}.part-${System.nanoTime()}")
        val written = runCatching {
            part.outputStream().use { output -> copyExactly(input, output, length) }
        }.onFailure { Log.w(TAG, "could not write $name", it) }.getOrDefault(false)
        if (!written || !part.renameTo(target)) {
            part.delete()
            return SaveResult.Failed
        }
        rememberCreated(context, target.name)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        val uri = runCatching {
            FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, target)
        }.getOrNull() ?: return SaveResult.Failed
        return SaveResult.Saved(SharedFile(target.name, target.length(), target.lastModified(), mime, uri, target.absolutePath))
    }

    private fun copyExactly(input: java.io.InputStream, output: java.io.OutputStream, length: Long): Boolean {
        val buffer = ByteArray(256 * 1024)
        var left = length
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read < 0) return false
            output.write(buffer, 0, read)
            left -= read
        }
        output.flush()
        return true
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun readOne(context: Context, uri: Uri, fallbackName: String, fallbackSize: Long, fallbackMime: String): SharedFile {
        val projection = arrayOf(
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.MIME_TYPE,
        )
        val values = runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val name = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val size = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val modified = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                val mime = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                Triple(cursor.getString(name), cursor.getLong(size), cursor.getLong(modified) to cursor.getString(mime))
            }
        }.getOrNull()
        return if (values != null) {
            SharedFile(
                name = values.first ?: fallbackName,
                size = values.second.takeIf { it > 0 } ?: fallbackSize,
                modified = values.third.first * 1000L,
                mime = values.third.second ?: fallbackMime,
                uri = uri,
            )
        } else {
            SharedFile(fallbackName, fallbackSize, System.currentTimeMillis(), fallbackMime, uri)
        }
    }

    private fun publicDir(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)

    /*
     * Android 5-9 have no MediaStore ownership for files the app wrote: a directory listing also
     * sees anything the owner or a USB stick put in Download/Aerial. Keep the names Aerial created
     * and list only those, so the inbox never offers a file it did not receive. The set lives in
     * the app's preferences; clearing app data leaves the files in Download/Aerial for the TV's
     * own file manager, but the inbox no longer lists them.
     */
    private fun createdNames(context: Context): Set<String> = synchronized(createdLock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(CREATED, emptySet()).orEmpty().toSet()
    }

    private fun rememberCreated(context: Context, name: String) {
        synchronized(createdLock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val names = prefs.getStringSet(CREATED, emptySet()).orEmpty().toMutableSet()
            if (names.add(name)) prefs.edit().putStringSet(CREATED, names).apply()
        }
    }

    private fun forgetCreated(context: Context, name: String) {
        synchronized(createdLock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val names = prefs.getStringSet(CREATED, emptySet()).orEmpty().toMutableSet()
            if (names.remove(name)) prefs.edit().putStringSet(CREATED, names).apply()
        }
    }
}

# Files sent from the phone

Aerial's phone page could send photos (wallpapers) and videos (screensaver / video wallpaper).
This adds a second, general-purpose inbox: the phone sends any file, the TV lists it, opens it,
installs an APK through the system installer, or deletes it.

## Where the files live

The existing uploads stay where they were, in Aerial's private internal storage:

- photos: `filesDir/photos/*.jpg` (re-encoded, EXIF turned upright)
- videos: `filesDir/screensaver-videos/<id>/video.mp4` + `info.json`
- icons: `filesDir/icons/*`, icon library: `filesDir/library/*`

They are not in a public folder. Only Aerial can read them; the phone page serves them over HTTP.

The general file inbox is deliberately in the **public Downloads** folder:

- Android 10 (API 29) and above: `MediaStore.Downloads`, `RELATIVE_PATH = Download/Aerial/`.
  No storage permission is needed for files the app creates. Files are visible to the TV's own
  file manager, to a USB connection, and to other apps.
- Android 5.0–9 (API 21–28): `Environment.getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)/Aerial/`.
  Android 6–9 need `WRITE_EXTERNAL_STORAGE` at runtime; without it the upload is refused and the
  TV asks for the permission the first time the Files screen opens. `MediaScannerConnection` makes
  the files visible to the system.
- The phone upload is streamed as the request body (not multipart), so a 2 GB file is written once.
  At most 2 GB per file, and 1 GiB of free space is always left on the TV.

On Android 10 and above the Files screen lists the files **Aerial itself wrote** through
MediaStore. A file copied into `Download/Aerial` by the TV's own file manager or over USB is not
visible to Aerial without the Storage Access Framework, and a file written before Aerial was
uninstalled is no longer owned by the new installation; both remain in `Download/Aerial` and can be
opened or deleted with the TV's own file manager. On Android 5–9 the same boundary is kept by a
small list of the names Aerial created in its preferences; clearing the app's data or reinstalling
forgets that list, leaving the files in `Download/Aerial` for the TV's file manager. This screen is
an inbox for what the phone sent, not a general file manager for the whole TV.

The public folder is exposed to the installer through a FileProvider only when the owner explicitly
chooses an APK and confirms. Nothing is installed silently, and no app is downloaded or recommended
by Aerial.

Lite shares this phone page but has no Files screen or file inbox, so the page hides the Files tab
when its state has no `files` list.

## Phone page

A **Transfer** tab accepts any number of files. Each one is sent in its own request with its name
and MIME type in the query string; the page shows the name, size, and a delete button. The tab also
shows how much room is left and, on Android 6–9, whether the TV still needs the storage permission.
Dropping a file on the page sends photos to the wallpaper tab, videos to the screensaver tab, and
everything else to Transfer.

## TV screen

Control Center → **Transfer files** lists the name and size of each file; selecting one opens a
detail page with its type, date, and actions:

- **APK**: an **Install** action; the system installer shows the package name and version. The APK
  is copied to Aerial's cache and handed to the system installer as a `content://` FileProvider URI
  with a temporary read grant. Android 8+ checks `canRequestPackageInstalls()` and opens the TV's
  "install unknown apps" page when needed. Aerial never installs anything itself and never downloads
  anything for this.
- **Image**: an in-app preview, decoded to the screen size.
- **Text**: the first 64 KB, scrollable.
- Other files: **Open with** the system's chooser (video player, gallery, etc.).
- **Delete** with a confirmation; the file is removed from `Download/Aerial`.

No rename, copy, move, archive, or app store. Aerial is not a general-purpose file manager; this is
only enough to use what the phone sent.

## Security

- The phone page keeps the existing 8-character per-TV token; it is the only way to reach the
  upload endpoints. The port starts when a QR code is on screen — the Transfer files page (the QR
  stays on the right), the wallpaper card, or Set up from a phone — and closes ten minutes after
  the last phone request once no QR is showing. A phone tab left open polls the page every six
  seconds, so it keeps the port up; closing it lets the port close on its own. The server tries
  8790–8799, so a probe build or Lite beside the installed Aerial does not have to share 8790.
  The TV's Transfer files screen works independently of it.
- File names are reduced to a single path component, control characters and `\/:*?"<>|` removed,
  and cut to 120 characters with the extension kept.
- Uploads are written to a temporary name and renamed only when complete. MediaStore entries stay
  `IS_PENDING` until the last byte is written.
- The phone cannot delete arbitrary files: the delete endpoint only accepts an id that is currently
  in the list.
- APK installation is user-initiated from the TV's remote, checked by the system's package
  installer, and never silent. This is a deliberate change from the earlier rule that Aerial only
  installs itself; see AGENTS.md.

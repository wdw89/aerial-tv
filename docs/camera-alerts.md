# Camera alerts

Aerial shows a small live view when a Xiaomi camera reports an event (a baby cry, a person, motion).
The camera build is separate from the launcher build; see `camera/README.md` for the Go bridge.

## What is needed

- A `standardCamera` or `guardCamera` APK (Android 8.0 / API 26 or newer). The plain
  `standard`/`guard` APKs are the launcher without the camera engine.
- A Xiaomi account that owns the camera, and the C700 (or another MISS/CS2 camera) on the same
  network as the TV.
- `SYSTEM_ALERT_WINDOW`, which `tools/install.sh` grants; without it Android shows no overlay.
- For events: a Xiaomi OAuth authorization. For live video: a Mi Home sign-in (camera-stream
  capability). The two tokens are different and are stored separately.

## Setup

1. Install a camera build (`standardCamera`/`guardCamera`; see `camera/README.md`) and open Aerial.
2. Personalize → **Camera Alerts** → **Show Alerts**. The service starts with Aerial and after a
   reboot.
3. On the phone page (Personalize → scan the code) → **More** → **Camera Alerts** →
   **Authorize with Xiaomi**. Sign in, approve, then copy the `?code=` from the address bar. The
   redirect to `homeassistant.local` is expected to fail; paste the whole address or just the code
   into Aerial and press **Save**. Choose the account region first (mainland China is `cn`).
4. Sign in on the TV under **Personalize → Cameras → Show QR code**. The page shows two Xiaomi
   login QRs side by side: the left one (**Live view**) creates the Mi Home session used for the
   live picture and the camera list, and the right one (**Alert authorization**) exchanges the
   OAuth code for the MQTT alert token. Scan both once with the Mi Home app or the Xiaomi account
   app. The first alert scan may open Xiaomi's consent page once; the app hands the QR session's
   cookies to that page. The camera page no longer shows the Aerial phone-page code; the phone
   page keeps the Mi Home username/password form as a separate fallback. Switch a camera off to
   keep it out of the alert list. Baby cry is on by default; person/motion/sound/pet are off
   until enabled.
5. Aerial shows a **camera icon in the top-right**, next to the network/Control Center pill. Open
   it for a wall of 16:9 cards (two columns up to four cameras, three above that). **Personalize →
   Camera Alerts → Default camera** can open one chosen camera full screen first; Back then reveals
   the grid. Only the camera last opened full screen is streamed; the others show **Press OK to
   view** and start only when selected, so the wall does not compete with another TV player. With
   no previous choice the first playable camera is streamed. Press OK on a card for the full-screen
   view; Back returns to the grid. The camera screen is an internal Aerial activity; Sony's
   long-press-HOME list is the list of installed launcher apps, so it does not show up there by
   design. An empty slot points to the phone page for adding another camera.
6. The alert card shows MQTT state, the last event, the last error and how many events were
   suppressed. Tokens are never shown and never leave the TV except in requests to Xiaomi. The
   alert's corner and size are set in the camera settings. On the popup, Back closes it and OK opens
   the same full-screen `CameraStreamActivity` player as the Cameras shortcut. That player is started
   in its own task from the popup, so Back there returns to the app that was underneath; when opened
   from the camera grid it stays in the camera task, so Back returns to the grid.

## What the TV does

- The alert service keeps the MQTT connection in the background and reconnects with backoff. It
  subscribes to `device/<did>/up/event_occured/#` for the cameras in the alert list.
- Baby cry is on by default; person, motion, loud sound and pet events are off. The same camera is
  quiet for 60 seconds after a popup (a duplicate burst shows once).
- Alerts are suppressed while the screen is off, in Kids/Elders mode, over permission dialogs, and
  when the event is not in the camera model's catalog.
- The camera's own 看家助手 alarm interval (3/5/10/30 minutes) still throttles events at the device;
  Aerial cannot make the camera report faster.

## Limits

- Phone and TV settings offer the five event kinds as independent switches: one checked is a single
  event, several are multi-select. The overlay itself is single-instance; a newer event replaces the
  current one, and the same camera is quiet for 60 seconds.
- The alert catalog currently covers the C700 China (`chuangmi.camera.81ac1`) and global
  (`chuangmi.camera.081ae2`) variants. Other models are logged and ignored until their event ids are
  added to `app/src/main/assets/camera_events.json`; they can still be watched live. The C700 and
  C302/4C 3.5K are motorised in `CameraModels`; the C302 exposes `ptz-camera` in its MIoT spec, so it
  uses the same CS2 `{"operation":1..4}` step command as the C700.
- The QR/OAuth API flow was checked against the real account with a probe: the OAuth code exchange
  returned a token and MQTT answered CONNACK Success; a `sid=xiaomiio` QR's pass token was accepted
  by `serviceLogin?sid=xiaomiio` and restored the Mi Home session. Xiaomi does not guarantee that
  the OAuth session's pass token opens Mi Home, so the TV shows a Mi Home QR and an alert QR
  instead of relying on one scan for both. The app's QR page, consent fallback, Mi Home restore and
  camera list still need a real TV check; on the emulator the boot receiver kept bringing
  MainActivity to the front during the UI test. The first alert scan may stop at Xiaomi's consent
  page; `CameraLoginActivity` opens it with the QR session so the owner confirms once. The phone
  page's Mi Home username/password and captcha/verify still need an owner check.
- By default the grid keeps only one local stream, for the last camera opened full screen (or the
  first playable one), at SD quality; the 4C 3.5K uses the software H.265 decoder because its
  high-resolution profile is unreliable on the TV's hardware decoder. Other cards are stills with a
  **Press OK to view** hint and start only when opened, so the wall cannot exhaust the decoder or
  fight another player. Personalize → Cameras offers **Play All in Grid**: when enabled every
  playable camera streams at SD, hardware decoder first with a software fallback per tile, started
  one after another. A camera that Mi Home is already using shows a failure state until it is
  released.
- A camera's saved address goes stale when the router hands out a new lease. The bridge tries the
  saved address briefly, then the cloud's current device address, then every camera that answers
  the CS2 LAN discovery, and the app writes the resolved address back to the camera list.
- A model not in `CameraModels` / `camera_events.json` is looked up once in the public MIoT
  spec (`home.miot-spec.com/api/spec/<model>`): `ptz-camera` adds the PTZ controls and the event
  names complete the alert catalog. The answers are cached in the app's files
  (`model_specs.json`, `camera_events_auto.json`). Offline, the built-in list is used and an
  unknown model stays video-only until a later lookup.
- Battery cameras such as the doorbell are usually offline; the grid does not wake them or try to
  connect, and shows **Offline / 有人按门铃时上线** until the full-screen view is opened after a
  ring.
- The grid uses `TextureView` with corner masks so the picture follows the rounded focus border and
  appears in screenshots. The full-screen player runs edge to edge with no header bar: the camera
  name, live resolution and PTZ hint are a translucent card in the **top-right**, because the
  camera's own timestamp owns the top-left. The back pill sits at the **bottom-left** with the other
  controls. Sound/quality/PTZ pills auto-hide over the bottom scrim, and failures use a centered
  retry card. This follows the mxiang viewer and `xiaomi-pc-view` player.
- The overlay's focus and Back-to-close were verified on the Android TV 16 emulator, and OK was
  seen starting the same `CameraStreamActivity` full-screen player as the Cameras shortcut, so the
  full-screen controls and PTZ match the desktop entry; the real Sony TV focus and the Kids/Elders
  matrix are still pending. The debug-only `/api/camera/test-popup` route shows the
  real overlay with a fake camera for this check.

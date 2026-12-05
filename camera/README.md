# Camera bridge

The Xiaomi camera protocol, in Go, built into `app/libs/mxiangbridge.aar` by
`build-bridge.sh`. It comes from
[xiaomi-camera-viewer](https://github.com/lubos-hnanicek/xiaomi-camera-viewer) by
Luboš Hnaníček and contributors (MIT), which derives from
[go2rtc](https://github.com/AlexxIT/go2rtc) by Alexey Khit (MIT). See
`bridge/NOTICE.md` and `bridge/LICENSE`; the go2rtc notice is in
`bridge/internal/LICENSE.go2rtc`.

The AAR is not in version control: build it once after cloning, and again when
`bridge/` changes. The launcher build does not need it (see
`docs/ARCHITECTURE.md`, "Camera alerts").

Requirements: Go 1.26 or newer, the Android NDK r27 (`ndk;27.2.12479018`), and
gomobile (`go install golang.org/x/mobile/cmd/gomobile@latest`, then
`gomobile init`).

```bash
export ANDROID_HOME=/path/to/Android/Sdk
camera/build-bridge.sh
```

The bridge exposes JSON in and JSON out (`xmbridge.Xmbridge.call`) plus one
`xmbridge.Stream` per live camera session; `bridge/mobile/mobile.go` documents
both. It is built for `arm64-v8a`, `armeabi-v7a` and `x86_64`, with a minimum of
Android 8.0 (API 26), which is also where Aerial offers camera alerts.

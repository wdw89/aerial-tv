#!/usr/bin/env bash
# Build the Xiaomi camera protocol bridge into app/libs/mxiangbridge.aar.
#
# The bridge is Go (gomobile): see camera/bridge/NOTICE.md for the MIT sources it
# comes from. Needs Go 1.26+, gomobile on PATH (`go install
# golang.org/x/mobile/cmd/gomobile@latest`, then `gomobile init` once) and NDK
# r27. Builds the ABIs TVs and the x86_64 emulator actually run; a 32-bit ARM
# userland is still common on TV sticks.
set -euo pipefail

root="$(cd "$(dirname "$0")" && pwd)"
: "${ANDROID_HOME:?set ANDROID_HOME to the Android SDK}"
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
[ -d "$ndk" ] || { echo "NDK not found at $ndk (sdkmanager 'ndk;27.2.12479018')" >&2; exit 1; }
command -v gomobile >/dev/null || { echo "gomobile not found; see the comment at the top" >&2; exit 1; }

mkdir -p "$root/../app/libs"
cd "$root/bridge/mobile"
ANDROID_NDK_HOME="$ndk" gomobile bind \
    -target=android/arm64,android/arm,android/amd64 \
    -androidapi 26 \
    -ldflags=-extldflags=-Wl,-z,max-page-size=16384 \
    -o "$root/../app/libs/mxiangbridge.aar" \
    .
echo "wrote $root/../app/libs/mxiangbridge.aar"

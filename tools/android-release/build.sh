#!/bin/bash
# 建置可以公開下載的 Android 安裝檔：用正式金鑰簽章、不含臺北捷運 API 帳密。只建置，不上傳。
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root/android"
[[ -f keystore.properties ]] || { echo "還沒有正式金鑰，先執行 tools/android-release/create-keystore.sh" >&2; exit 1; }

sdk="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null)}"
sdk="${sdk:-$HOME/Library/Android/sdk}"
apksigner="$(ls "$sdk"/build-tools/*/apksigner | sort -V | tail -1)"

./gradlew :app:assembleRelease -PpublicRelease -q

apk=app/build/outputs/apk/release/app-release.apk
if unzip -Z1 "$apk" | grep -qi 'TRTCAPI'; then echo "安裝檔裡有臺北捷運 API 帳密，停止。" >&2; exit 1; fi
certs="$("$apksigner" verify --print-certs "$apk")"
if grep -q 'CN=Android Debug' <<<"$certs"; then echo "安裝檔是用 debug 金鑰簽的，停止。" >&2; exit 1; fi

version="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)"
out="build/dist/TaiwanTransit-android-$version.apk"
mkdir -p build/dist
cp "$apk" "$out"
echo "安裝檔：$root/android/$out"
echo "Release 標籤：android-v$version"
shasum -a 256 "$out"

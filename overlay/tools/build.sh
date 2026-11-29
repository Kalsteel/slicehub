#!/usr/bin/env bash
# Builds the SliceHub APK on a GitHub Actions runner (ubuntu-latest).
# Takes the newest OrcaSlicer-Mobile release, reuses its compiled slicing engine,
# adds the SliceHub screens on top and builds a signed APK into ./_out/.
set -euo pipefail

UPSTREAM="${UPSTREAM:-CodeMasterCody3D/OrcaSlicer-Mobile}"
ROOT="$(pwd)"
OVERLAY="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$ROOT/_work"
OUT="$ROOT/_out"
rm -rf "$WORK" "$OUT"
mkdir -p "$WORK/release" "$OUT"

TAG="${UPSTREAM_TAG:-}"
if [[ -z "$TAG" ]]; then
  TAG="$(gh release view --repo "$UPSTREAM" --json tagName -q .tagName)"
fi
echo "::notice::Using OrcaSlicer-Mobile release $TAG"

echo "--- Downloading the official release APK (for its compiled slicing engine)"
gh release download "$TAG" --repo "$UPSTREAM" --pattern '*.apk' --dir "$WORK/release"
APK="$(ls "$WORK"/release/*.apk | head -n 1)"
echo "Release APK: $APK"

echo "--- Getting the matching source code"
# EventBus and SAPIL are git submodules, so they have to be cloned too.
if ! git clone --depth 1 --branch "$TAG" --recurse-submodules --shallow-submodules "https://github.com/$UPSTREAM.git" "$WORK/src"; then
  echo "::warning::Tag $TAG not found as a git ref, using the default branch instead"
  rm -rf "$WORK/src"
  git clone --depth 1 --recurse-submodules --shallow-submodules "https://github.com/$UPSTREAM.git" "$WORK/src"
fi
(cd "$WORK/src" && git submodule update --init --recursive)
for m in EventBus SAPIL; do
  if [[ -z "$(ls -A "$WORK/src/$m" 2>/dev/null)" ]]; then
    echo "::error::Submodule $m is empty"; exit 1
  fi
done

if [[ ! -f "$OVERLAY/slicehub.keystore" ]]; then
  base64 -d "$OVERLAY/slicehub.keystore.b64" > "$OVERLAY/slicehub.keystore"
fi

echo "--- Drawing the app icon"
if ! command -v rsvg-convert > /dev/null; then sudo apt-get update -qq > /dev/null && sudo apt-get install -y -qq librsvg2-bin > /dev/null; fi
for d in mdpi:48 hdpi:72 xhdpi:96 xxhdpi:144 xxxhdpi:192; do
  n="${d%%:*}"; px="${d##*:}"
  mkdir -p "$OVERLAY/res/mipmap-$n"
  rsvg-convert -w "$px" -h "$px" "$OVERLAY/icon/slicehub_icon.svg" -o "$OVERLAY/res/mipmap-$n/slicehub_icon.png"
  cp "$OVERLAY/res/mipmap-$n/slicehub_icon.png" "$OVERLAY/res/mipmap-$n/slicehub_icon_round.png"
done

python3 "$OVERLAY/tools/extract_native.py" "$APK" "$WORK/src"
python3 "$OVERLAY/tools/apply.py" "$WORK/src" "$OVERLAY"

echo "--- Android SDK packages"
SDKMANAGER="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager"
(yes || true) | "$SDKMANAGER" --licenses > /dev/null 2>&1 || true
"$SDKMANAGER" "platforms;android-35" "build-tools;35.0.0" "ndk;23.1.7779620" > /dev/null

echo "--- Building"
cd "$WORK/src"
chmod +x gradlew
./gradlew assembleRelease -PusePrebuiltNative=true --no-daemon --stacktrace

cp app/build/outputs/apk/release/*.apk "$OUT/"
ls -la "$OUT"
echo "$TAG" > "$OUT/UPSTREAM_TAG.txt"

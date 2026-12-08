#!/usr/bin/env bash
# Builds the debug APK in WSL and installs it on the phone plugged into the laptop.
# WSL cannot see USB devices, so this uses the Windows adb.exe; it copies the APK to a
# Windows folder first because adb.exe reads Windows paths.
#   scripts/install-on-phone.sh          build, install, open the home screen
#   scripts/install-on-phone.sh --no-build   only install the last build
set -euo pipefail
cd "$(dirname "$0")/.."

export JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk-17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$JAVA_HOME/bin:$PATH"

WIN_PROFILE=$(wslpath "$(cmd.exe /c 'echo %USERPROFILE%' 2>/dev/null | tr -d '\r')")
ADB="${ADB:-$WIN_PROFILE/Android/platform-tools/adb.exe}"
PACKAGE=app.olauncher.debug

if [ "${1:-}" != "--no-build" ]; then
  ./gradlew assembleDebug --console=plain -q
fi

APK=$(ls -t app/build/outputs/apk/debug/*.apk | head -1)
DEST="$WIN_PROFILE/Android/jauncher-debug.apk"
cp "$APK" "$DEST"

if ! "$ADB" get-state >/dev/null 2>&1; then
  echo "No phone found. Plug it in, turn on USB debugging and allow this laptop on the phone." >&2
  "$ADB" devices >&2
  exit 1
fi

"$ADB" install -r "$(wslpath -w "$DEST")"
# Jauncher is the launcher, so pressing home shows the new build
"$ADB" shell am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null
echo "Installed $PACKAGE from $APK"

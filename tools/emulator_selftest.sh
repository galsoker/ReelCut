#!/usr/bin/env bash
# Installs the release APK on an emulator, pushes a speech sample and runs the app's built-in
# self-test (fast transcription with the minified release code). Fails on a crash or a wrong result.
set -uo pipefail
PKG=il.reelcut.app
APK=$(ls apk/*.apk | head -1)
adb install -r "$APK" || exit 1
start() { adb shell am start -W -n $PKG/.android.MainActivity --ez reelcut_selftest true >/dev/null; }
start; sleep 8; adb shell am force-stop $PKG     # first start creates the app's external files folder
adb push sample/gaps16.f32 /sdcard/Android/data/$PKG/files/selftest.f32 || exit 1
adb logcat -c
start
for i in $(seq 1 150); do
  L=$(adb logcat -d -v brief REELCUT_SELFTEST:V AndroidRuntime:E DEBUG:F '*:S')
  if echo "$L" | grep -q "REELCUT_SELFTEST.*OK"; then echo "$L" | grep REELCUT_SELFTEST; exit 0; fi
  if echo "$L" | grep -qE "REELCUT_SELFTEST.*FAIL|FATAL EXCEPTION|Fatal signal|Abort message"; then echo "$L"; exit 1; fi
  sleep 4
done
echo "timeout"; adb logcat -d | tail -150; exit 1

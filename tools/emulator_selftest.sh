#!/usr/bin/env bash
# Installs the release APK on an emulator, pushes a speech sample and runs the app's built-in
# self-test (fast transcription with the minified release code). Fails on a crash or a wrong result.
set -uo pipefail
PKG=il.reelcut.app
APK=$(ls apk/*.apk | head -1)
adb install -r "$APK" || exit 1
adb shell getprop ro.product.cpu.abilist
adb push sample/gaps16.f32 /data/local/tmp/reelcut_selftest.f32 && adb shell chmod 644 /data/local/tmp/reelcut_selftest.f32
adb logcat -c
adb shell am start -W -n $PKG/.android.MainActivity --ez reelcut_selftest true
sleep 5
PID=$(adb shell pidof $PKG | tr -d '\r')
echo "app pid: ${PID:-none}"
for i in $(seq 1 270); do
  L=$(adb logcat -d -v brief REELCUT_SELFTEST:V AndroidRuntime:E DEBUG:F libc:F '*:S')
  if echo "$L" | grep -q "REELCUT_SELFTEST.*OK"; then echo "$L" | grep REELCUT_SELFTEST; exit 0; fi
  if echo "$L" | grep -qE "REELCUT_SELFTEST.*FAIL|FATAL EXCEPTION|Fatal signal|Abort message"; then echo "$L"; adb logcat -d | grep -E "reelcut|DEBUG|libc" | tail -80; exit 1; fi
  if [ $((i % 30)) -eq 0 ]; then echo "waiting ${i}x4s; pid now: $(adb shell pidof $PKG | tr -d '\r')"; echo "$L" | tail -3; fi
  sleep 4
done
echo "timeout"; adb logcat -d | grep -iE "reelcut|onnx|AndroidRuntime|ActivityManager" | tail -120; exit 1

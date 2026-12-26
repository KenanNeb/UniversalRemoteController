#!/bin/bash
# Runs inside the emulator step: installs the app, walks through it and collects pictures.
set -e
adb install -r app/build/outputs/apk/release/app-release.apk
adb install -r walk/build/outputs/apk/walk/walk-walk.apk
adb logcat -c
set +e
adb shell am instrument -w urc.walk/androidx.test.runner.AndroidJUnitRunner | tee test.txt
mkdir -p shots
adb pull /sdcard/Android/data/urc.walk/files/shots shots/
adb logcat -d | grep -E "AndroidRuntime|FATAL|urc" | tail -60 > crash.txt
grep -q "^OK (" test.txt

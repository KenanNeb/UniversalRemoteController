#!/bin/bash
# Runs inside the emulator step: installs the app, walks through it and collects pictures.
set -e
adb install -r app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/androidTest/release/app-release-androidTest.apk
adb logcat -c
set +e
adb shell am instrument -w com.universalremote.pult.test/androidx.test.runner.AndroidJUnitRunner | tee test.txt
mkdir -p shots
adb pull /sdcard/Android/data/com.universalremote.pult/files/shots shots/
adb logcat -d | grep -E "AndroidRuntime|FATAL|urc" | tail -60 > crash.txt
grep -q "^OK (" test.txt

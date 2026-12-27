#!/bin/bash
# Builds the iPhone app on a Mac. "device" makes UniversalPult.ipa without a signature (Sideloadly signs it),
# "simulator" makes UniversalPult.app for the simulator. Result in ios/build/out, which must not hold an older one.
set -e
cd "$(dirname "$0")/.."
export URC_CORE_ONLY=1 URC_IPHONE=1
out=$PWD/ios/build/out
app="$out/$1/Payload/UniversalPult.app"
[ -e "$app" ] && { echo "$app is already there"; exit 1; }
if [ "$1" = device ]; then
  ./gradlew :ios:linkReleaseExecutableIosArm64 --stacktrace
  bin=ios/build/bin/iosArm64/releaseExecutable
else
  ./gradlew :ios:linkDebugExecutableIosSimulatorArm64 --stacktrace
  bin=ios/build/bin/iosSimulatorArm64/debugExecutable
fi
mkdir -p "$app"
cp "$bin/UniversalPult.kexe" "$app/UniversalPult"; chmod +x "$app/UniversalPult"
cp ios/Info.plist ios/icons/*.png "$app/"
cp -r app/src/main/assets/irdb "$app/irdb"
if [ -d "$bin/compose-resources" ]; then cp -r "$bin/compose-resources" "$app/"; fi
plutil -convert binary1 "$app/Info.plist"
if [ "$1" = device ]; then (cd "$out/device" && zip -qry ../UniversalPult.ipa Payload); ls -la "$out"; else codesign -s - -f "$app"; fi

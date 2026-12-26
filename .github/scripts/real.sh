#!/bin/bash
# $1 is REAL_ADB or REAL_TV
export "$1=1"
adb -s emulator-5554 shell getprop ro.build.fingerprint
if [ "$1" = REAL_TV ]; then
  adb -s emulator-5554 shell pm list packages | grep -iE "remote|tvservice"
  # The service starts some time after boot.
  for i in $(seq 1 30); do adb -s emulator-5554 shell "cat /proc/net/tcp6 /proc/net/tcp" | grep -qi ":1942 " && break; sleep 3; done
  adb -s emulator-5554 shell "cat /proc/net/tcp6 /proc/net/tcp" | grep -iE ":(1942|1943) " || echo "TV remote ports are not open"
fi
code=0
./gradlew :core:test --tests '*RealAndroidTest*' --rerun || code=1
if [ "$code$1" = 1REAL_TV ]; then
  adb -s emulator-5554 shell "cat /proc/net/tcp6 /proc/net/tcp" | grep -iE ":(1942|1943) "
  adb -s emulator-5554 logcat -d | grep -iE "atv|remote.service|tvremote|ssl|FATAL|AndroidRuntime" | tail -80
fi
exit $code

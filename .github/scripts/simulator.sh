#!/bin/bash
# Installs the iPhone app in the simulator, runs its own check and takes pictures of the screens.
set -ex
# Pictures also go into the log as small text, so they can be looked at without downloading.
show() { sips -s format jpeg -s formatOptions 35 -Z 700 "shots-iphone/$1.png" --out /tmp/s.jpg > /dev/null; echo "PICTURE $1 $(base64 -i /tmp/s.jpg | tr -d '\n')"; }
cleanup() { kill $(jobs -p) 2> /dev/null || true; }
trap cleanup EXIT
app=ios/build/out/simulator/Payload/UniversalPult.app; id=com.universalremote.pult
phone=$(xcrun simctl list devices available | grep -oE "iPhone 16 \([0-9A-F-]{36}\)" | head -1 | grep -oE "[0-9A-F-]{36}")
xcrun simctl boot "$phone"; xcrun simctl bootstatus "$phone" -b
xcrun simctl status_bar "$phone" override --time 9:41 || true
xcrun simctl install "$phone" "$app"
mkdir -p shots-iphone

# A device with its own certificate that also asks for one, as Google TV does.
ssl="$(brew --prefix openssl@3)/bin/openssl"
"$ssl" req -x509 -newkey rsa:2048 -nodes -keyout /tmp/k.pem -out /tmp/c.pem -days 3000 -subj "/CN=test" 2>/dev/null
"$ssl" s_server -accept 14466 -cert /tmp/c.pem -key /tmp/k.pem -verify 1 -rev > /tmp/server.txt 2>&1 &
sleep 2
export SIMCTL_CHILD_URC_PORT=14466
SIMCTL_CHILD_URC_CHECK=core xcrun simctl launch --console "$phone" $id > check.txt 2>&1 < /dev/null &
for i in $(seq 1 60); do grep -q "CHECK end" check.txt && break; sleep 2; done
xcrun simctl io "$phone" screenshot shots-iphone/home.png; show home
xcrun simctl terminate "$phone" $id || true
echo "--- app"; grep -v "^$" check.txt | tail -60
echo "--- server"; tail -40 /tmp/server.txt

for s in add vehicles brands try settings helicopter; do
  SIMCTL_CHILD_URC_CHECK=$s xcrun simctl launch --terminate-running-process "$phone" $id
  sleep 7
  xcrun simctl io "$phone" screenshot shots-iphone/$s.png; show $s
  xcrun simctl spawn "$phone" launchctl list | grep -q $id || { echo "The app is not running after $s"; exit 1; }
done
grep -q "CHECK end" check.txt && ! grep -q "FAILED" check.txt

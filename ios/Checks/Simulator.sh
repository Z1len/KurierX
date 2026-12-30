#!/bin/bash
# Non-interactive check for an isolated CI simulator. No sign-in, camera or external account.
set -euo pipefail
: "${RUNNER_TEMP:?Run this check on the CI runner}"
app="$HOME/kx-derived/Build/Products/Debug-iphonesimulator/KurierX.app"
id="$(xcrun simctl list -j devices available | python3 -c 'import json,sys
d=json.load(sys.stdin)["devices"]
runtimes = sorted([k for k in d if ".iOS-" in k], key=lambda k: (".iOS-18-" in k,k),reverse=True)
available=[v for k in runtimes for v in d[k] if v["name"].startswith("iPhone")]
print(next((v for v in available if v["name"].endswith(" Pro")),available[0])["udid"])')"
echo "Starting simulator $id"
xcrun simctl boot "$id"
trap 'xcrun simctl shutdown "$id" || true' EXIT
xcrun simctl bootstatus "$id"
xcrun simctl install "$id" "$app"
pid="$(xcrun simctl launch "$id" cz.courierledger.ios -kxGuideSeen YES -kxSplash NO | awk '{print $NF}')"
for delay in 1 2 3 4; do sleep "$delay"; kill -0 "$pid"; done
xcrun simctl io "$id" screenshot "$RUNNER_TEMP/shift.png"
kill -0 "$pid"

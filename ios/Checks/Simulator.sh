#!/bin/bash
# Non-interactive check for an isolated CI simulator. No sign-in, camera or external account.
set -euo pipefail
: "${RUNNER_TEMP:?Run this check on the CI runner}"
app="$HOME/kx-derived/Build/Products/Debug-iphonesimulator/KurierX.app"
id="$(xcrun simctl list -j devices available | python3 -c 'import json,sys
d=json.load(sys.stdin)["devices"]
available=[v for k in sorted(d,reverse=True) if ".iOS-" in k for v in d[k] if v["name"].startswith("iPhone")]
print(next((v for v in available if v["name"].endswith(" Pro")),available[0])["udid"])')"
xcrun simctl boot "$id" || xcrun simctl bootstatus "$id" -b
trap 'xcrun simctl shutdown "$id" || true' EXIT
xcrun simctl bootstatus "$id" -b
xcrun simctl install "$id" "$app"
pid="$(xcrun simctl launch "$id" cz.courierledger.ios -kxGuideSeen YES -kxSplash NO | awk '{print $NF}')"
for delay in 1 2 3 4; do sleep "$delay"; kill -0 "$pid"; done
xcrun simctl io "$id" screenshot "$RUNNER_TEMP/shift.png"
kill -0 "$pid"

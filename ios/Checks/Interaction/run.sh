#!/bin/bash
# Run genuine XCTest touches on a simulator already booted by the caller.
# This script does not create, erase, shut down, or select a different device.
set -euo pipefail
cd "$(dirname "$0")/../.."

: "${KX_SIMULATOR_UDID:?Set KX_SIMULATOR_UDID to the existing booted iPhone simulator.}"
: "${RUNNER_TEMP:?Set RUNNER_TEMP to the verification artifact directory.}"
test -d "$RUNNER_TEMP"

result_path="${KX_INTERACTION_RESULT:-$RUNNER_TEMP/interaction-tests.xcresult}"
if [ -e "$result_path" ]; then
  echo "Interaction result already exists. Set KX_INTERACTION_RESULT to a new path." >&2
  exit 2
fi

xcrun simctl list devices available --json > "$RUNNER_TEMP/interaction-devices.json"
python3 - "$RUNNER_TEMP/interaction-devices.json" "$KX_SIMULATOR_UDID" <<'PY'
import json
import sys

with open(sys.argv[1]) as stream:
    devices = [item for group in json.load(stream)["devices"].values() for item in group]
matching = [item for item in devices if item.get("udid") == sys.argv[2]]
if len(matching) != 1 or matching[0].get("state") != "Booted":
    raise SystemExit("The requested interaction-test simulator is not booted and available.")
print("Interaction checks use the caller's booted simulator:", matching[0]["name"])
PY

# exec keeps the caller's bounded child-process timeout attached to xcodebuild
# itself. A tee pipeline would leave it running after only the shell was stopped.
exec xcodebuild -project KurierX.xcodeproj -scheme KurierXInteraction \
  -configuration Debug -destination "platform=iOS Simulator,id=$KX_SIMULATOR_UDID" \
  -derivedDataPath "${KX_DERIVED_DATA:-$HOME/kx-derived}" \
  -resultBundlePath "$result_path" \
  -parallel-testing-enabled NO -maximum-concurrent-test-simulator-destinations 1 \
  -test-timeouts-enabled YES -default-test-execution-time-allowance 180 \
  -maximum-test-execution-time-allowance 300 \
  CODE_SIGNING_ALLOWED=NO ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" \
  COMPILER_INDEX_STORE_ENABLE=NO test > "$RUNNER_TEMP/interaction-tests.log" 2>&1

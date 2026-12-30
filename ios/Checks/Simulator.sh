#!/bin/bash
# Non-interactive check for an isolated CI simulator. No sign-in, camera or external account.
set -euo pipefail
: "${RUNNER_TEMP:?Run this check on the CI runner}"
app="$HOME/kx-derived/Build/Products/Debug-iphonesimulator/KurierX.app"
bundle="cz.courierledger.ios"
started="$(date +%s)"
device_spec="$(xcrun simctl list -j devices available | python3 -c 'import json,sys
d=json.load(sys.stdin)["devices"]
runtimes = sorted([k for k in d if ".iOS-" in k], key=lambda k: (".iOS-18-" in k,k),reverse=True)
available=[(v,k) for k in runtimes for v in d[k] if v["name"].startswith("iPhone")]
if not available: raise SystemExit("No available iPhone simulator runtime")
device,runtime=next((v for v in available if v[0]["name"].endswith(" Pro")),available[0])
print(device["deviceTypeIdentifier"],runtime)')"
read -r device_type runtime <<< "$device_spec"
# A new device gives the first launch real default preferences without deleting any existing simulator's data.
id="$(xcrun simctl create "KurierX launch check $$" "$device_type" "$runtime")"
cleanup() {
  xcrun simctl shutdown "$id" >/dev/null 2>&1 || true
  xcrun simctl delete "$id" >/dev/null 2>&1 || true
}
trap cleanup EXIT
echo "Starting isolated simulator $id"
xcrun simctl boot "$id"
xcrun simctl bootstatus "$id" -b
xcrun simctl install "$id" "$app"

# Native macOS Vision verifies actual app text, not a pixel-count approximation or only a live PID.
cat > "$RUNNER_TEMP/kx-visible-ui.swift" <<'SWIFT'
import Foundation
import Vision

let phase = CommandLine.arguments[2]
let request = VNRecognizeTextRequest()
request.recognitionLevel = .accurate
request.usesLanguageCorrection = false
let supported = try request.supportedRecognitionLanguages()
request.recognitionLanguages = ["ru-RU", "en-US"].filter { supported.contains($0) }
try VNImageRequestHandler(url: URL(fileURLWithPath: CommandLine.arguments[1])).perform([request])
let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
print(lines.joined(separator: "\n"))
let text = lines.joined(separator: " ").folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "ru_RU"))
  .filter { $0.isLetter || $0.isNumber }
let expected = phase == "first-launch" ? ["какпользоваться", "понятноначатьработу", "начнисмену"] : ["fuelfinder", "смена", "трасса"]
let found = expected.filter { text.contains($0) }
print("UI \(phase): \(found.count)/\(expected.count) expected labels visible: \(found.joined(separator: ", "))")
// First launch must reach the tutorial; the control launch must show the home tab bar.
let passed = phase == "first-launch" ? found.contains("какпользоваться") && found.count >= 2 : found.contains("fuelfinder") && found.count >= 2
if !passed {
  fputs("Expected app UI not visible; inspect the screenshot and recognized text.\n", stderr)
  exit(1)
}
SWIFT
xcrun swiftc "$RUNNER_TEMP/kx-visible-ui.swift" -o "$RUNNER_TEMP/kx-visible-ui"

diagnostics() {
  local phase="$1"
  xcrun simctl io "$id" screenshot "$RUNNER_TEMP/$phase-failure.png" >/dev/null 2>&1 || true
  xcrun simctl spawn "$id" log show --style compact --last 3m \
    --predicate 'process == "KurierX" OR eventMessage CONTAINS[c] "cz.courierledger.ios"' \
    > "$RUNNER_TEMP/$phase-runtime.log" 2>&1 || true
  python3 - "$RUNNER_TEMP/$phase-crashes" "$started" <<'PY'
from pathlib import Path
import shutil, sys
destination = Path(sys.argv[1])
for path in (Path.home() / "Library/Logs/DiagnosticReports").glob("KurierX*"):
    if path.is_file() and path.suffix in {".ips", ".crash"} and path.stat().st_mtime >= int(sys.argv[2]) - 5:
        destination.mkdir(exist_ok=True)
        shutil.copy2(path, destination / path.name)
PY
  echo "Diagnostics saved for $phase in $RUNNER_TEMP"
}

check_launch() {
  local phase="$1"
  shift
  echo "Checking $phase"
  if ! xcrun simctl launch "$id" "$bundle" "$@" > "$RUNNER_TEMP/$phase-launch.log" 2>&1; then
    diagnostics "$phase"
    return 1
  fi
  local pid
  pid="$(awk '/: [0-9]+$/ {pid=$NF} END {print pid}' "$RUNNER_TEMP/$phase-launch.log")"
  if [[ ! "$pid" =~ ^[0-9]+$ ]]; then
    diagnostics "$phase"
    return 1
  fi
  # Includes the splash timeout and the first-run tutorial presentation.
  for delay in 1 2 3 4 5; do
    sleep "$delay"
    if ! kill -0 "$pid" 2>/dev/null; then
      diagnostics "$phase"
      return 1
    fi
  done
  xcrun simctl io "$id" screenshot "$RUNNER_TEMP/$phase.png"
  if ! "$RUNNER_TEMP/kx-visible-ui" "$RUNNER_TEMP/$phase.png" "$phase" > "$RUNNER_TEMP/$phase-ui.txt" 2>&1; then
    cat "$RUNNER_TEMP/$phase-ui.txt"
    diagnostics "$phase"
    return 1
  fi
  tail -n 1 "$RUNNER_TEMP/$phase-ui.txt"
  if ! kill -0 "$pid" 2>/dev/null; then
    diagnostics "$phase"
    return 1
  fi
}

launch_checks_failed=0
check_launch first-launch || launch_checks_failed=1
xcrun simctl terminate "$id" "$bundle" >/dev/null 2>&1 || true
check_launch shift -kxGuideSeen YES -kxSplash NO || launch_checks_failed=1
exit "$launch_checks_failed"

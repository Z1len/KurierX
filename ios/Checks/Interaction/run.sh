#!/bin/bash
# Run genuine XCTest touches on a simulator already booted by the caller.
# This script does not create, erase, shut down, or select a different device.
set -euo pipefail
cd "$(dirname "$0")/../.."

interaction_mode="run"
if [ "$#" -gt 1 ]; then
  echo "Usage: Checks/Interaction/run.sh [--check-products]" >&2
  exit 2
fi
case "${1:-}" in
  "") : "${KX_SIMULATOR_UDID:?Set KX_SIMULATOR_UDID to the existing booted iPhone simulator.}" ;;
  --check-products) interaction_mode="products" ;;
  *) echo "Usage: Checks/Interaction/run.sh [--check-products]" >&2; exit 2 ;;
esac
: "${RUNNER_TEMP:?Set RUNNER_TEMP to the verification artifact directory.}"
test -d "$RUNNER_TEMP"

result_path="${KX_INTERACTION_RESULT:-$RUNNER_TEMP/interaction-tests.xcresult}"
derived_data="${KX_DERIVED_DATA:-$HOME/kx-derived}"
if [ "$interaction_mode" = "run" ] && [ -e "$result_path" ]; then
  echo "Interaction result already exists. Set KX_INTERACTION_RESULT to a new path." >&2
  exit 2
fi

if [ "$interaction_mode" = "run" ]; then
  xcrun simctl list devices available --json > "$RUNNER_TEMP/interaction-devices.json"
fi
python3 - "$RUNNER_TEMP/interaction-devices.json" "${KX_SIMULATOR_UDID:-}" "$derived_data" "$RUNNER_TEMP" "$interaction_mode" <<'PY'
import json
import os
from pathlib import Path
import plistlib
import shutil
import sys

def fail(message):
    raise SystemExit("Interaction preflight failed: " + message)

device = None
if sys.argv[5] == "run":
    with open(sys.argv[1]) as stream:
        devices = [item for group in json.load(stream)["devices"].values() for item in group]
    matching = [item for item in devices if item.get("udid") == sys.argv[2]]
    if len(matching) != 1 or matching[0].get("state") != "Booted":
        fail("the requested simulator is not booted and available.")
    device = {"name": matching[0]["name"], "udid": sys.argv[2]}

products = Path(sys.argv[3]).expanduser().resolve() / "Build/Products"
output = Path(sys.argv[4])
app = products / "Debug-iphonesimulator/KurierX.app"
host = products / "Debug-iphonesimulator/KXInteractionTests-Runner.app"
bundle = host / "PlugIns/KXInteractionTests.xctest"

def inspect_bundle(path):
    if not path.is_dir() or not (path / "Info.plist").is_file():
        fail(f"missing built bundle or Info.plist: {path}. Run build-for-testing first.")
    try:
        with (path / "Info.plist").open("rb") as stream:
            info = plistlib.load(stream)
    except Exception as error:
        fail(f"cannot read {path / 'Info.plist'}: {error}")
    executable = info.get("CFBundleExecutable")
    if not isinstance(executable, str) or not executable or Path(executable).name != executable:
        fail(f"invalid CFBundleExecutable in {path}.")
    binary = path / executable
    if not binary.is_file() or not os.access(binary, os.X_OK):
        fail(f"missing executable: {binary}. Run build-for-testing first.")
    return {"path": str(path), "executable": str(binary),
            "identifier": info.get("CFBundleIdentifier"),
            "version": info.get("CFBundleShortVersionString"), "build": info.get("CFBundleVersion")}

built = {name: inspect_bundle(path) for name, path in (("app", app), ("runner", host), ("tests", bundle))}
manifests = sorted(products.glob("KurierXInteraction*.xctestrun"))
if len(manifests) != 1:
    fail(f"expected exactly one KurierXInteraction .xctestrun in {products}, found {len(manifests)}. "
         "Build into a directory containing only the current scheme's test metadata.")
manifest = manifests[0]
# Preserve the actual build metadata even if its format or paths fail validation.
shutil.copyfile(manifest, output / "interaction-built.xctestrun")
try:
    with manifest.open("rb") as stream:
        metadata = plistlib.load(stream)
except Exception as error:
    fail(f"cannot read test metadata {manifest}: {error}")

# Xcode emits format 1 for schemes without a test plan and format 2 for plans.
version = metadata.get("__xctestrun_metadata__", {}).get("FormatVersion", 1)
if version == 1:
    targets = [(name, value) for name, value in metadata.items()
               if not name.startswith("__") and isinstance(value, dict) and "TestBundlePath" in value]
elif version == 2:
    configurations = metadata.get("TestConfigurations", [])
    targets = [(target.get("BlueprintName"), target)
               for configuration in configurations if configuration.get("IsEnabled", True)
               for target in configuration.get("TestTargets", [])]
else:
    fail(f"unsupported .xctestrun format {version}.")
if len(targets) != 1 or targets[0][0] != "KXInteractionTests":
    fail("test metadata must enable exactly the KXInteractionTests target.")
target = targets[0][1]
if target.get("IsUITestBundle") is not True:
    fail("KXInteractionTests metadata does not describe a UI-test bundle.")
if target.get("SkipTestIdentifiers") or target.get("OnlyTestIdentifiers"):
    fail("test metadata filters test cases; the complete interaction suite is required.")

def resolve_metadata_path(key):
    value = target.get(key)
    if not isinstance(value, str) or not value:
        fail(f"missing {key} in {manifest}.")
    value = value.replace("__TESTROOT__", str(products)).replace("__TESTHOST__", str(host))
    if "__" in value:
        fail(f"unsupported path placeholder in {key}: {value}.")
    return Path(value).resolve()

for key, expected in (("TestHostPath", host), ("TestBundlePath", bundle), ("UITargetAppPath", app)):
    if resolve_metadata_path(key) != expected.resolve():
        fail(f"{key} does not refer to the expected bundle in this DerivedData directory.")

report = {"mode": sys.argv[5], "device": device,
          "manifest": str(manifest), "format": version, "products": built}
(output / "interaction-products.json").write_text(json.dumps(report, indent=2) + "\n")
(output / "interaction-xctestrun.txt").write_text(str(manifest) + "\n")
print("Interaction preflight passed: ready app, runner, test bundle and matching .xctestrun.")
if device:
    print("Interaction checks use the caller's booted simulator:", device["name"])
PY
if [ "$interaction_mode" = "products" ]; then
  exit 0
fi
IFS= read -r xctestrun_path < "$RUNNER_TEMP/interaction-xctestrun.txt"

# exec keeps the caller's bounded child-process timeout attached to xcodebuild
# itself. A tee pipeline would leave it running after only the shell was stopped.
exec xcodebuild test-without-building -xctestrun "$xctestrun_path" \
  -destination "platform=iOS Simulator,id=$KX_SIMULATOR_UDID" \
  -resultBundlePath "$result_path" \
  -parallel-testing-enabled NO -maximum-concurrent-test-simulator-destinations 1 \
  -test-timeouts-enabled YES -default-test-execution-time-allowance 180 \
  -maximum-test-execution-time-allowance 300 \
  > "$RUNNER_TEMP/interaction-tests.log" 2>&1

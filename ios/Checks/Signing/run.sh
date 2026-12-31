#!/bin/bash
# Inspect Xcode's Simulator products; never re-sign or rewrite the binaries.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${RUNNER_TEMP:?Set RUNNER_TEMP to the verification artifact directory.}"
derived_data="${KX_DERIVED_DATA:-$HOME/kx-derived}"
python3 Checks/Signing/verify.py "$derived_data/Build/Products/Debug-iphonesimulator" "$RUNNER_TEMP"

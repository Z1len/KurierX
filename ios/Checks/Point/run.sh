#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
export MACOSX_DEPLOYMENT_TARGET=14.0
xcrun swiftc -O -swift-version 5 -parse-as-library Shared/KXPointSymbol.swift Shared/KXVision.swift Checks/Point/cases.swift -o "$work/check"
"$work/check" "$PWD/Checks/Point/icons.json"

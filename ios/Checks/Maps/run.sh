#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# Run the production cache, geocoding scheduler and ranking code with fake lookups.
# No network, customer addresses, simulator, Firebase or signing is required.
python3 - "$work" <<'PY'
from pathlib import Path
import sys
def section(name, first, last=None):
    raw = Path('App', name + '.swift').read_text()
    start = raw.index(first)
    end = raw.index(last, start) if last else len(raw)
    return raw[start:end]
parts = ['import Foundation\nimport CoreLocation']
parts.append(section('TripMaps', 'struct KXPoint:', 'struct TripNavigationPicker:'))
parts.append(section('TripMaps', 'struct TripShape:', '/// Uses anonymous distance samples only.'))
parts.append(section('FuelFinder', 'struct FuelStation:', 'struct FuelFinderView:'))
parts.append(Path('Checks/Maps/cases.swift').read_text())
Path(sys.argv[1], 'Checks.swift').write_text('\n'.join(parts))
PY
export MACOSX_DEPLOYMENT_TARGET=14.0
xcrun swiftc -swift-version 5 -parse-as-library "$work/Checks.swift" -o "$work/check"
"$work/check"

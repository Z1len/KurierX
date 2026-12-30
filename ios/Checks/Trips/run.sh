#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# Compile the production models and calculation code without linking the app, UI, Firebase or a simulator.
python3 - "$work" <<'PY'
from pathlib import Path
import re,sys
def section(name,start,stop=None):
    raw=Path('App',name+'.swift').read_text()
    first=raw.index(start)
    last=raw.index(stop,first) if stop else len(raw)
    return raw[first:last]
parts=['import Foundation\nimport SwiftUI\nimport SwiftData\nimport CoreLocation\nimport CryptoKit\nimport Security\nimport CommonCrypto']
parts.append(section('KurierXApp','enum Warehouse:'))
parts.append(section('More','struct KXRate:').split('\n}\n')[0]+'\n}')
parts.append(section('TripMaps','struct KXPoint:', 'struct TripNavigationPicker:'))
parts.append(section('TripMaps','struct TripShape:'))
parts.append(section('FuelFinder','struct FuelStation:','struct FuelFinderView:'))
marks=section('TripAddresses','enum KXFlag:', 'struct TripHints {')
parts.append(re.sub(r'static var uid: String\? \{[^\n]*', 'static var uid: String? { nil }', marks))
parts.append(section('PortalImport','@Model\nfinal class PortalReading','#if KX_BROADCAST'))
parts.append(section('RouteBoard','extension Customer {','private enum TripPanel:').replace('KXReaction.closed(route, context: context)',''))
parts.append(section('Backup','private protocol KXStoredRow:', 'private struct KXBackupFile:'))
parts.append(section('Backup','private enum KXArchiveCodec {','@MainActor\nenum KXAutoBackup'))
parts.append(Path('Checks/Trips/cases.swift').read_text())
Path(sys.argv[1],'Checks.swift').write_text('\n'.join(parts))
PY
cp stations.json "$work/stations.json"
export MACOSX_DEPLOYMENT_TARGET=14.0
xcrun swiftc -swift-version 5 -parse-as-library "$work/Checks.swift" -o "$work/check"
"$work/check" "$work"

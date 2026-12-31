#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# Exercise the exact parser and admission logic used by camera and photo import.
# Only persisted model/UI formatting dependencies are replaced with tiny values.
python3 - "$work" <<'PY'
from pathlib import Path
import sys
vision = Path('Shared/KXVision.swift').read_text()
scan = Path('App/LiveScan.swift').read_text()
parts = ['import Foundation\nimport CoreGraphics']
parts.append(Path('Checks/Capture/stubs.swift').read_text())
addresses = Path('App/TripAddresses.swift').read_text()
parts.append('enum AddressMark {\n' + addresses[addresses.index('  static func canonical('):addresses.index('  private static func digest(')] + '\n}')
ledger = Path('App/RouteBoard.swift').read_text()
parts.append(ledger[ledger.index('struct KXOrderIdentity {'):ledger.index('struct TripIssue:')])
parts.append(vision[vision.index('struct KXBox:'):vision.index('enum KXVision {')])
parts.append(vision[vision.index('enum KXText {'):])
parts.append(scan[scan.index('private struct KXScanCard:'):scan.index('private final class KXCamera:')])
parts.append(scan[scan.index('private struct KXDayRun:'):scan.index('private enum KXScanMode:')])
summary_start = scan.index('enum KXScanDraftFiles {')
summary_end = scan.index('\n}\n', summary_start) + 3
parts.append(scan[summary_start:summary_end])
parts.append(Path('Checks/Capture/cases.swift').read_text())
Path(sys.argv[1], 'Checks.swift').write_text('\n'.join(parts))
PY
export MACOSX_DEPLOYMENT_TARGET=14.0
xcrun swiftc -swift-version 5 -parse-as-library "$work/Checks.swift" -o "$work/check"
"$work/check"

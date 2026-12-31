#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Native Vision OCR over freshly drawn, fictional screens. No user photographs,
# OCR transcripts or handwritten recognition results are used by this check.
python3 - "$work" <<'PY'
from pathlib import Path
import sys

scan = Path('App/LiveScan.swift').read_text()
addresses = Path('App/TripAddresses.swift').read_text()
ledger = Path('App/RouteBoard.swift').read_text()
parts = ['import Foundation\nimport CoreGraphics\nimport CoreText\nimport ImageIO']
parts.append(Path('Shared/KXPointSymbol.swift').read_text())
parts.append(Path('Shared/KXVision.swift').read_text())
parts.append(Path('Checks/Capture/stubs.swift').read_text())
parts.append('enum AddressMark {\n' + addresses[addresses.index('  static func canonical('):addresses.index('  private static func digest(')] + '\n}')
parts.append(ledger[ledger.index('struct KXOrderIdentity {'):ledger.index('struct TripIssue:')])
parts.append(scan[scan.index('private struct KXScanCard:'):scan.index('private final class KXCamera:')])
parts.append(Path('Checks/VisionLayout/cases.swift').read_text())
Path(sys.argv[1], 'Checks.swift').write_text('\n'.join(parts))
PY

export MACOSX_DEPLOYMENT_TARGET=14.0
xcrun swiftc -swift-version 5 -parse-as-library "$work/Checks.swift" -o "$work/check"
result_dir="${RUNNER_TEMP:-$work}"
"$work/check" "$result_dir"

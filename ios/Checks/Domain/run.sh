#!/bin/bash
# Compile the production domain types without the SwiftData macros on Linux or macOS.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
python3 - "$work" <<'PY'
from pathlib import Path
import sys
a = Path('App/KurierXApp.swift').read_text()
b = Path('App/More.swift').read_text()
c = Path('App/RouteBoard.swift').read_text()
d = Path('App/TrainingQuestions.swift').read_text()
e = Path('Checks/Training/main.swift').read_text()
out = ['import Foundation']
out.append(a[a.index('enum Warehouse:'):a.index('func audit(')].replace('@Model','').replace('@Attribute(.unique) ',''))
out.append(b[b.index('struct KXRate:'):b.index('struct TutorialView:')])
out.append(c[c.index('struct TripIssue:'):c.index('@MainActor\nenum TripLedger')])
out.append(a[a.index('enum DataIntegrityService'):a.index('  static func repairSoftDeleteCascades')]+'}')
out.append(d)
out.append(e[e.index('var corpus'):e.index('let digest')])
out.append(Path('Checks/Domain/scenarios.txt').read_text())
Path(sys.argv[1],'main.swift').write_text('\n'.join(out))
PY
swiftc "$work/main.swift" -o "$work/KurierXChecks"
"$work/KurierXChecks"

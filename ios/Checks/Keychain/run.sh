#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# Compile the production decoder in isolation. The checks call no Security APIs.
python3 - "$work" <<'PY'
from pathlib import Path
import sys

source = Path('App/Design.swift').read_text()
start_marker = 'enum KeychainStore {'
end_marker = '\n@MainActor\nfinal class DeveloperAccess:'
if source.count(start_marker) != 1 or source.count(end_marker) != 1:
    raise SystemExit('Expected one KeychainStore enum and DeveloperAccess boundary')
start = source.index(start_marker)
end = source.index(end_marker, start)
parts = [
    'import Foundation\nimport Security',
    source[start:end],
    Path('Checks/Keychain/main.swift').read_text(),
]
Path(sys.argv[1], 'Checks.swift').write_text('\n'.join(parts))
PY
export MACOSX_DEPLOYMENT_TARGET=14.0
xcrun swiftc -swift-version 5 -parse-as-library "$work/Checks.swift" -o "$work/check"
"$work/check"

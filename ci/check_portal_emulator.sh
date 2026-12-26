#!/usr/bin/env bash
# Run on the disposable gallery emulator after both portal-preview APKs have been built.
set -euo pipefail
cd "$(dirname "$0")/.."
apk_dir=portal-preview/build/outputs/apk
runner=cz.courierledger.portalpreview.test/androidx.test.runner.AndroidJUnitRunner
out=$(mktemp)
cleanup() {
    local status=$?
    if (( status != 0 )); then
        echo "::error::Portal instrumentation failed (status $status)"
        adb shell pm list instrumentation | grep -F 'portalpreview' || true
        adb logcat -d -b crash -t 50 || true
        adb logcat -d -s TestRunner AndroidJUnitRunner AndroidRuntime | tail -100 || true
    fi
    rm -f -- "$out"
    exit "$status"
}
trap cleanup EXIT

adb install -r -t "$apk_dir/debug/portal-preview-debug.apk"
adb install -r -t "$apk_dir/androidTest/debug/portal-preview-debug-androidTest.apk"
timeout 180 adb shell am instrument -w -r "$runner" | tr -d '\r' | tee "$out"

# am instrument can exit successfully even if a test failed, crashed or was skipped.
python3 - "$out" <<'PY'
import re, sys
from pathlib import Path

log = Path(sys.argv[1]).read_text()
summary = re.search(r"^OK \((\d+) tests\)$", log, re.M)
codes = re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)$", log, re.M)
if not summary or not re.search(r"^INSTRUMENTATION_CODE: -1$", log, re.M):
    sys.exit("Portal test runner did not complete successfully")
count = int(summary.group(1))
if count < 5 or codes.count('0') != count or any(c.startswith('-') for c in codes):
    sys.exit(f"Missing, failed or skipped portal tests: {count} reported, status codes {codes}")
for suite in ("PortalHistoryTest", "PortalSessionTest", "PortalImageTest"):
    if f"INSTRUMENTATION_STATUS: class=cz.courierledger.portal.{suite}\n" not in log:
        sys.exit(f"Missing portal suite: {suite}")
print(f"KX verified portal history, session isolation and bundled OCR ({count} Android tests)")
PY

# Native interaction verification

`KurierXInteraction` is a separate UI-test scheme targeting the normal `KurierX`
application. The interaction screen exists only in DEBUG simulator builds and
uses the existing in-memory `-kxVerifyScreen interaction` entry point. It cannot
open a physical iPhone's fixture screen or access the normal persistent store.

The tests use real XCTest single taps and coordinate taps. They verify the full
44 × 44 pt icon target, ordinary button edges, keyboard focus and the first tap
on a button while the keyboard is visible. A second test opens production More,
opens production Settings, and uses the production Back button. No settings,
rates or account values are changed. Only fictional text and an in-memory
counter are edited. There are no hold gestures, force presses, action callbacks,
arbitrary sleeps, or retries of failed taps.

Build the test runner before booting the simulator. From the `ios` directory:

```bash
xcodebuild -project KurierX.xcodeproj -scheme KurierXInteraction \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath "$HOME/kx-derived" ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" \
  CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY=- COMPILER_INDEX_STORE_ENABLE=NO \
  -resultBundlePath "$RUNNER_TEMP/interaction-build.xcresult" build-for-testing
```

The build is a required independent step. It must complete successfully before
the native interaction phase. Both phases use the same DerivedData directory.
Immediately after that build, validate its products without starting a simulator:

```bash
bash Checks/Interaction/run.sh --check-products
```

This mode uses the same bundle and metadata checks as the native phase, requires
`RUNNER_TEMP`, and accepts the same `KX_DERIVED_DATA` override. It does not require
a UDID, invoke `simctl`, or run XCTest. A single manifest is copied to
`interaction-built.xctestrun` before parsing so malformed or unsupported metadata
can be inspected in the failure artifacts. Passing this preflight is not a test
pass; the ordinary invocation below still runs the complete native suite.

Before `Checks/Simulator.sh` or the native tests, run the required signing check:

```bash
bash Checks/Signing/run.sh
```

Like CI, build both `KurierX` and `KurierXPortal` app schemes with the same
Simulator destination, DerivedData and signing flags before this check. It
verifies those apps, the embedded Broadcast extension, the XCTest runner and
the test bundle. Xcode's ad-hoc `Sign to Run Locally` signing needs no developer
certificate. The check also validates the application identifiers in the
Simulator entitlement sections linked into our app executables; a signature
dump alone does not establish those entitlements. Missing or invalid signing
fails before installation. Reports are saved as `simulator-signing*` artifacts.

Keep exactly one current `KurierXInteraction*.xctestrun` manifest in its
`Build/Products` directory; stale or ambiguous metadata is an error, not a reason
to silently choose a manifest or skip tests.

After the caller has booted the intended simulator:

```bash
KX_SIMULATOR_UDID="<booted simulator UDID>" RUNNER_TEMP="<artifact directory>" \
  bash Checks/Interaction/run.sh
```

The command fails if the named simulator is not already booted. It also checks
that `KurierX.app`, `KXInteractionTests-Runner.app` and its embedded test bundle
have readable Info.plist files and existing executables. The `.xctestrun` must
point to those exact products and enable the complete UI-test target without
case filters. Missing or mismatched products and metadata fail explicitly;
the native phase never builds or selects another simulator as a fallback.

Execution uses `xcodebuild test-without-building -xctestrun` with the checked
manifest and the caller's exact simulator UDID. Dependency resolution, test
runner compilation and framework copying are performed in `build-for-testing`,
outside the native interaction timeout. The XCTest assertions, per-test
timeouts and single-tap behavior are unchanged.

The script never erases, creates or shuts down a simulator. It writes
`interaction-tests.log`, `interaction-devices.json`, `interaction-products.json`,
`interaction-built.xctestrun`, `interaction-xctestrun.txt` and
`interaction-tests.xcresult` to `RUNNER_TEMP`.
`KX_DERIVED_DATA` can override the existing build directory; the default is
`$HOME/kx-derived`. For a repeat in the same artifact directory, set
`KX_INTERACTION_RESULT` to a new result path. The `.xcresult` retains the test
outcomes and screenshots. A screenshot-only verification cannot replace these
tap tests, and these tests do not measure performance on a physical iPhone.

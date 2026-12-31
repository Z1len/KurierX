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

From the `ios` directory, after the caller has booted a simulator:

```bash
KX_SIMULATOR_UDID="<booted simulator UDID>" RUNNER_TEMP="<artifact directory>" \
  bash Checks/Interaction/run.sh
```

The command fails if the named simulator is not already booted. It never erases,
creates or shuts down a simulator. It writes `interaction-tests.log`,
`interaction-devices.json` and `interaction-tests.xcresult` to `RUNNER_TEMP`.
`KX_DERIVED_DATA` can override the existing build directory; the default is
`$HOME/kx-derived`. For a repeat in the same artifact directory, set
`KX_INTERACTION_RESULT` to a new result path. The `.xcresult` retains the test
outcomes and screenshots. A screenshot-only verification cannot replace these
tap tests, and these tests do not measure performance on a physical iPhone.

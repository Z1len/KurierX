# KurierX 2.7.0 capacity planning

Android requests live in the existing calendar. Couriers can request work, normal or important days off, and clear wishes. Important requests and filled time requests require a reason. New registrations require Czech phone and email; legacy reminders can be dismissed. Each publication updates the local encrypted calendar by an idempotent month revision. Cross-warehouse proposals preserve the previous calendar until courier acceptance. No courier sees another courier's identity or preferences.

The separate `owner-web/public/capacity.html` panel supports coordinator activation, warehouse/contact search, date and weekday capacity configuration, advisory scheduling, CSV import into a draft, review, publication, FIFO request processing, displayed authors and an owner-only immutable actual-actor audit. Demo namespaces are independent and never alter production schedules. Each tab uses its own session persistence.

CSV UTF-8 header: `courierId,date,warehouse,start,rings`. Separators: comma or semicolon. Dates: ISO; times: HH:MM; warehouses: LIBOC, CHRASTANY, HORNI_POCERNICE. Import preserves dates absent from the file and rejects duplicate courier/date pairs. It does not publish. No external Rohlík synchronization is configured.

Daily headcounts are minima; time capacities are maxima. Null means unlimited. The planner is advisory and greedy, not an optimal solver: it reports infeasible coverage rather than concealing deficits. Five days/week and at most five consecutive days are soft preferences. Explicit off preferences take priority over balancing ordinary workloads. Existing accepted foreign-warehouse assignments remain valid. A different foreign date requires a new proposal. All coordinator operations are privileged: coordination staff must be trusted to plan schedules and limits.

## Deployment order · Spark (owner decision)

1. Run Android unit/build checks, web model/browser checks, Firestore emulator regressions. Use synthetic data.
2. Publish the tested Firestore rules and requests index to `kurierx-94dad`. Keep the existing Spark plan. No Cloud Functions, billing upgrade, background push service or push-token collection is included. Notices are observed while the Android app is in the foreground; the app shows a toast and, with Android permission, a local notification. Owner profile/status edits update the planning directory in the same batch. Wait for index readiness.
3. Copy owner-web/public into the existing GitHub Pages branch, preserving its firebase-config.json. Verify actual owner/coordinator/demo sign-in and rule behavior without modifying production schedules.
4. Build/sign the exact tested Android source in CI. Verify the previous release certificate, upgrade from 2.6.0 with local data intact and application startup. Publish the exact checked APK and advance main only after backend and web readiness.

Foreground notification content contains dates and generic actions, never a private reason, contact, or actual audit actor. New order sync sends only aggregate order/package counts and tips; customer details remain on the device. Existing historical cloud documents are not purged by this update.

## Validation

- `node --test owner-web/test.mjs owner-web/capacity-test.mjs`
- `python owner-web/smoke.py` and `python owner-web/capacity-smoke.py`
- Firestore emulator: `firebase/test-emulator.json` with test-hints.cjs, test-team.cjs and test-lessons.mjs; `firebase/test-capacity.json` with test-capacity.cjs.
- `testDebugUnitTest assembleDebug`; signed CI additionally checks upgrade and UI fixtures.

Deployment status must be recorded separately from source completion. Source publication alone does not make the feature operational.

## Accepted scope adjustment

The owner chose to stay on Spark and release notifications only while the app is open. Do not deploy paid Cloud Functions or claim that notifications arrive when the app is closed. Firebase CLI broad Google Cloud access was not approved; rules and the index can be published through the signed-in project console.

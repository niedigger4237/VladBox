# S23C — Signed diagnostic Preview and device acceptance

Branch: `experiment/s23-session-diagnostics`. The S23B Android compile, Go/native
build and JVM regression run (52295486996) passed before the Preview request.

## Build

Reuse the existing signed Preview workflow, ARM64 only, with the existing
experimental Core pin, fresh native build, JVM regression tests, regular APK
signature/payload checks and versionCode policy. Inherit the repository's
existing signing configuration in GitHub Actions; do not export signing
material. The build uploads the APKs workflow artifact only. No Release,
production merge, version bump, or changes to connection or routing logic.

## Device acceptance (manual, not covered by CI)

Use a test device with a backup of the existing app settings. The preview
uses the existing application identity and signing/version policy; only
install if the device accepts the APK normally. Keep report evidence redacted.

1. With the service stopped, open Logs → Session diagnostics. Expect an
   explicit unavailable state and no application crash.
2. In a controlled authorized test session, open the same dialog. Check
   that supported in-process MASQUE/WireGuard entries are shown and that
   missing entries are not presented as healthy. A snapshot is advisory;
   it does not verify reachability or exit IP.
3. Close the dialog during a refresh, stop the test session, then reopen.
   Expect no stale result, crash, or stuck progress indicator.
4. Open diagnostics repeatedly and verify the existing log viewer, filters
   and log export still work. Confirm no tags, addresses or credentials are
   displayed in the diagnostic dialog.
5. With an existing external ROOT test runtime, expect the explicitly
   unsupported message. No new root commands are introduced by diagnostics.

Report only the observed diagnostic status, UI/lifecycle behavior, and
whether the existing log screen regressed. The device run remains pending
until independently observed.

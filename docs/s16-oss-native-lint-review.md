# S16 — OSS native Preview lint review

Source: GitHub Actions 50542593862, raw report artifact 17332039125.
Strict Lint reported 85 errors (warnings promoted by the existing Gradle policy) and 19 informational findings.

This patch addresses the subscription notification runtime permission, three equivalent INCY intent-filter declarations, and the boxed Int state assignment. The shared notification update permission was fixed in the preceding S16 commit.

The remaining 80 pre-existing findings have an exact path/message/source-line/count ledger. The native OSS preview job still runs full strict Lint and publishes the unfiltered XML/HTML/text report. The integration gate independently checks the exact reported findings; no Lint checker is disabled, no global severity has changed, no standard Gradle lint failure is suppressed, and new/changed/increased findings fail the gate. This is a scoped acceptance of known maintenance debt for the OSS Preview candidate, **not** a claim that strict Lint is clean and not approval for Google Play or final merge. A separate dependency upgrade matrix, API-21 build, artwork review, and Play policy review are not performed here. The local display-reference Parcelable contract is unchanged pending a dedicated review.

Reasons and individual fingerprints are in `buildScript/test/oss_native_lint_debt.json`. A lower number of findings is welcome; remove stale ledger entries after review. Real permission, API compatibility and transport regressions remain blockers.

## S16A/B — follow-up

Run 50545301230 (artifact 17333691390) contained 78 errors and 19 informational findings. The strict gate rejected four dependency recommendations: Gson, coroutines-android, SnakeYAML (different detector/recommended version), and Robolectric (not in the original ledger). Six previous recommendations were absent. Dependency upgrades are reserved for S16C; no new ledger entries or relaxed matching have been introduced. The raw strict gate may still fail on these externally changing recommendations.

This change replaces 19 primitive Compose boxes; preserves the existing cron schedule semantics using an ASCII comma list; compresses two vector paths without coordinate changes; splits the fingerprint strokes into separate equivalent paths (minor antialias differences are possible); and makes the existing rounded corners of the five legacy launcher icons transparent while retaining image dimensions and adaptive assets. Ten resource findings are removed from the ledger; CI must confirm the new report. SDK guards remain necessary for the shared API-21 configuration even though the native preview starts at API 24. The adaptive v33 icon already supplies a monochrome layer. Background colors intentionally differ from the window background, and ripple effects, notification artwork, local-only Parcelable behavior, permissions and network crypto are unchanged. These require separate compatibility or visual review rather than blanket suppression.

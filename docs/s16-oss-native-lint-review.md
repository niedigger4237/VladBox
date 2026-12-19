# S16 — OSS native Preview lint review

Source: GitHub Actions 50542593862, raw report artifact 17332039125.
Strict Lint reported 85 errors (warnings promoted by the existing Gradle policy) and 19 informational findings.

This patch addresses the subscription notification runtime permission, three equivalent INCY intent-filter declarations, and the boxed Int state assignment. The shared notification update permission was fixed in the preceding S16 commit.

The remaining 80 pre-existing findings have an exact path/message/source-line/count ledger. The native OSS preview job still runs full strict Lint and publishes the unfiltered XML/HTML/text report. The integration gate independently checks the exact reported findings; no Lint checker is disabled, no global severity has changed, no standard Gradle lint failure is suppressed, and new/changed/increased findings fail the gate. This is a scoped acceptance of known maintenance debt for the OSS Preview candidate, **not** a claim that strict Lint is clean and not approval for Google Play or final merge. A separate dependency upgrade matrix, API-21 build, artwork review, and Play policy review are not performed here. The local display-reference Parcelable contract is unchanged pending a dedicated review.

Reasons and individual fingerprints are in `buildScript/test/oss_native_lint_debt.json`. A lower number of findings is welcome; remove stale ledger entries after review. Real permission, API compatibility and transport regressions remain blockers.

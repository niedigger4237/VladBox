# S10 final: staged main audit recovery

Base: `899e600aa7fbc62b9a318a4d6a4c604c8eca63c5`. Initial main audit run [50103190163](https://github.com/niedigger4237/VladBox/actions/runs/50103190163): architecture 70/106, namespace 8/26, reviewed-debt and structure also failed. Room schema baseline, package structure and localization passed. The preceding experimental Preview passed; this is not evidence that historical compatibility contracts all pass.

## A1 — exact path review

- Manifest: verified the complete pre-merge and merged blobs differ only by application-level `android:enableOnBackInvokedCallback="true"` (33d1223c). No exported components, alias targets, intent filters or permissions changed in this delta. The runtime navigation implementation remains outside this approval.
- Gradle: reviewed the individual file deltas for Maven Central Robolectric configuration, OkHttp 5.1.0 intermediate and subsequent stable 4.12.0 replacement, explicit CI-local Robolectric cache and merged test resources. No signing, version or packaging changes in these deltas. Prior experimental Preview passed; dependency runtime and full main CI remain separate gates.
- Added path-scoped replay: no other paths of the six commits are accepted. Exact output equality and the existing unreviewed-edit rejection remain required.
- Collect all reviewed-debt discrepancies rather than stopping at the first one. Exit remains nonzero for any discrepancy. Enable the existing complete audit on this temporary audit branch only.

## Still unreviewed

- WireGuard bean v7 to v11 compatibility, SN fields, backup and managed-profile import/export.
- VPN startup lease, socket protection acknowledgment, lifecycle cleanup, native bridge/recovery ownership.
- ConfigBuilder, managed chain admission, subscription parsing/Room transaction ownership.
- Logging redaction, Android navigation, tool preferences, JNI and build/preview changes outside the scoped Gradle file.
- Other exact fences reported by the audit.

Do not merge this audit branch until all remaining findings are individually reviewed and the complete CI is green. No runtime code, APK release or AWG experiment is changed in A1.

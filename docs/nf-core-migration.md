# NF-Core migration (experimental)

App branch: experiment/nf-core, based on validated transport checkpoint 0e185a963aa0a3723fa1ab9ea8a759292f60caa0.
Core branch: niedigger4237/NieFigger-Core:experiment/nf-core; bootstrap commit 5c7c71edc60e93db439f8ce9bce4ee7447b03726. Repository rename to NF-Core is not available through the current GitHub integration; do not rename the Go module or JNI ABI.

## Scope
- One-time materialization of active sing-box, WireGuard-go and sing-tun patch series, using the exact reviewed base and uTLS revision. Source import runs existing host regressions and commits sources to core experimental branch, no production release. HEV and asteriskd helpers are separate native projects; dormant recovery experiment is not an active patch and is not silently applied.
- First preserve 1.14.3 behavior; upgrade to 1.14.6 in core only after validating imported sources.
- App source build stays on existing pipeline until a verified immutable NF-Core source commit can be pinned. The app must then consume both embedded VPN and ROOT from the same direct source tree, not reapply patches. Keep libcore bridge and helper ABI. Remove redundant patch files only after equivalence, tests, and APK verification.
- Remove all user-facing ROOT core replacement controls (download, import, rollback, channel, bundled reset) in phone Compose and TV preferences. Remove installer/network backend; always resolve packaged core. Existing external files and consent markers are ignored, not erased, to keep test downgrade possible. No new ROOT execution of user-provided binaries. Reject stale autonomous boot adoption by verifying staged path and installed executable bytes; running image must match too. Existing boot scripts can still run an old snapshot before app launch; stop service and disable Start on Boot before installing first experimental APK; reconnect and re-enable to restage. No profile/database changes.
- Retain config validation, SHA256 fingerprint, Start on Boot, service control, DNS and handover. No extra full APK automatic build during migration. Final device checkpoint requires full Preview.
- Initial source migration is not completed until source import workflow succeeds and app points to the resulting commit. No release/merge.

## December migration: retired patch queues (stage 9.7)

Both embedded VPN and standalone ROOT consume the immutable NF Core source pin in `buildScript/lib/core/get_source_env.sh`. The active application no longer carries or reapplies the 38 sing-box, 23 WireGuard-go and 3 sing-tun historical patches. Their exact former contents remain accessible at [application checkpoint a078fa7](https://github.com/niedigger4237/VladBox/tree/a078fa779741a3be4a23693625f40a71eede0749/buildScript/lib/core). The reviewed migration history remains in [NF Core patch review](https://github.com/niedigger4237/NieFigger-Core/blob/087241f050cb23c58e23fe7b8ea6c58b3dec33a6/migration/patch-review.md). The deferred XHTTP series remains in the separate `experiment/nf-core-xhttp` core branch.

The independent HEV and asteriskd helper patches, recovery experiment, embedded bridge, source verification and regression tests remain intact. Historical core import workflows use an immutable pre-migration app reference, not this branch.

The temporary Persistent DNS APK workflow is retired after the Android verification checkpoint; branch-specific regression triggers and migration-only schema/artifact checks were updated in stage 9.8.

## Persistent DNS integration CI (stage 9.8)

The ROOT DNS policy regression runs on both the feature and application integration branches. The integration workflow runs host API/behavior contracts against the current pinned source without downloading the obsolete migration artifact. Generated Java ABI and source provenance are checked by the current Preview build. The historical Room schema baseline remains enforced on `app/schemas/`; current source changes are covered by JVM and Go regressions. No Android compilation is triggered by the host-only integration workflow. The temporary feature APK workflow is removed. Normal NF-Core Preview and Release workflows remain available.

## Persistent DNS completion checkpoint (2026-12-05)

- Verified runtime core pin: `087241f050cb23c58e23fe7b8ea6c58b3dec33a6`. Core integration head `3625fc47a86d6f37eee7c16f02ddd81b0bbfc4b1` differs only in CI trigger configuration; retain the tested runtime pin.
- Successful ARM64 APK checkpoint: [run 47534524811](https://github.com/niedigger4237/VladBox/actions/runs/47534524811), app `a078fa779741a3be4a23693625f40a71eede0749`. Subsequent application changes retire unused patches and adjust CI/docs, not runtime code.
- Final CI: [core DNS](https://github.com/niedigger4237/NieFigger-Core/actions/runs/47535993786), [app DNS](https://github.com/niedigger4237/VladBox/actions/runs/47536048561), [app integration](https://github.com/niedigger4237/VladBox/actions/runs/47536048571).
- Device smoke checkpoint accepted with Flow Metadata disabled; initial mobile network failures excluded from evaluation. Flow Metadata runtime validation remains deferred; XHTTP transport identity was not independently established by the device log. Original December XHTTP source remains intact.
- Restore the previous Preview request marker so the integration fast-forward does not request a redundant APK. The request marker is a trigger, not the runtime source pin.
- Integration target branches only: app `experiment/nf-core`, core `experiment/nf-core-december`. No production release or promotion to main/material-interface.

## Main UI branch preparation (stage 10.5)

Preview and Release use shared pre-packaging NF Core pin/Java ABI checks and post-packaging ABI-aware verification of ROOT and VPN binary bytes, native helper presence and ELF architecture, and signatures. AAB checks cover the base module and all three supported ABIs. Host fixture tests exercise rejected missing, duplicate, wrong-architecture and modified payloads without building Android artifacts. The integration and persistent DNS regressions also run on material-interface after promotion; normal Preview/Release and native Naive checks remain manual. The temporary NF Core Preview wrapper is retired. Version codes, runtime pin, signing identity and app data schemas are unchanged. Full multi-ABI Preview and optional AAB remain real-build validation checkpoints; fixture tests do not prove actual Android packaging.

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

# S28 — Consolidated experimental diagnostic Preview

S27 evidence: [Core decision](https://github.com/niedigger4237/NieFigger-Core/blob/5fe4610a32572d419dae4704c2f2e597882720be/docs/nf-s27-consolidated-lifecycle-decision.md). S26B [CI 52315800698](https://github.com/niedigger4237/NieFigger-Core/actions/runs/52315800698) is the last verified functional test baseline, five green jobs.

Update the **experimental Hub branch only** from the S22E NF Core pin `42595f5942111a4dc6ae885ecd07b019fc24732d` to the verified S26B evidence revision `95c014e1169d79fdd79a797a4747e98e7c1013fa`. The compared changes are limited to these paths:

- `.github/workflows/nf-s22c-session-diagnostics.yml`
- `docs/nf-s24a-independent-local-lifecycle.md`
- `docs/nf-s24b-live-local-snapshot.md`
- `docs/nf-s26a-local-unavailable-peer.md`
- `docs/nf-s26b-independent-local-retirement.md`
- `source/sing-box/experimental/libbox/nf_s24_independent_observation_test.go`
- `source/sing-box/transport/masque/nf_s24_live_snapshot_test.go`
- `source/wireguard-nf/device/nf_s22_session_observer_test.go`
- `source/wireguard-nf/device/nf_s26_unavailable_peer_test.go`

No Core runtime implementation, dependencies, routing, or protocol configuration changed in that delta. The S27 documentation-only descendant is not used as a pin while its CI is in progress. The accepted main pin remains `37a9ec5bfd7fdca7e0a6ac49861cf4fa06003e42`.

Rebuild the regular signed ARM64 Preview with the full existing native, JVM, ABI and APK-signature/payload checks. The previous verified S25B Preview is retained. S23C physical evidence applies only to that earlier diagnostic UI; the latest ANSI/freshness presentation and rebuilt package are not physically accepted yet.

This is a provenance consolidation of confirmed passive diagnostics, **not** implementation or validation of Handshake Detour or a public exit IP. No new network feature, release, or production merge.

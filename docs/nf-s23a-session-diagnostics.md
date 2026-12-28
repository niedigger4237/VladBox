# S23A — NF Hub passive diagnostic bridge

Core S22E: `42595f5942111a4dc6ae885ecd07b019fc24732d`, [Android AAR CI](https://github.com/niedigger4237/NieFigger-Core/actions/runs/52290523665) and [artifact](https://github.com/niedigger4237/NieFigger-Core/actions/runs/52290523665/artifacts/18046504317), [joint diagnostics CI](https://github.com/niedigger4237/NieFigger-Core/actions/runs/52290523302).

NF Hub baseline: `2e72be8a8343b45ac1a3317f0c83d6bd84ff1809`. Its accepted main pin is `37a9ec5bfd7fdca7e0a6ac49861cf4fa06003e42`. The experimental core descends from that exact pin. The standalone S22E libbox AAR is not a replacement for the app's libcore AAR: Hub uses its own BoxInstance bridge and native build pipeline.

This experiment changes the core pin only on `experiment/s23-session-diagnostics` and adds passive BoxInstance getters for the explicitly tagged MASQUE outbound and WireGuard endpoint. The lifecycle mutex is sampled with TryLock; busy or unavailable instances return explicit status values. No connection, reset, selector change, route action, or new external service is initiated. Returned values contain no credentials or addresses.

The normal Hub native build regenerates its own ARM64 libcore and ROOT artifacts using the unchanged build tooling and full app tags. The portable lookup tests run against the synchronized experimental core before gomobile. The existing generated Java ABI check is extended with the diagnostic getter signatures. The existing preview workflow runs compile-only and JVM regressions; it does not sign or publish an APK. No UI, root diagnostic API, main merge or device test is included.

Result: pending CI.

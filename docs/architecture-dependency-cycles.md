# Package dependency cycle plan

## Change measured at the signed 14.19 checkpoint

The architecture audit compares production Kotlin and Java package declarations and explicit internal imports at `e858a4f3` and `40e87b1c`. A strongly connected component (SCC) contains packages that can reach one another through these imports.

| Measure | Phase 12.1 baseline | Signed 14.19 |
| --- | ---: | ---: |
| Exact packages | 44 | 85 |
| Distinct directed edges between exact packages | 297 | 469 |
| Largest exact SCC | 41 | 67 |
| Largest SCC as share of exact packages | 93% | 79% |
| Directed edges within the largest exact SCC | 288 | 408 |
| Direct reciprocal pairs in that SCC | 66 | 66 |
| Largest SCC after grouping by parent package | 13 of 14 | 17 of 19 |

Thirty-eight package names are common to both largest components. Twenty-nine entered the component and three exited it (`bg.traffic`, `ktx` and `net`). At 14.19, the largest SCC included 16 UI packages, seven scoped utility packages, three data and three subscription packages. Moving code out of large packages exposes imports that used to resolve within the package. The increase at parent-package level also shows why relocating files alone will leave dependency cycles. The audit counts explicit imports and omits implicit references, fully qualified calls, generated code and runtime wiring.

## Sequence after the layout migration

1. **Measure individual edges.** Run `buildScript/test/audit_architecture.py` and `buildScript/test/audit_package_structure.py` to record the exact and parent SCC memberships, reciprocal pairs, and import sites. Start each candidate with the source files on both ends of an edge and verify implicit references and runtime entry points before changing it. Compare against the last signed layout checkpoint.
2. **Decouple app bootstrap from reusable Android helpers.** The namespace root wires `NieFiggerHub`, services, UI and storage. `util/android/AppEnvironment.kt` reaches back into the app and reads `DataStore`. Pass the context or configuration needed by each consumer from its owner at an existing initialization boundary. Confirm cold start, background process startup and service restart before proceeding.
3. **Separate config inputs from persistence and runtime.** `fmt/ConfigBuilder.kt` reads `DataStore`, `HubDatabase`, profiles and service state. The database entities and converters depend on format beans. Preserve stored entities, converter dispatch and config field semantics while passing configuration inputs to pure policies. Choose one direction to retire at a time and confirm DNS, route assembly, export and serialized backup fixtures. The 14.27 exporter path connects `config/wireguard` to the parser and registration types under `generator`. Review a shared input shape with the existing export fixtures before changing that dependency.
4. **Separate subscription scheduling from storage.** Group persistence currently reaches the worker through `GroupManager` and `SubscriptionUpdater`, and the group refresh facade calls storage and service state. Put scheduling in the caller that owns refresh, with transaction results and lease ownership explicit. Verify WorkManager identity and timing, concurrent refresh and backup, and update-on-start behavior.
5. **Review presentation edges after the previous cuts.** Trace the two reviewed implementation-to-UI routes separately from preference, editor and dashboard state dependencies. Keep the notification and VPN permission component identities. Measure whether cutting dependencies on concrete screen owners splits an SCC and verify state restoration and editor behavior on a device.

A successful cut removes a measured return path across an ownership boundary. Compare exact and parent SCC metrics after each change, and capture the source import sites that disappeared. Keep the historical source checks, CI and signed device checkpoints active. Protected Android component and widget identities, Room, WorkManager, JNI/AIDL, backup and serialized data contracts remain subject to the existing compatibility requirements.

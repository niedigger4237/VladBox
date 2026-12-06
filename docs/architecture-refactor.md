# Architecture refactor — phase 12

## 12.1 Baseline

Branch: refactor/architecture. Starting commit e858a4f3a7edb567890f97e43ab68259ec99d8de. Full three-ABI signed preview build 47593371422 passed; user reports main functions work on device. Upgrade-in-place compatibility has not been separately confirmed. Namespace branch and material-interface are not changed.

Current Gradle layout: one app module (plus buildSrc). Namespace audit found 44 implementation packages and 297 explicit import edges across main Kotlin/Java/AIDL; broad strongly connected component. This is not a semantic dependency graph.

### Source inspection
| Source | Approximate lines | Responsibility / coupling |
|---|---:|---|
| bg/root/RootDaemon.kt | 1516 | Config generation, native supervision, boot adoption, diagnostics, tethering, verified shutdown |
| ui/ConfigurationFragment.kt | 1848 | Profile/group screen, import/export, tests, menus, nested Fragment |
| bg/BaseService.kt | 1193 | State, ownership, Binder, lifecycle, notifications, recovery dispatch |
| fmt/ConfigBuilder.kt | 1045 | Configuration generation, chain and selector resolution, DNS/routing, database and runtime inputs |
| group/RawUpdater.kt | 808 | Subscription I/O, import parsing and persistence |
| database/DataStore.kt | 308 | Persistent preferences mixed with process-local service references, profile/group queries and UI flags |
| bg/proto/RootProxyInstance.kt | 460 | Root session, observer, recovery, shutdown and service integration |

Concrete inversions: SessionTrafficBuffer imports DashboardTrafficHistory and DashboardTrafficSample from ui.compose although those shared computations have no Compose dependency. DataStore holds BaseService.Interface/VpnService references and service state. CoreBox.kt resetCoreConnections reaches back into DataStore. ConfigBuilder imports VpnService and Room and reads global settings. ProxyEntity also depends on UI profile editors. Extract contracts and pure logic incrementally; do not invent new modules merely to match a diagram.

## Sequence
1. Establish baseline metrics, test gates, stable contracts (this change).
2. Move shared traffic history/sample policy out of UI ownership into the neutral traffic package; retain exact samples, timing, packed Binder triples, session boundaries, and tests. Verify every consumer and host test.
3. Identify session state vs persisted settings; introduce a process-local runtime owner with compatibility accessors before reducing DataStore dependencies. Do not merge main/bg process state.
4. Split Binder adapters and service lifecycle coordinators only after ownership/stop/reload behavior is covered. Retain existing Android component IDs, IPC ordering, coroutine scopes, native teardown, self-healing, root modes and boot adoption.
5. Separate configuration inputs and pure generation from platform/Room reads. Preserve exact routing, DNS, proxy chain, selector and protocol behavior.
6. Separate subscription parsing and persistence; add repositories and dependency injection only where they remove real coupling.
7. Decouple presentation and profile editor selection from persisted entities; preserve saved-state and formats.
8. Evaluate Gradle modules after dependency directions are demonstrably clean. No framework or module migration by default.
9. Measure performance and validate on device, including network switches, sleep, restore, and upgrade.

## Verification
Run lexical architecture inventory and schema baseline on refactor/architecture. Host regressions on relevant changes; full APK builds at explicit checkpoints. Historical namespace exact-body proofs are archival evidence of rebrand, not a permanent architectural freeze. Before changing protected code, replace whole-file historical assertions with scoped contracts as appropriate; do not weaken persisted identifiers, schema, JNI or external compatibility. Keep NF Core pinned and unchanged. No merge without approval.

Metrics are diagnostic only: package import counts omit fully qualified references, implicit references, generated types and reflection. No claims of measured runtime improvement until measured.

## 12.2.1 Shared traffic history

Move DashboardTrafficHistory and DashboardTrafficSample to the existing bg.traffic package, alongside their pure policy test. SessionTrafficBuffer, ConnectionViewModel and DashboardFragment consume the same policy; ConnectionTrafficResumeTest imports it explicitly. Keep all algorithms and packed Binder triples unchanged. Add SessionTrafficBuffer and its existing tests to the isolated JVM test source set and test filter, and update workflow path filters. Architecture CI now checks the shared history owner and rejects stale UI references and UI imports in the buffer. No Android component, stored data, native core or lifecycle changes. Host CI and a later full Android checkpoint are required for validation.

## 12.2.2 Active-core connection reset ownership

CoreBox and LibcoreBox no longer resolve the active service through DataStore. Move resetCoreConnections unchanged in behavior to bg/ActiveCoreConnections.kt; its three BaseService call sites (Doze exit, explicit reset broadcast, non-VPN interface change) remain at the same execution points. Resolve the current process-local baseService/proxy at invocation time, preserve isBoxInitialized and the embedded Libcore fallback. No captured service owner, new runtime state, synchronization or core changes. DataStore runtime ownership is addressed separately in 12.3. Add a core boundary guard and run the existing scoped private Binder contract in architecture CI; historical whole-file rebrand proofs remain on their original branch.

## 12.2.3 Profile editor navigation

Move ProxyEntity.settingIntent to an internal UI extension in ui/profile/ProfileEditorIntent.kt. ConfigurationFragment imports the extension; all 16 type-to-Activity mappings, unsupported-type exception and id/sub extras remain identical. Remove only the navigation method and its six imports from the entity. Architecture CI compares the entity against the tested baseline with exactly that extraction, checks the moved route body and caller imports, and preserves manifest identities and extra keys. Historical namespace whole-file proofs remain on the original rebrand branch. Room, Kryo, Parcelable and Backup V1 code are unchanged; full Android compilation remains a checkpoint.

## 12.2.4 Dependency review and subscription UI adapter

CI run 47634387540 at 264cf5c measured baseline/current: 394/396 Kotlin and Java sources, 59419/59431 lines, 44/44 packages, 297/297 explicit import edges, largest SCC 41/41; implementation-to-UI imports fell from 6 to 3, with no new candidates. Room baseline (8 blobs) and private Binder checks passed. These are lexical measurements, not runtime performance results.

Move GroupInterfaceAdapter from group to ui; only the package declaration and redundant ThemedActivity import change in the adapter. MainActivity remains the owner of registration and cleanup of GroupManager.userInterface; GroupManager.Interface and subscription scheduling, refresh, confirmation and callbacks are unchanged. Keep the two intentional Android UI entry points (notification SwitchActivity and VpnService permission VpnRequestActivity). Architecture CI rejects new explicit implementation-to-UI imports outside those reviewed entry points and stale adapter references. Remaining broad cycles need actual ownership separation, starting with process-local DataStore runtime state in 12.3, rather than moving Android entry points merely to improve metrics. Full Android compilation and device checks remain pending.

## 12.3.1 Process-local runtime owner and compatibility bridge

CI run 47635128679 at b2fb3d8 confirmed 296 explicit package edges (baseline 297), 2 implementation-to-UI imports (baseline 6), no new reverse imports, and largest SCC 41. Both architecture and NF-Core integration checks passed.

Extract the four non-persisted DataStore fields into internal bg.ProcessRuntimeState. Keep the original types, initial values and volatility (serviceState only); do not introduce shared memory, persistence, synchronization, flows or new threads. Android main and :bg retain independent singleton instances. BaseService owns publication and conditional teardown of service references; HubConnection retains its callback and timestamp checks before publishing received state; MainActivity retains its state update; the connection-test flag remains main-owned. All existing call sites continue to use DataStore forwarding properties for now. Persisted settings, profile cache, keys, defaults and delegates are byte-for-byte unchanged outside the reviewed forwarding properties/import. Architecture CI verifies that extraction and logs the full lexical inventory of qualified runtime field references, including simple assignments. Aliases, indirect accesses and thread/lifecycle ownership require manual inspection. Next: migrate service and UI consumers incrementally, then remove the bridge and service types from DataStore once references are exhausted. No NF Core change or full APK build at this substep.

## 12.3.2 Background and native runtime consumers

The CI runtime inventory (run 47635609303) at 6132536 found 63 qualified DataStore runtime references. Redirect 23 references in nine files to ProcessRuntimeState: BaseService (10), VpnService (1), RootService (1), ActiveCoreConnections (1), HubConnection (1), SubscriptionUpdater (1), ClashLatency (1), UrlTest (2), and NativeInterface (5). Only the receiver and required imports change; preserve service ownership identity checks, teardown ordering, callback freshness, socket protection/binding, TUN opening, WorkManager identity, and JNI method declarations. Remove unused DataStore imports in three files; all persistent settings still use DataStore. Reject qualified runtime access through DataStore in bg and NativeInterface in architecture CI. Include relevant paths in transport regression triggers. The remaining 40 references outside these paths and compatibility accessors are scheduled for 12.3.3. The count is lexical; full Android compilation/device behavior remains unverified.

## 12.3.3 Remaining runtime consumers

CI at f7a2827 (architecture run 47636054437, transport 47636054520, NF-Core integration 47636054435) passed and listed 40 remaining qualified DataStore runtime accesses. Move all 40 to ProcessRuntimeState in NieFiggerHub (3), GroupUpdater (2), RawUpdater (1), ktx/Utils (1), ConfigurationFragment (14), MainActivity (10), NativeSettingsFragment (4), SettingsPreferenceFragment (2), StatsBar (3). No behavioral changes: preserve test flag set/reset and finally paths, callback publication, UI enablement, ROOT recovery checks and subscription connection gating. Persistent settings still use DataStore. Expand the static runtime guard to tracked app Kotlin/Java including tests and historical compatibility packages; reject direct, aliased, callable-reference, imported-member and conventional Java getter/setter access to legacy runtime properties (lexical, not semantic). Leave the four forwarding properties until the expanded guard passes. Next step removes the bridge and its service imports. Full Android compilation and device validation remain pending.

## 12.3.4 Remove transitional runtime accessors

Both CI checks at b1f7119 passed (architecture 47639206167, NF-Core integration 47639206219). The expanded lexical guard found no qualified legacy runtime accesses in tracked app Kotlin/Java sources. Delete the four forwarding properties and three bg imports from DataStore; ProcessRuntimeState and all consumers remain unchanged. Before creating the tree, compare the complete resulting DataStore text with the original architecture baseline e858a4f minus only the two original service imports and the two runtime declaration blocks; exact match confirmed. Update the CI invariant to the same subtraction, explicitly reject runtime names in DataStore, and apply the legacy-access guard across all tracked app Kotlin/Java files without exceptions. Add DataStore to transport regression triggers. No persistent key, default, delegate, profile-cache store, Room schema, lifecycle logic or NF-Core changes. Full Android compilation and device verification remain pending; lexical checks do not prove runtime behavior or reflection safety. Next: final 12.3 audit and checkpoint.

## 12.3.5 Runtime migration review and Android checkpoint

At 37b3e64, architecture (47639550916), transport (47639550941) and NF-Core integration (47639550956) all passed. The architecture job 146050548627 reports zero qualified legacy runtime references in tracked app Kotlin/Java sources, four AIDL declarations and two parcel layouts preserved, eight unchanged Room schema blobs, 397 Kotlin/Java files, 59441 lines, 44 packages, 297 explicit import edges, largest SCC 41, and two reviewed implementation-to-UI imports (baseline six). No new reverse import candidates.

Compared the full texts of all 18 migrated consumers against the pre-12.3 commit b2fb3d8. Reversing only the 63 runtime receiver substitutions and restoring/removing the corresponding imports yields exact equality in every file. DataStore also matches the baseline minus its runtime declarations and imports. The only new production class in 12.3 is ProcessRuntimeState. Original state defaults and volatility are retained; no additional lock, coroutine, timer or persistent store was introduced. State writes still precede Binder dispatch; incoming callbacks still validate source identity and event timestamp before publication; service reference cleanup still uses the original identity checks and timing; NativeInterface and test cancellation paths are unchanged apart from the runtime owner. The manifest keeps service and boot receiver components in :bg; WorkManager default process remains :bg. Application.onCreate accesses persistent DataStore in both main and :bg before native core initialization. Runtime singleton initialization is now independent of DataStore initialization, so accessing only runtime fields no longer necessarily initializes preference storage; actual startup ordering and concurrency need device validation. Existing non-volatile service references are deliberately unchanged, not claimed to be race-free. NF Core pin remains 087241f050cb23c58e23fe7b8ea6c58b3dec33a6.

Checkpoint before 12.4: use existing manually dispatched Preview Build on refactor/architecture, fast=true (arm64 device), compile_only=false, run_unit_tests=true, force_core_rebuild=false (reuse validated pinned native artifacts when available). No new automatic APK workflow. Verify signed APK and unit tests, install over previous signed build without clearing data, verify settings/profiles, ordinary VPN and all four ROOT modes, stop/start, Service Control hot switching, network handover, Start on Boot, test cancellation/restart, and dashboard/tile synchronization. Check persistent DNS cache and Split DNS with existing settings. Full three-ABI build remains a later release checkpoint. Do not merge or begin lifecycle decomposition until checkpoint results are reviewed. Static audit and host regressions are complete; Android compilation and device tests remain unverified.

### 12.3 checkpoint outcome (2026-12-06)

Preview Build 47640887033 on e4f8430 completed successfully, including native core and ROOT helper compilation, JNI/provenance verification, Android JVM regression tests, signed APK assembly and NF-Core payload verification. User reports successful in-place upgrade, navigation, VPN and DNS during a brief smoke test. The supplied log contains normal main/:bg startup and native library loading, ordinary VPN TUN start and clean stop, two ROOT BPF2SOCKS sessions (VLESS and AWG), successful AWG handshake, System DNS initial snapshot/update, preparation of managed persistent DNS cache and verified ROOT supervisor cleanup. One transient VLESS closed-network-connection error follows interface initialization; subsequent outbound attempts appear. No fatal Java/JNI exception is visible. This is limited smoke evidence, not a full device matrix: all remaining ROOT modes, Service Control enabled, network handover, actual boot, URL test cancellation, UI/tile synchronization, cache survival and Split DNS leak testing are not independently confirmed. The log does not embed an exact Git commit identifier. Accept the checkpoint for incremental 12.4 work, with these scenarios retained for later regression verification; no merge or NF Core pin change.

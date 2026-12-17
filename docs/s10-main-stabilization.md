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

## A2/A3 — binary codec and bounded VPN lifecycle replay

A1 run [50104098212](https://github.com/niedigger4237/VladBox/actions/runs/50104098212) improved namespace from 8/26 to 10/26; architecture stayed 70/106. The new collector reports 27 outstanding exact paths. Main NF Core and ROOT DNS tests passed.

Reviewed seven commits, restricted to seven unique existing paths (not their complete changes):

- WireGuardBean v8–v11: four append-only format increments. Old field order unchanged, version-gated readers match new writers, default transport remains UDP, new optional fields default empty/false/zero. Independent migration fixtures cover v0–v10 reads and v11 writer, clone and full profile backup. The v11 fixture does not establish downgrade compatibility with old apps. No new Room schema was required; main Room schema check passed.
- ProxyEntity: only a managed Proton/WARP JSON export branch was inserted; normal export and DAO declarations were not changed. Export requires validated graph and rejects custom JSON overrides. This review does not approve all managed graph import, runtime or subscription paths.
- ProcessRuntimeState: add volatile visibility for vpnService only. BaseService adds one internal nullable startup lease. Cleanup and session lifecycle: keep VPN reference through socket/process teardown, cancel/join connecting job before normal stop, release startup gate after successful connection or in cleanup. ROOT restart policy remains unchanged in these exact deltas. The gate tests cover local admission, timeout, cancellation and idempotent release. Real multiprocess Android behavior still needs device validation. NativeInterface, protect IPC, and other runtime recovery changes are not included in replay.

Evidence: [experimental Preview 50074867825](https://github.com/niedigger4237/VladBox/actions/runs/50074867825), including successful JVM regression and recovery bridge jobs. This is existing CI evidence; A2/A3 has not rebuilt an APK. No runtime files changed in this audit commit. Do not merge while remaining checks fail.

## A4/A5a — managed config, import and narrow UI/runtime review

A2/A3 run [50106825679](https://github.com/niedigger4237/VladBox/actions/runs/50106825679): architecture 79/106, namespace 13/26, reviewed-debt 23 outstanding paths. Static audit still failed.

Scoped review of 17 commits, 19 existing paths:

- SN WireGuard schema ceiling advances with the v8–v11 codec; Xray export refuses Proton stream transports instead of silently exporting plain UDP. ConfigBean changes only displayType, not binary layout.
- MASQUE JSON import validates pre-enrolled credentials, rejects mixed dialects and insecure TLS, preserves native/unrelated custom JSON representation; managed Proton/WARP is recognized before generic endpoint splitting. Existing parser bounds and other import branches are retained by the reviewed deltas. The core still owns cryptographic validation.
- ConfigBuilder renders a standalone managed two-hop graph, maps traffic to exit, and checks the final merged graph against the private outer hop. Existing tests exercise both outer transport kinds and reject endpoint modifications, selector, DNS and routing references to private outer tags. This is a scoped review, not a claim of exhaustive security validation of arbitrary configurations.
- NativeInterface fails on unsuccessful socket protection when a VPN service is present. TestInstance holds its gate through coroutine and plugin cleanup. No JNI or native bridge code admitted by this review.
- WARP preview redacts the exact key (including escaped slash); explicit copy/save remains unchanged. Logs.generator retains the existing redactor and catches diagnostic failures; format policy limits length and line breaks, with caller provenance still to be reviewed.
- Narrow navigation changes: common Up dispatches through system Back; group/route/profile screens delegate Up rather than bypassing editor guards. RouteProfiles adds a Back control, SettingsViewModel clears its nested category/search, and custom JSON editor recognizes the managed graph. MainActivity, NativeSettingsFragment, LogcatFragment and larger WireGuard editor changes remain for separate review.

Still outstanding: explicit DAO transaction ownership (distinguish Room from FragmentManager lexical matches), remaining UI and producer diagnostics, native bridge, build workflows and pins, complete CI. No blanket replay or runtime edit in this commit. Previous successful Preview is not a new test run.

## A5b — remaining editor, chain descriptor and build workflow review

A4/A5a [50107990192](https://github.com/niedigger4237/VladBox/actions/runs/50107990192): architecture 91/106, namespace 16/26, reviewed-debt 11 outstanding paths. Overall failure remains.

Reviewed aggregate source diffs against pre-merge main and path history; register 16 narrowly scoped historical revisions covering 14 existing paths. No whole-commit acceptance.

- Chain description: TCP requirement for Proton TCP/Stealth, UDP for ordinary WG/AWG and TUIC; standalone-only admission for managed WARP graph. This addresses the remaining chain validation comparison without weakening the original extraction gate.
- WireGuard editor: native transport selection, defaults, validation before save, explicit Proton JSON export/import (not lossy .conf), EN/RU additions including the outer TLS certificate warning. No codec changes in this audit.
- WARP structured preview: private key passed to existing preview redactor, output unchanged. WARP screen only reveals keys on explicit request, preserves explicit export/import actions and protocol-specific format choices. Settings ownership, navigation and log source filter changes reviewed at caller level. No claim of exhaustive producer privacy audit or device verification. MainActivity's additional FragmentManager transaction is not a Room transaction; replay its exact reviewed path instead of loosening the lexical DAO fence.
- CI: main ROOT DNS trigger addition and host socket-protect regression added; Preview retry restricted to Maven Central dependency rate-limit failures, original exit status retained otherwise; verified cache uses downloaded SHA512 checksums and HTTPS. No signing or release publication changes in the scoped workflow diffs. This is integrity verification, not a separately pinned supply-chain digest.

Still pending: native libcore recovery bridge and protect IPC review, exact build pin history, any further failing contracts, full CI and merge. No runtime source changed in this audit commit.

## A5c — native bridge, exact core pin history and remaining callers

A5b [50109177898](https://github.com/niedigger4237/VladBox/actions/runs/50109177898): architecture 102/106, namespace 19/26, reviewed-debt 1 outstanding path. Reviewed aggregate source diffs and exact path history for generator callers, standalone chain export, DNS editor Back guard and native bridge.

- Native protect IPC: bounded socket deadline, descriptor count and acknowledgment checks, received descriptor cleanup; wrapper allows missing listener in standalone mode but propagates explicit rejection. Host tests cover delayed transfer, parallel calls and invalid descriptor counts. Recovery bridge delegates physical changes to coordinated owner and avoids duplicate legacy recovery after admission/error; DNS invalidation retained. Existing experimental Preview and recovery bridge tests passed. No new runtime edits, no assertion of device-level race freedom.
- Verified all 28 historical build pin file versions against the pre-merge version: only NF_CORE_COMMIT changes; repository, upstream sing-box, Go, uTLS, libneko and checkout paths unchanged. Final pin remains 41fd06309f4e3e2211668df3b82c49f7bbb37d76, already merged into NF Core main and used by successful experimental Preview. Intermediate pins are reviewed as file transitions only, not independent runtime certifications.
- Reviewed generator caller aggregate deltas: activity-owned operation state, fragment-local file operations, revision-scoped catalog import, explicit JSON import paths, preview and logging navigation. PortableChainBundle refuses nested managed WARP profiles. DNS editor Back is blocked while publishing a rule transaction.
- SRS picker caller check now uses the existing exact historical replay before comparing to its unchanged expected source; workflow trigger remains mandatory. Unrecognized changes remain visible.

Full audit still must pass before merging. No APK/release publication.

## A6a — final reported contracts

A5c [50110695452](https://github.com/niedigger4237/VladBox/actions/runs/50110695452): architecture 105/106, namespace 24/26, reviewed-debt one path (the audit implementation itself). Still failed overall.

- ProtonScreen: reviewed net diff and path history, native/legacy choices, activity-owned operation scope, catalog selection, verification status and chain-specific key preview. Explicit copy/save/share retain original output; no claim that all non-chain previews hide credentials. No runtime edit.
- SettingsFragment: shared settings model, nested Back, child fragment ownership and existing TV fallback. Exact path replay retains historical top bar identity check.
- hub.go: old descriptor sender removed in favor of the previously reviewed acknowledged Unix IPC implementation. Native build adds with_masque; cache source hashes computed once before compilation with same input patterns. Existing pinned core Preview compiled native artifacts. These are scoped build and caller reviews, not new device tests.
- Register the exact A5c audit implementation change (SRS comparison) so the audit also protects its own reviewed source.

No main merge before all static checks pass; no APK/release changes. Any newly revealed discrepancy remains a blocker.

## A6b — correct audit revision typo

Run [50113578463](https://github.com/niedigger4237/VladBox/actions/runs/50113578463) failed before evaluating architecture contracts because the A6a SettingsFragment entry contained a mistyped 35-character revision. Corrected to the existing 33d1223c472b65e785a0dc7d595bd9b208d9b31a commit; GitHub confirms SettingsFragment was modified there. Checked the length and hex format of all 238 revision entries and added fail-fast SHA validation. No change to the exact-source acceptance rules or application code. Previous valid counts remain 105/106 and 24/26 until a fresh run evaluates the complete audit.

## A6c — generator state and related contracts

Run [50115595851](https://github.com/niedigger4237/VladBox/actions/runs/50115595851): reviewed maintenance 266 paths passed, namespace 26/26, architecture 105/106. The only reported architecture failure is ProtonScreenState's historical relocation guard. Reviewed the state implementation and adjacent changed generator-state/config callers together rather than exposing each sequential assertion in a separate run.

- Proton state: revision and operation IDs fence stale publication; source/catalog import tokens are distinct; native port and batch count admission; single-source managed chain; explicit reset/edit/restore. Tests cover stale imports/results, cancellation, validation and diagnostic redaction. Existing cancellation semantics not changed here.
- WARP state: separate WG/MASQUE accounts and consent; cancellation and disposal guards; seed reuse and effective editor state; preferences hydrated into existing model; diagnostic events use fixed codes. Tests cover cache failures, account separation, cancellation, preview redaction and explicit configuration edits. Review of callers is not independent certification of Android encrypted storage or every network behavior.
- Config/output: bounded catalog read, effective options only shared across matching batch inputs, managed single-endpoint imports without global DNS mutation, modern registration keeps one selected route before POST, disables automatic POST replay, validates responses and clears temporary key bytes. Existing registration preflight and transport behavior not changed in this audit.
- Register only the 37 exact path transitions across 10 files; no new runtime code or bypassed checks. Existing successful experimental Preview is prior evidence, not a fresh JVM run. Final CI remains required.

## A6d — resolve actual generator ownership violation

Run [50116483351](https://github.com/niedigger4237/VladBox/actions/runs/50116483351): 276 reviewed paths passed, architecture 105/106, namespace 26/26. Remaining guard is a real config-to-generator dependency, not an outdated source baseline. Inspected all 21 Kotlin files under config/wireguard; only ProtonAwgPreparation and ProtonMasquePreparation referenced generator packages. Move enrollment, account/session reuse and rendering to generator/proton; retain the byte-for-byte AWG compose function in pure config/wireguard/proton/ProtonAwgChain.kt, and leave ProtonMasqueChain unchanged. Callers and existing preparation tests follow the new package. No endpoint defaults, JSON composition, network behavior or test assertions changed. Register only the exact import transition in the already protected ProtonScreenState file. The original dependency guard remains active; fresh static and JVM/native CI required. Refactor commit 5c7214f01ec2044d6804c7c98bbc98d7c2165f48.

## A6e — final parent-layout callers and compile gate

Run [50117948665](https://github.com/niedigger4237/VladBox/actions/runs/50117948665): generator configuration ownership guard passed, namespace 26/26, architecture 105/106. The final parent-layout inventory now reports three additional exact-source discrepancies. Reviewed aggregate diffs and per-path histories: SingBoxOptions.java adds seven Proton transport/Stealth fields, matching names and types in pinned core 41fd0630; WireGuardFmt validates transport and emits optional fields only for Proton stream/Stealth, retaining the ordinary UDP field construction. SubscriptionJsonParserTest adds synthetic MASQUE fixtures, explicit SNI preservation, unsafe/mixed dialect rejection, managed graph validation and JSON/SN round trips; original test bodies retained. Register these nine scoped revisions for three paths. No new runtime modifications in this commit.

Enable the existing Proton transports Hub Preview workflow on the isolated audit branch so recovery bridge, native compilation, JVM tests and Preview artifact build run against the actual ownership refactor. No release publication; main remains untouched until both audit and compile/test checks succeed. The workflow itself retains its existing jobs and settings.

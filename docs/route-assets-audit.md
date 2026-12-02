# Route & Assets reliability audit

Baseline: material-interface at 5a137383790e82b9b31bc80dc48fbfcc6c282123. Import & Export audit merged before this branch. Preserve current native core, Room schema, routing profile format, provider IDs and default policies unless a specific defect requires a change.

## Stage 1 — inventory (static, not a runtime verification)

| Area | Production entry points | Existing focused JVM tests |
| --- | --- | --- |
| Traffic rules | RuleEntity, RouteFragment, RouteSettingsActivity, RouteEditor, ConfigBuilder, LogicalRulePolicy, RouteAdvancedConditions | LogicalRulePolicyTest, RouteAdvancedConditionsTest, DashboardRulePolicyTest |
| Route profiles | RouteProfiles, RouteProfileFence, BackupRoutePolicy, RootBootInputs | RouteProfileFenceTest, RouteProfilesBackupTest, BackupRoutePolicyTest |
| DNS derivation | RouteDnsChoice, DnsRoutingPolicy, DnsRuleStrategy, ConfigBuilder | RouteDnsChoiceTest, DnsRoutingPolicyTest, DnsRuleStrategyTest |
| Managed DNS | ManagedDnsRules, DnsRulesActivity, DnsTargetCatalog, ModernDnsValidation, DnsServerFmt | ManagedDnsRulesTest, ModernDnsValidationTest |
| DNS transports and cache | BootstrapDnsPolicy, DnsClientTuningPolicy, DnsOptimisticPolicy, DnsHijackPolicy, PersistentDnsPolicy, UpstreamDnsSnapshot | Corresponding policy and snapshot tests |
| SRS assets | AssetsActivity, BackupAssets, ConfigBuilder | BackupAssetsTest (backup validity, not network installation) |
| ROOT / tether DNS | RootSystemDnsPolicy, RootTetherDnsPolicy, HevGatewayDnsConfig, RootPersistentDnsCache | RootSystemDnsPolicyTest, RootTetherDnsPolicyTest, TetherDnsRedirectTest |

### Existing invariants to retain
- Active routing rules are stored in Room; inactive profiles are persisted in the atomic routing_profiles_v2.json snapshot under RouteProfileFence. The selected profile owns routeFinal, dnsMain and active managed DNS rules.
- Rules are read in userOrder; visual logical modes opt into AND/OR/NOT while ordinary rules use native sing-box matching. Outbound IDs 0/-1/-2 mean proxy/bypass/block, positive IDs resolve explicit profiles.
- ConfigBuilder queues derived DNS rules until the corresponding traffic rule is accepted. Explicit DNS targets are app metadata, not raw core fields. Traffic-only match conditions are not blindly converted into DNS conditions.
- Missing application UIDs and unsupported ROOT conditions are filtered; ROOT TUN exclusion sets are registered separately.
- Assets accept local SRS files, downloaded provider files and custom HTTPS sources. BackupAssets records bytes and source/version metadata; explicit deleted-file markers are preserved.
- Do not rewrite existing policies or introduce new UI options merely for this audit.

### Prioritized findings to reproduce
| ID | Observed source behavior | Risk / required verification |
| --- | --- | --- |
| R1 | ConfigBuilder port/sourcePort parsing uses toIntOrNull and drops nonnumeric tokens; ranges are passed through. | A malformed condition can disappear while another condition remains; test rejection and no widening. |
| R2 | RuleEntity queries order by userOrder only. | Check deterministic behavior for equal order values and concurrent edits; do not change order semantics prematurely. |
| R3 | Custom JSON is applied after visual fields, while rule-set registration and DNS derivation occur earlier. | Verify effective match/action consistency, custom rule-set registration and unsupported rules before commit. |
| R4 | Explicit DNS choice may be unavailable; current code logs and skips its override. | Verify documented fallback and no unexpected provider DNS under each mode. |
| R5 | RouteProfiles.select changes Room, preferences and atomic snapshot in separate operations with rollback. | Verify failure/restart recovery, dependency fence and reload behavior; existing rollback is not proof of crash atomicity. |
| A1 | AssetsActivity.installRuleSet checks only SRS magic, nonzero version and one further byte. BackupAssets uses a similar header check. | A damaged compressed payload may pass installation. Determine actual supported SRS versions and validation through existing core APIs before replacing valid files. |
| A2 | Per-file update calls downloadRuleSet using current provider; bulk installed update reads stored source metadata. | Verify consistent provenance, custom files and provider changes. |
| A3 | Network download is staged in a temp file, then file/sidecars/deletion marker are published under BackupAssets.withLock. | Verify cancellation, concurrent update/delete, metadata failure, disk failures and retained original file. |
| M1 | ConfigBuilder filters rules by service mode and available application metadata. | Verify effective routes in VPN, ROOT TUN2SOCKS, ROOT BPF2SOCKS, ROOT TUN and ROOT MIXED, including tethering and selector routing. |

## Remaining stages
2. Route rules: strict token validation, ordering, logical/custom semantics, action/outbound resolution and effective SRS registration.
3. Routing profiles: lifecycle, dependency checks, snapshot/prefs consistency, hot switching and recovery.
4. DNS and Split DNS: Modern/Legacy, System/Direct/Remote, explicit targets, bootstrap, cache and managed DNS rule order.
5. SRS assets: source resolution, integrity, bounded download, installation/rollback, metadata, concurrent updates and deletion.
6. Five service modes: route/DNS parity where supported, explicit handling of unsupported conditions, tethering and hot switching.
7. Regression: compile and all JVM tests, Preview APK, targeted device smoke test, then merge.

No production changes in stage 1. Findings are source-review hypotheses or observed behavior, not yet verified runtime regressions. Record tests and fixes next to each finding.


## Stage 2.1 — visual condition validation

Shared RouteConditionValidation is called by the route editor before saving and ConfigBuilder before compiling enabled, mode-compatible rules. Invalid destination/source ports no longer silently disappear; ranges accept open bounds and 0..65535, reject reversed or malformed bounds. Numeric IPv4/IPv6 and CIDR prefix lengths are checked without hostname lookup; GeoIP selectors are accepted only in the destination field. Domain condition prefixes retain existing semantics (plain suffix, domain, full, keyword, regexp, geosite); empty conditions, unsupported prefixes and URL/wildcard syntax are rejected. Go RE2 regex compilation remains the responsibility of the core rather than Java regex. Invalid existing enabled rules fail configuration generation with the rule name instead of becoming broader. No changes to rule ordering, custom JSON, DNS policy, or native core. Tests added; CI/device verification pending.


## Stage 2.2 — rule ordering

RuleEntity DAO resolves equal userOrder values using stable ID ordering for all and enabled rules. Drag operations no longer mutate RuleEntity instances or store mutable data-class instances in a hash set. A captured ID/order snapshot and selected routing profile are checked under the dependency fence before transactional order-only updates. A real reorder assigns unique sequential priorities; a canceled/no-op drag changes nothing. New rule order allocation is transactional and the enabled toggle updates only its own column. New DAO mutations pass through RootBootInputs to invalidate stale autonomous boot inputs. The existing ConfigBuilder hierarchy is unchanged: built-in sniff/resolve/hijack first, enabled user routes in persisted order, tail LAN/multicast policies; forced resolver DNS first, managed DNS then route-derived DNS in route order. Tests cover duplicates, stale snapshots and malformed permutations. Full concurrent profile/editor lifecycle is reserved for stage 3. JVM and device checks pending.


## Stage 2.3 — logical conditions

Preserved existing Default/native matching and explicit grouped AND/OR/NOT semantics (NOT = inverted conjunction, not independent negation of each condition). Added strict runtime/save validation for logical metadata, including unknown/non-string mode values, nonnumeric IP version, coerced private-address booleans, malformed package regex values and incompatible custom action fields. An empty mode marker is removed from outgoing JSON as app metadata. The display accessor remains tolerant so damaged rules can be edited. Added actual SingBoxOptions serialization tests for grouped domain/IP/SRS/port conditions, advanced conditions and outer reject action, plus malformed marker regression. No changes to core or ordinary valid rule grouping. Core regex syntax and on-device behavior still require regression verification.


## Stage 2.4 — outbound action and pinned profile resolution

RouteOutboundPolicy centralizes built-in IDs and explicit entry tag resolution without changing SelectorRoutingPolicy or ProxyChainOrder. Proxy follows the active selector, Bypass uses the existing bypass tag, Block compiles to reject without an outbound, and a positive ID uses the concrete generated entry (including chain or endpoint tags). Missing/invalid IDs and empty or inappropriate reserved tags fail configuration generation with the rule name instead of silently dropping a route. The editor checks the action and existence of an explicit profile before saving. Existing subscription dependency protection and backup reference validation remain intact. Manual deletion prevention and stale editor/profile transitions are deferred to stage 3; arbitrary Custom JSON tag overrides to stage 2.5. Added policy and serialized-action tests; build not yet run.


## Stage 2.5 — effective custom rule references

Register local geoip/geosite SRS references from the actual serialized rule after Custom JSON merging and logical composition, including nested rules and append/prepend overrides. Replaced visual selectors no longer trigger unnecessary file registration. The editor's missing-file warning uses the same effective SRS calculation; visual geoip:private is a native private-IP condition, not a required file. Non-managed custom tags remain subject to final ManagedConfigReferences validation, and intentional custom actions/outbounds are preserved. DNS metadata is now validated strictly at save/runtime and stripped even when explicitly empty, and empty logical metadata does not suppress compatible DNS derivation. Custom conditions still prevent automatic route-derived DNS. Malformed nested metadata or rule-set references are rejected. Tests cover effective merge, nesting, missing references and metadata. No global/per-proxy JSON merge semantics changed; final core syntax validation remains required. Stage 2 complete; compile and unit tests pending.


## Stage 3.1 — routing profile lifecycle

Expose Duplicate for active and inactive profiles in both profile screens. Copy current authoritative Room rules and active modes/DNS when duplicating the selected profile, otherwise use its stored snapshot. Allocate a new profile ID and reset copied rule row IDs while preserving deterministic rule priority, enabled state, explicit proxy references and managed DNS references. Copies are not automatically selected. Blank names and missing rename/duplicate targets are rejected. Default and selected profiles are protected from deletion in both UI and storage; this intentionally replaces automatic switch-to-Default on deletion of the selected profile. Profile tiles use one authoritative backupSnapshot for selection, modes and counts instead of an asynchronously populated adapter list. Existing storage format unchanged. Tests cover duplication and deletion policy; runtime transaction/recovery and editor concurrency remain subsequent work. Compilation and device checks pending.


## Stage 3.2 — coherent runtime inputs and compensating profile switch

ConfigBuilder captures active rules, final outbound, DNS mode and managed DNS JSON together under RouteProfileFence, then releases it before building outbounds/assets. DNS Rules editor uses the same coherent active snapshot. URL tests still avoid routing inputs. Selection and full route restore share RouteSwitchTransaction: validate target before mutating, apply Room rules and three public preferences in their respective transactions, publish selection last, attempt both rollback writes on failure and preserve original plus suppressed errors. Reload is requested only after a successful selection and outside the fence. ProfileManager update/delete joins the fence. Existing UI direct writes, stale editor/list guards, boot ordering and crash-durable recovery need subsequent stages; separate stores are not a single ACID transaction. Tests exercise success, partial active/publication failures and rollback failures. No core or database schema change; compilation and Android checks pending.


## Stage 3.3 — manual proxy removal dependencies

Reuse SubscriptionDependencyPolicy for single and batch proxy deletion, unavailable/duplicate cleanup, group clearing and single/batch group deletion. Check active and inactive routing rules (including disabled rules), remaining chains and group Front/Landing references under RouteProfileFence before destructive writes. Ignore group hops only when the group itself is deleted, not when clearing it. Batch deletion rejects the whole set if any retained reference conflicts. UI removal/undo occurs after successful deletion; group swipe failure reloads the list; settings dialogs stay open on error. Rule create/update revalidate pinned IDs while holding the same fence. Subscription refresh retains its existing guard. Full backup replacement has its own reference policy. Direct DAO writes outside these managed paths, concurrent chain/group edits and stale routing editors require further review. No native core/schema changes. Tests added, compile and device checks pending.


## Stage 3.4 — routing changes and service lifecycle

Dedicated package-scoped ROUTING_CHANGED forces the existing managed service reload rather than Selector hot selection; ignores stopped/stopping service and retains ROOT Waiting and Service Control restart handling. Profile selection, managed DNS and manager rule saves notify after commit. Editor saves/deletes verify originating profile and original row, retained across recreation. Route tiles guard toggle, delete, undo and final/DNS changes against stale profile selection; listeners reload authoritative state. Reorder and swipe notify through the dedicated path. Reset and other direct writers still need review; crash durability remains stage 3.5. No core changes. CI/device verification pending.


## Stage 3.5 — durable routing switch undo journal

Write the complete previous authoritative routing backup to app-private routing_switch_v1.pending before changing Room or DNS preferences. A synced temporary file is atomically renamed and the directory fsynced; the selected snapshot is also directory-synced before the journal is cleared. Journal presence is the undo decision: even after target snapshot publication, interruption before commit restores the previous profile. Recovery is idempotent and runs on startup in UI/background processes and before every outermost RouteProfileFence operation; failed recovery retains the journal and blocks managed routing reads/writes until it succeeds. Corrupt records are not deleted; unpublished temp files are discarded. Startup logs recovery failure and skips default-rule migrations, rather than overwriting pending state. ROOT boot input revisions are invalidated around switch/recovery. Existing full BackupRestore multi-resource transaction remains separate (not crash-durable). Added JVM file-backed simulated interruption tests for prepare/Room/preferences/snapshot, rollback retry, commit, and corrupt records. Actual filesystem durability on device, abrupt process termination, power loss and compilation remain unverified. No core/schema changes; journal only exists during a switch or failed recovery.


## Stage 4.1 — Modern / Legacy engine and shared transport syntax

Both engines already generate typed >=1.12 DNS servers. Keep Modern as default and preserve existing Legacy rule strategy, Modern tuning, FakeIP and managed rule behavior. Capture a single validated engine choice for the complete managed build and final merged validation, rather than rereading it after generation; unknown mode now fails instead of silently selecting Legacy. Shared DNS address parser rejects malformed authority, invalid/empty ports, malformed numeric IP and bracketed IPv6, non-HTTP paths, credentials/query/fragment and invalid DHCP interface syntax. Supports existing transport aliases, numeric IPv4/IPv6, IDN hostnames, DoH/H3 paths and local/DHCP. Numeric endpoints do not acquire domain_resolver. Explicit URL queries are rejected rather than silently treating them as a path; no default provider/strategy changes. Raw full-core config remains untouched. Added typed serialization and negative parsing tests. CI and device verification pending; bootstrap and resolver availability reviewed separately in later stages.


## Stage 4.1 amendment — Modern-only managed DNS (user decision)

Retire the Legacy DNS engine selector and per-direct/per-remote DNS strategy controls in Compose and XML screens. Managed ConfigBuilder now always generates Modern DNS: global strategy, no legacy per-rule strategy, A/AAAA FakeIP rules (disabled for IPv6-only), managed DNS rules, Modern tuning and unconditional merged validation. Persistent DNS availability depends on service mode and existing cache safety gates, not retired engine selection. Old stored engine selection is removed at startup (invalidates tracked ROOT boot inputs); backup export/import discards engine and retired resolver strategy settings. Existing DNS providers, global strategy, route modes, managed rules and server domain strategy are unchanged. A read-only compatibility accessor always returns modern. Raw standalone core configs remain user-owned; custom merged legacy strategies fail validation instead of being silently removed. Prior dormant Legacy DNS rules now become effective if enabled. Compilation and device verification pending.

Follow-up: added retired DNS settings backup regression test, and tightened shared numeric host parser to require one nonempty IP literal (not a list). CI pending.


### Modern-only follow-up audit

Removed unused legacy strategy helper methods and engine booleans from FakeIP/tuning/optimistic policies; updated tests to cover only supported managed DNS. Removed unused English/Russian engine selector resources and stale error suggestion to switch to Legacy. Managed merged validation now also rejects old address-based server syntax, obsolete server strategy fields and global legacy FakeIP object; raw standalone configs remain outside the managed generator. Startup clears all three retired string preferences; backup sanitation already removes them. Server-domain strategy and Xray Legacy export are unrelated and remain unchanged. Source search via connector indexes the default branch only and returned no matches; targeted branch reads reviewed generator, UI, backup, cache and startup. Full branch compilation and tests remain required. Added audit regression workflow using existing Preview job, without forced core rebuild.


## Stage 4.2 — DNS routing mode and selected transports

Verified existing policy matrix: Direct Only generates no managed Remote transport; Proxy and pinned proxy automatic rules use Direct DNS in Direct Only, Remote DNS otherwise; Bypass stays Direct; automatic Block returns NOERROR; Split follows Final Outbound while Remote Preferred defaults Remote. URL tests remain Direct Only. Preserve existing unknown-mode fallback and manual Custom JSON semantics; explicit target availability, FakeIP nuances and final merged override review are separate stages. Found a mismatch: the generator selected only the first active DNS address but generated forced Direct domain rules for every Remote DNS input line via an unrelated URL parser. Centralize selection and parsing in DnsRoutingPolicy.servers, preserve first nonblank/non-comment semantics, register only the actual Remote transport hostname, reuse parsed typed options for both transports, and do not access Remote settings in Direct Only / URL test. Invalid primary never silently falls back. Regression tests cover selected host/port/path/resolver/detour, IP literal and disabled Remote. Existing mode names/defaults and automatic-rule precedence unchanged. Android/JVM regression workflow runs on branch push; device testing pending.


## Stage 4.3 — explicit DNS target decisions

Retain existing precedence and deliberate pause semantics: explicit targets operate independently of Enable DNS Routing; explicit Block is NXDOMAIN, automatic traffic Block remains NOERROR; unavailable Remote in Direct Only emits no DNS rule and does not turn into Automatic (later DNS rules/final still apply); Bootstrap System maps to dns-local for Route Rules. Extract explicit decision policy with separate incompatible-condition, missing application scope and unavailable Remote reasons. Use the actual once-parsed bootstrap transport for both explicit decisions and DNS server generation, avoiding a second settings read. Keep package matching limited to available VPN UID scope, and do not widen rules when conditions are traffic-only. Fix invalid marker labels and add editor explanation of paused behavior; remove dead Modern-only button guard. Tests cover all targets and availability combinations, paused rules and malformed metadata. Managed DNS Rules priority and its separate bootstrap pausing semantics are unchanged until 4.7. Existing ROOT system resolver warnings deferred to 4.4; no core changes. CI/device checks pending.


## Stage 4.4 — physical network System DNS

Reviewed embedded local transport, DefaultNetworkListener, VPN handover, ROOT runtime rewrite, observer and generation-scoped cache patches. Current bundled ROOT API 29+ uses nf-android-system managed physical network DNS, not netd/android_res_nsend (the earlier standalone diagnostic is retired). The observer tracks the active eligible non-VPN network, publishes new generations even with identical endpoints, rejects active/strict Private DNS rather than downgrading and does not reuse stale generations. All four ROOT modes share RootDaemon.start; external/raw configs retain original local semantics. No changes to ROOT observer/core. Corrected editor guidance accordingly. Embedded VPN/URL-test native resolver now refuses networkHandle 0 before raw Android DNS exchange; Kotlin binds both raw/lookup to a discovered physical network or explicitly verified non-VPN active network, never implicit default. Old Android lookup no longer retries via InetAddress global resolver on NXDOMAIN and filters address family. Fix ExchangeContext.Success to signal completed lookup. Explicit NOT_VPN on network request, reject VPN callbacks, remove remaining redundant Modern flags in VPN handover. Added Go unit tests for zero handle and successful lookup completion; Android device handovers, API <29 and Private DNS still require verification. This stage changes embedded libcore, so fresh Go core artifact is necessary; native build cache should invalidate on libcore source changes. No ROOT patch changes.


## Stage 4.5 — Bootstrap DNS and resolver independence

Reviewed the existing chain: managed outbound endpoint names resolve via Direct DNS; Remote DNS hostname resolves via Direct, while Remote transport traffic uses Proxy; hostname-based Direct DNS resolves through selected Bootstrap or System. Numeric endpoints need no resolver. Preserve these semantics, presets, server domain strategy and existing DNS resolver cycle checks. Reuse the common strict typed address parser for custom Bootstrap (UDP/TCP/DoT/DoH only, literal IP required); serialize Bootstrap in one helper with certificate verification by default and optional TLS name. Added final merged config guard for reserved dns-bootstrap: literal IP, supported transport, no resolver dependency or proxy detour, no insecure TLS or disabled TLS for encrypted transport, valid TLS name. Raw standalone JSON remains unchanged. Tests cover actual serialized encrypted preset, malformed addresses, custom overrides and existing cycles. General custom detour/outbound dependency cycles outside Bootstrap and real TLS connectivity are not exhaustively validated. No native core changes; Android/JVM regression and device verification pending.


## Stage 4.6 — DNS cache context and handover

Reviewed tuning, optimistic windows, rule timeout/TTL validation, managed cache locks, SRS byte hashes, scope generation, native refresh and ROOT cache preparation. Preserve default memory storage, capacity 4096, timeout inherited from core, optimistic window 72h and existing per-rule options. VPN disk cache previously hashed static DNS/route/egress configuration without physical-network identity when starting a new session. In-place refresh cleared cache but retained an immutable disk scope marker. Add boot count, physical network handle, interface, ordered resolver addresses and Private DNS state to VPN scope hash; missing identity uses memory, not the previous disk scope. No network data is logged or stored outside the hash. With opted-in persistent VPN cache and network reset enabled, use existing full restart/clear-generation path instead of in-place refresh; memory cache retains existing fast handover. Existing selector, external plugin, custom cache, non-expiring cache and SRS restrictions remain. ROOT managed System DNS already uses generation-scoped TTL memory cache; its standalone persistent-cache preparation, autonomous restart policy and native observer are unchanged. ROOT disk cache across offline/live network changes and VPN handover when network reset is disabled remain limitations for regression/4.8; no claim of complete DNS leak prevention. Added JVM scope tests. No core changes; CI and actual device/cache behavior pending.


## Stage 4.7 — Managed DNS Rules execution plan

Reviewed Evaluate / Match Response / Respond, logical request matching, optional query options, profile-fenced save, SRS dependency registration and merged validation. Existing precedence retained: required server Direct DNS rules, ordered managed DNS rules, route-derived targets (explicit and automatic in traffic-rule order), FakeDNS fallback, final resolver. Evaluate continues; final actions terminate matching. Consolidate availability into one ordered plan reused for SRS registration and generated options, with concrete pause reasons for Remote, separate Bootstrap and dependent Evaluate. UI shows the same reasons; actual Bootstrap parsing determines availability. Unlike ordinary Route Target Bootstrap-to-System alias, managed rules requesting a separate Bootstrap remain paused when unavailable; this deliberately preserves saved behavior. Validate list limits and unique IDs even on direct non-JSON callers; wizard refuses manually changed scope, logical match or response code rather than overwriting targets under an altered template. Preserve tuning and IDs. Add tests for duplicate IDs, pause/resume, Respond ignoring its unused target and wizard safeguards. Core unchanged; full runtime behavior and SRS integrity remain to be tested.

## Stage 4.8 — DNS leak audit, managed configuration boundary

Reviewed managed Remote transport generation, explicit/automatic route targets, mandatory endpoint resolution, DNS hijack head rules, merged reference validation and VPN handover scope. Found that custom JSON could replace the reserved dns-remote transport with local/DHCP/FakeIP, or remove its detour or change it to direct: the previous merged checks only verified referenced tags. Reject these overrides after merge; dns-remote must retain a supported network transport and the managed proxy detour. Raw full-core configs return before managed validation and are unchanged; independently named custom servers are still allowed. Add regression cases for supported types, local/DHCP/FakeIP and absent/direct/null detours. This is a structural guard, not proof that the proxy itself or custom route policies cannot use direct traffic. Keep intentional Direct/System/Bootstrap lookups and existing pause/fallback semantics unchanged. Remaining runtime audit: ordinary VPN and all four ROOT modes, IPv4/IPv6, UDP/TCP 53, tethering, Wi-Fi/mobile handover and hot profile switching, strict Private DNS, persistent ROOT cache scope and disabled network reset. DoH/DoT/DoQ and explicitly bypassed applications are not guaranteed intercepted by port-53/protocol DNS hijacking. No core changes in this substage; CI and device checks pending.

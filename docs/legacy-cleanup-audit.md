# Legacy cleanup and XML audit

Baseline: material-interface dc0943f5d6da6c0502c679c7e58d1358bf5c6803. Independent of audit/performance-power (its long-duration device gate is open). Do not merge performance changes here or delete any supported feature without evidence.

## 2.1 — source entry-point inventory

Reviewed AndroidManifest.xml, app/build.gradle.kts and selected UI entry points at the baseline ref. Compose and ViewBinding are both enabled. XML alone is not evidence of unused code.

| Area | Observed implementation / retention reason |
| --- | --- |
| MainActivity | LayoutMainBinding supplies live host; preserve layout_main. |
| ConfigurationFragment | layout_group_compose for phone; layout_group_list for selection or TV; LayoutProfileListBinding, LayoutProgressListBinding and layout_profile (ComposeView) still used. |
| SettingsFragment | layout_config_settings host; phone Compose through NativeSettingsFragment, TV SettingsPreferenceFragment inflates global_preferences. NativeSettingsFragment also uses programmatic PreferenceScreen and listeners, including layout_loglevel_help dialog. |
| GroupFragment / GroupSettingsActivity | phone Compose; TV RecyclerView/ViewBinding and group_preferences, menu and editor listeners retained. |
| RouteFragment / RouteSettingsActivity | phone Compose; TV route list, layout_empty_route/layout_route_item, route_preferences, menus retained. |
| AssetsActivity | LayoutAssetsBinding inflated before phone Compose replacement; LayoutAssetItemBinding and menu used by alternate path. |
| RouteProfilesActivity | programmatic View root via setContentView; not assumed Compose. |
| DnsRulesActivity / ServiceControlActivity / DashboardFragment | Compose entry points (Dashboard already reviewed in performance branch). |
| ProfileSettingsActivity | layout_config_settings and PreferenceFragmentCompat lifecycle, save/delete, group picker binding; Socks, WireGuard and Chain editors create empty programmatic PreferenceScreen then attach Compose; cannot delete fragment host simply because renderer is Compose. |
| AppManagerActivity / AppListActivity | live layout bindings, RecyclerView and app menus. |
| ScannerActivity / StunActivity | live XML bindings and scanner menu. |
| ProfileSelectActivity / SwitchActivity | live layout_empty host. |
| Android manifest | XML for backup/data extraction, shortcuts, network security, FileProvider paths, theme, TV launcher; exported shortcuts/deep links and service entry points must be kept. |

Existing TV branch is a supported entry point: no blanket removal of XML, AndroidX Preference, RecyclerView, ViewBinding or manifest declarations. Resource names, preference keys, serialized bean fields and reflective/manifest/JNI entry points may be externally or dynamically referenced.

Connector exposes fetch_file and default-branch code search, not a recursive branch tree listing. A compare with main is capped at 300 files and is not a complete inventory. Do not claim exhaustive unused-resource counts from this source review.

## Further stages

2.2 Build reproducible whole-tree inventory of resource references and code entry points (including source sets, XML cross references, generated bindings, dynamic lookups, manifest, JNI/Go and R8 rules); use lint as advisory, not automatic deletion.
2.3 Confirm and remove only demonstrably unreachable layouts/menus/preferences and redundant helpers; retain TV and shared legacy hosts.
2.4 Inspect obsolete classes, imports, dependencies and compatibility paths; preserve persistence/export/restore compatibility.
2.5 Assess genuine remaining hybrid UI; migrate only with functional parity and explicit scope, not indiscriminate XML replacement.
2.6 Compile, run JVM/lint checks and device regression (phone editors, profile picker, TV/navigation as available, imports, QR, app routing, ROOT/VPN lifecycle and backup); report unverified paths and merge only after approval.

Stage 2.1 is a targeted source inventory, no runtime or resource deletions, no build needed for this documentation-only change.

## 2.2 — reproducible resource inventory

Added buildScript/test/legacy_resource_audit.py. It enumerates Git-tracked UTF-8 text across the checkout (not limited to app/src/main), groups layout/menu/xml declarations across qualifiers and source sets, records values aliases, R references, XML references, conventional ViewBinding names, and weak bare-name matches separately. It lists manifest component entry points and dynamic resource/class lookup, JNI and keep-rule sites for manual review. Output is a JSON report with file/line evidence and warnings. It never modifies source or declares a candidate safe to delete. Embedded fixture covers qualified resources, binding, TV direct reference, XML aliases, manifest backup/alias, dynamic lookup and an unreferenced layout.

Added a dedicated Legacy resource inventory workflow on audit/legacy-cleanup, independent of Preview/native build, with Python self-test, report generation and artifact upload. Full checkout report and actual counts are pending CI. Connector cannot enumerate the full branch tree directly; the report covers the tracked snapshot only, not generated resources, dependency internals, all dynamically computed names or complete class reachability. Text matches are deliberately conservative, including comments, tests and possible cross-module/framework references. Android Lint/resource merge and manual evidence remain required before deletion. No runtime, resource, Gradle or native changes. Next 2.3: review the actual report, verify each candidate against alternate entry points and build variants, then remove only proven-unused resources.

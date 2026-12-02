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

## 2.3.1 — first reviewed resource cleanup batch

Verified inventory run 46976914152 at 79e787a: fixture and whole-checkout scan succeeded, downloaded artifact 15656663249 and inspected JSON. 1012 tracked text files, 46 layout/9 no text references, 17 menu/4 no text references, 24 xml/14 no text references, 48 manifest entries and 31 dynamic sites. One warning: buildScript/nkmr symlink not followed. Reviewed all 27 candidate declarations (layout_chain_profile and layout_edit_group excerpts, all remaining layout/menu and preference declarations). Reviewed dynamic resource lookup in RouteProfilesActivity (Android status_bar_height dimen) and KotlinUtil (drawable only); sampled reflective sites in ConfigBuilder, PreferenceBinding, Utils, JavaUtil, Util, GuardedProcessPool and R8 keep rules. Not an exhaustive generated/dependency reference proof.

Deleted 13 files: layout_add_entity and layout_icon_list_item_2 (no local ID declarations), anytls/config/hysteria/mieru/naive/shadowsocks/shadowtls/socks/ssh/trojan_go/tuic_preferences.xml (no local ID declarations; corresponding activity source verified to create programmatic PreferenceScreen and attach Compose, no TV conditional in these create/render paths). No protocol bean, preference key, editor, manifest, database or settings migration changes. Compared 79e787a to 89b460e: exactly 13 removed resource files, no other file changes. No post-removal CI run returned yet on queried SHA. This is first cleanup batch, not a proven device regression pass.

Retain neko_preferences alias intentionally for resource-name compatibility. Defer balancer_preferences and name_preferences until their possible editor callers are verified. Defer seven layout and four menu candidates containing local IDs until whole-tree ID declaration/reference review, including XML +id declarations, cross-file references and generated symbols. Next 2.3.2: analyze ID dependency evidence and run Android compile/resource linking with JVM tests. Avoid removing shared IDs or TV paths. No merge.

## 2.3.2 — ID dependency inventory and second cleanup batch

Extended the inventory to report candidate-file ID declarations, alternative declarations, explicit external R.id/XML references and weak name matches. It also detects values ID declarations; alternative declarations still require variant review. Self-test and scan passed in run 46979129299 at 21fbf4d (50 affected IDs, one existing symlink warning). Confirmed GroupFragment/GroupCard use action_clear and action_export_file; ToolsFragment uses tools_pager as a programmatic fragment host ID. Moved these declarations to res/values/compose_host_ids.xml rather than retaining obsolete screen/menu files. Other explicitly referenced IDs in removed files have remaining declarations in main resources. Reviewed ToolsFragment, BackupFragment, GroupFragment/GroupCard, ChainSettingsActivity, ConfigEditActivity, ProfileSettingsActivity and ProxyEntity editor dispatch; no active balancer dispatch found.

Removed another 11 resources: layout_backup, layout_chain_settings, layout_debug, layout_loading, layout_tools, group_action_menu, logcat_menu, traffic_item_menu, traffic_menu, balancer_preferences and name_preferences. Compared 1b032d4 to material-interface: 24 removed resource files total (7 layouts, 4 menus, 13 preference XML), added ID file, inventory script/workflow and journal; no Kotlin/Java/native changes. Verified post-removal run 46979559557: fixture, scan and artifact upload successful. 989 tracked text files, 39 layouts (2 without textual references), 13 menus (0), 11 XML resources (1); 20 candidate IDs and one existing warning. Remaining layout_chain_profile and layout_edit_group deferred pending weak-reference review; keep neko_preferences alias for compatibility. No Android resource linking, APK compilation or device regression confirmed after removals. Before additional deletion, review remaining layouts and run Preview with unit tests. No merge.

## 2.3.3 — final reviewed layout batch

Inspected post-removal JSON artifact 15659240701 (run 46979559557). The two remaining no-text-reference layouts were layout_chain_profile and layout_edit_group. Checked both full XML files and corresponding ChainSettingsActivity/GroupSettingsActivity, GroupEditor/ProfileCard, group_preferences, ThemedActivity, and surviving group picker/app/progress layouts. Weak matches are mostly string names, subscription fields and ordinary remove/share tokens; no explicit application R.id references to IDs defined only in those layouts were reported. The sole explicit content match is android.R.id.content in ThemedActivity; app content also has surviving declarations. Container/edit/group_name have retained main declarations. Deleted both layouts (47ac683, 1933794). Compared against material-interface: 26 resource files removed (9 layout, 4 menu, 13 xml), 1392 removed lines in those files. No production Kotlin/Java/native changes. Verified inventory run 46980299985 at 1933794: fixture and scan succeeded, 987 tracked text files, 37 layouts and 13 menus with zero no-text-reference candidates, 11 XML resources with one compatibility alias neko_preferences retained; zero candidate-file ID dependencies, one known symlink warning. This is a static inventory result, not proof of full Android reachability or successful linking. Stage 2.3 source cleanup complete; Android compile and device gates remain open.

## 2.4 — initial dependency review

Re-read app/build.gradle.kts, app/proguard-rules.pro and AboutFragment. Material About library is still directly used by AboutContent (MaterialAboutFragment and item/card/list builders); do not remove it merely because the phone About path has been modernized. R8 currently keeps both application package trees broadly and preserves reflective Gson signatures and JNI names; narrowing rules requires separately verified serializers/Room/manifest/reflection/JNI coverage. Do not alter shrinker policy or dependencies yet. Next: inventory actual class/function/dependency references across the tracked checkout, distinguish generated/reflective/TV paths, then remove only proven-unused code. Before runtime edits, recommend Preview compile and JVM regression checkpoint for resource cleanup (arm64 fast, compile_only true, run_unit_tests true, force_core_rebuild false) or installable Preview if device test desired. No merge.

### 2.4.1 — first source cleanup and advisory code inventory

Reviewed full current editor sources for SOCKS, Shadowsocks, Hysteria, Mieru, Naive, SSH, Trojan-Go, TUIC, AnyTLS and ShadowTLS; also WireGuard, ChainSettingsActivity and AboutFragment. Removed 18 unused explicit imports of legacy Preference classes, Key and preference modifiers in six editor files (SOCKS 4, Shadowsocks 2, SSH 4, TUIC 3, AnyTLS 3, ShadowTLS 2). Token absence checked against each complete file body; edits restricted to those explicit imports. No executable statements, property initializers, profile keys, serialization or protocol code removed. In particular retain PreferenceBindingManager registrations even if their assigned private properties appear unused: registration itself changes the active binding set. MaterialAboutFragment is used by AboutContent on both phone and TV; retain dependency. Broad R8 keep rules remain unchanged.

Added legacy_code_audit.py (b021457) to collect advisory top-level Kotlin/Java class-name references, private function candidates and marker evidence for 21 selected dependency families across tracked sources. Includes fixtures for XML class reference, unused and used declarations and dependency markers. This is not a compiler AST, call graph or dependency-resolution analysis; candidate results need manual inspection, including reflection, JNI, generated code, callbacks and merged manifests. Extended existing inventory workflow at 20072c0 to run fixture and collect JSON/summary. No workflow run returned yet at time queried. Compare to 0f1277d confirms exactly 18 Kotlin import lines removed, script and workflow changes; no native/Gradle/R8 changes. Android build and post-cleanup resource linking remain unverified. Next 2.4.2: inspect CI code inventory results and investigate specific classes/functions and dependency candidates before deleting; do not infer absence of usage from text alone. No merge.

# Architecture debt checkpoint 06 — Dashboard, routing and SRS

Base: 8d54b625274c9122bcb35da076c3fe7d5947cf90.

Seven complete production sources reconstructed from 36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015 and compared exactly to this branch:
- ui/dashboard/DashboardTabState.kt
- ui/dashboard/DashboardLiveTab.kt
- ui/dashboard/DashboardProxiesTab.kt
- ui/dashboard/DashboardRulesTab.kt
- ui/dashboard/DashboardRulePolicy.kt
- ui/assets/OnlineSrsPicker.kt
- ui/RouteSettingsActivity.kt
The additional DashboardRulePolicyTest fixture was inspected in the preceding read pass and is reproduced as a precise insertion, preserving both existing tests.

Dashboard: stable route filter values, localized destination display and search, group/session-associated delay failure presentation, translated rule labels with raw rule types/outbound tags preserved. Existing rule classification logic is retained; the new fixture covers label translation, final-rule detection and outbound tag preservation.
SRS: search/catalog/install/error text moved to resources; filename, selector and download logic retained. RouteSettingsActivity localizes diagnostics without changing admission or save behavior.

The explicit contextual transformations are shared with existing UI, Dashboard policy/presentation and SRS relocation checks. Historical package moves, host source/test registration, workflow triggers and complete source equality remain required. The full reconstruction pipeline and tests have not been run. The new checks are not evidence of passing all previous mismatches. No app source edited.

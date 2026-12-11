# Technical debt checkpoint 07 — first CI follow-up

Base: 1e8a4223f396386fe0c1e01a0345d2cac9de8a6e. CI #1: 90/106 architecture checks passed; namespace failed on global_preferences.xml; legacy identifiers, Room, structure, package structure and localization passed.

The namespace XML comparison now replays exactly the nonpersistent appLanguage preference and three display-only entries changes (two DNS strategy lists and one log level list). Full historical normalization and comparison are retained, including all preference keys, defaults and entryValues. An independent comparison of the old namespace XML and current XML confirmed the exact changes.

Five production files reconstructed from 36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015 and matched exactly: ui/DashboardFragment.kt, ui/profile/StandardV2RaySettingsActivity.kt, ui/profile/WireGuardSettingsActivity.kt, ui/AssetsActivity.kt, ui/RouteFragment.kt. Includes display resources, XHTTP field labels (keys retained), WireGuard error redaction and warning labels, Dashboard service mode labels/explicit mode set, SRS dialog selection by index and route summary presentation. These are previously integrated changes, not new application changes.

Shared existing transformations now participate in network d2, logging d1/d5, coroutine b3 and default-value callers; the group locale transformation is also used by the default-values check. Fixed a redundant newline in the Dashboard test fixture reconstruction.

Full CI rerun needed; unresolved old snapshots and additional source comparisons remain. No reduction of assertion coverage, no APK/Gradle invocation, no application changes.

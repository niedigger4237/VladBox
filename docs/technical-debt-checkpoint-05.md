# Architecture debt checkpoint 05 — UI, import and export

Base: 2eaf614fb04a4f7c34ef14032a8c19643d574200.

Reviewed the source changes between pre-localization baseline 36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015 and current branch for nine files. Seven complete sources were reconstructed and compared in the final write pass; the two single-line changes in MainActivity and ConfigEditActivity were inspected in the preceding pass.
- ui/MainActivity.kt
- ui/profile/ConfigEditActivity.kt
- ui/ConfigurationFragment.kt
- ui/ScannerActivity.kt
- ui/LogcatFragment.kt
- ui/NativeProtonFragment.kt
- ui/NativeWarpFragment.kt
- util/documents/ExportDocuments.kt
- ui/navigation/Browsers.kt

Reviewed changes: Preview title resource; lost-editor message; locale-aware import messages and QR typed error handling; scanner's generic fallback retained for credential-bearing parser exceptions; log messages; typed SAF errors in WARP/Proton saves; ExportDocumentException remains an IOException and retains original exception text and filename/extension checks; the accepted Custom Tabs theme and toolbar fix retains URL resolution and launch. No application behavior was changed by this checkpoint.

10 architecture verification functions now replay the reviewed contextual hunks while still comparing complete reconstructed source. Original test count, caller inventory, relocation checks, and workflow triggers are retained. Context anchors must be unique; ambiguous anchors were expanded or merged with adjacent reviewed hunks. Hunks are validated against the pinned pre-localization source, not a blanket current snapshot. Historical transformations might still differ; full Python/JVM regression execution remains required. Dashboard, routing/SRS, other editor changes and unrelated historical mismatches are not resolved by this checkpoint.

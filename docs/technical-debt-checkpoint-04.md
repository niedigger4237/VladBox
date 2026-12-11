# Architecture debt checkpoint 04 — service and backup message fences

Base: f2e4bdbf6d32eae5e7f68daca48fb5f5e5349116.

Replayed exact message changes on pre-localization integration baseline 36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015 and compared complete reconstructed sources to the current branch. All four matched exactly:

- ServiceNotification: locale-aware ticker and three action labels; notification builder, PendingIntents and service scope unchanged.
- ServiceEvents: localized connection reset toast; event dispatch and reset sequence unchanged.
- ServiceSessionLifecycle: localized startup failure sent to stopRunner; original exception logging, owner and stop sequence retained.
- BackupFragment: three localized messages; export expiration condition, VPN state admission and restore exclusion logic unchanged.

The same exact transformation is used in thirteen existing architecture checks, including receiver/lifecycle, boot/recovery, logging/coroutine callers, UI/dialog and Kryo Parcel callers. Every original source comparison remains full and every workflow trigger check stays in place. Only the four reviewed source paths and unique anchors are permitted.

Verification: exact reconstruction of four complete source files from pre-localization baseline. Full historical extraction pipeline and Python/JVM suites were not executed. This is not a claim that thirteen checks now pass; earlier mismatches can still stop execution. Backup import plan and config builder were found identical across localization range. No application code, manifest, schema, workflow, dependency or runtime behavior edited.

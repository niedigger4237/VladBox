# Technical debt: execution plan

Base: fa00972ccf731afbb81447aa53628c29a6e7dddc (verified main after post-localization audit).
Work branch: audit/technical-debt. Preserve the accepted localization and Custom Tabs fix. No changes to main during investigation.

## Stage 1: architecture contracts

The historical audit currently exits at the first failing check. Run:

```sh
python3 buildScript/test/test_architecture_check_runner.py
python3 buildScript/test/audit_architecture.py --collect
python3 buildScript/test/verify_namespace_contract.py
python3 buildScript/test/verify_legacy_identifiers.py
```

The new collection mode preserves each original verification and exits nonzero for any failed check. Strict mode remains the default. Collect results on the historical baseline, the accepted main and each subsequent fix. The last audit reported 32 mismatches in 106 checks, but the count must be reproduced with the current runner, not treated as a fresh result. Unexpected exceptions must remain failures. For every mismatch record the exact expected contract, current code, originating commit, classification (stale snapshot / genuine violation / unresolved), and regression evidence. Replace brittle full-file comparisons only with explicit equivalent or stronger semantic assertions, after showing the historical intended property is preserved. Preserve historical fixtures. Do not blanket refresh hashes or disable checks. Verify known invariants around manifest, legacy service identities, Room, in-memory DB, binder, serialization, locks, ROOT and boot. No automatic approval of unresolved cases.

## Stage 2: lint

Generate full lint XML/HTML on the same SDK/JDK for main and the work branch. Classify each issue by ID and location; distinguish real API compatibility and lifecycle defects from dependency update suggestions. The previous 139 errors include 73 NewApi; inspect API guards and minSdk before modifying. Fix confirmed defects incrementally. Do not use blanket suppressions, abortOnError=false, broad dependency upgrades or baseline tricks to make lint green. Test each fix. Preserve existing signatures and data compatibility.

## Stage 3: versioning

Audit Gradle and both workflows using actual signed APK metadata. The historical report gives stable 1013, archived stable 1016, preview 1016, local default 500. Release currently computes 1000 + workflow run_number, which is not a shared sequence with Preview. Design an explicit shared version policy and preflight guard against downgrade for supported upgrades, including manual/test version overrides. Preserve application ID, signing certificate and user data. Verify Preview-to-stable and stable-to-Preview. Do not publish a release to test versioning.

## Stage 4: cycles

Measure explicit package graph and its limitations; report SCCs and concrete edges. Use docs/architecture-dependency-cycles.md as the prior plan. Remove one proven ownership cycle per change, only after verifying the existing behavior. Do not reorganize packages just to improve a lexical metric. Prioritize bootstrap helpers, config inputs, subscription scheduling and UI dependencies. Keep component identities, Room, WorkManager, JNI/AIDL and backup contracts unchanged.

## Stage 5: cleanup and regression

Identify actual unused resources/components by source, generated resources, reflection, manifest, native and compatibility references. No deletion based solely on a lexical scan. Preserve accepted translations and user-facing labels. Execute applicable JVM, Go/C, ABI, Room, resource and architecture checks; record command, revision, exit status and counts. Device-only scenarios must remain explicitly unverified until tested. Push logically separated commits to the work branch. No force pushes, no direct main edits, no release publication. Preview only after host checks and with explicit device verification plan; current user permits autonomous work but a device test cannot be simulated. Report results honestly, including unresolved checks.

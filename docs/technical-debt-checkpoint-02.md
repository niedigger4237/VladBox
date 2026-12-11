# Architecture debt checkpoint 02 — entities

Base: 441abe7c5be3e25d6eeb545029de41a5629765bd. Replayed exact reviewed changes against the pinned rebrand sources e858a4f3 and compared complete reconstructed files with the current tree. All three reconstructed files matched exactly.

- ProxyEntity: move settingIntent and Activity imports to the UI boundary; relocate app context import; add order-only SQL guarded by profile ID and group ID. Existing entity fields, codec methods, other queries and type dispatch unchanged.
- ProxyGroup: relocate app/defaults imports, use ContextCompat for display-only unnamed group, add order-only SQL guarded by group ID. Existing fields, subscription/full-backup encoding and decoding unchanged.
- RuleEntity: retain nonlocalized diagnostic fallback, move presentation summary out of the entity, use explicit UI Context for labels. Constructor, Parcelize annotation, fields and all DAO statements unchanged.
- SubscriptionBean: historical and current sources match after namespace replacement in the inspected files; no new allowance added.
- KeyValuePair: historical string serialization writes character count while current writes UTF-8 byte count. This is a real serialization difference, not approved in this checkpoint. Must inspect read path, compatibility fixtures, multibyte strings and migration behavior before updating its contract.
- DataStore, RoomPreferenceDataStore, RouteProfiles, RootRuntimeLayout and other serialization/backup checks are not resolved by this checkpoint.

The existing namespace check now shares one explicit reviewed transformation for the three entities between persistent-storage and serialization verification. No current-file snapshot, blanket exclusion or hash refresh. Source comparisons were performed against the signed rebrand snapshot; the full Python namespace check (including its earlier namespace transforms), Room and JVM checks have not been executed. No application source was edited.

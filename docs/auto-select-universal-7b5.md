# 7B.5 · Reviewing provider selections before import

## Entry points

The first subscription import passes a suspending decision from MainActivity through RawUpdater.importNew and SubscriptionAcquisition.loadForImport. The existing resolver, HTTP headers, identity, device retry rules, response classification and format checks remain authoritative. A content URI uses the existing bounded reader. No additional URL, proxy connection or probe is used for review.

ConfigurationFragment handles files, clipboard and individual ZIP entries. ScannerActivity uses QrImportPayload. Each structured input goes through SubscriptionFormatParser, including supported Base64 envelopes. Flat URI lists, physical JSON without balancers and existing Clash/SIP008 paths do not trigger group review. A ZIP keeps its expanded-byte and entry limits, with review per structured file before the combined insertion. Local profile copies are static. Review never treats a file name as a subscription URL.

## Trust boundaries

1. Check the envelope and JSON budget, duplicate fields, trailing data, native group admission and explicit topology before considering any group.
2. Use XrayBalancerPlan once per document for the tag namespace, routes, selectors, fallback references and observer coverage. Names and group tags have no cross-document identity. Overlapping members remain in every selected group. Each output carries its own strategy and monitor.
3. XrayAutoSelectDefinition charges documents, profiles, member occurrences, encoded definition bytes and burst samples against the same operation budget, including rejected and unchecked choices. The ceilings are 1024 documents, 4096 profiles, 4096 member occurrences, 8 MiB combined definitions and 65536 burst samples. Individual limits still apply. Structural ambiguity, malformed envelopes and exhausted budgets cannot be accepted by checking fewer boxes.
4. Review rejects references to helpers, proxy settings, detours, dialerProxy and control connections outside the member set. A simple freedom or blackhole fallback reference remains metadata only. No fallback is emitted. Checked members pass the normal strict AutoSelectValidator and SelectionXhttp gates. An ambiguous document may block the entire batch even if another document is valid.
5. ProviderReview exposes typed rows with operation-local positions, display labels, strategy, count, state and safe reason. Only a successfully validated row has a staged bean. Incompatible, dependency and unchecked rows cannot be selected. Selection uses object identity to preserve duplicate-looking definitions. Diagnostic summaries use counts and enum codes, never display labels or source settings. A future format adapter must prove its own topology and semantics before emitting the same review and checked domain model. Clash proxy-groups, selectors and URL tests have no implicit conversion.

## Consent and persistence

Without a decision callback the normal strict path fails at the first error. In an interactive review a completely valid package starts fully checked. A mixed package starts with nothing selected. The user must check eligible rows and confirm. The dialog includes the count of standalone physical profiles retained alongside the selection. Cancel or activity destruction aborts before insertion. The preview itself does not persist or resolve endpoints.

The original preparation, validation, dependency fences and Room transactions remain responsible for persistence. Local managed profiles use createImportedChains. New subscriptions use persistNew. No incompatible placeholder is inserted. No Room, SubscriptionBean, provider serialization or backup changes are required.

The choice is a one-time filter. A later completely compatible response may add previously omitted groups. It is not a permanent exclusion list. All existing subscription updates, including manual updates and group settings, remain strict. Failed parsing never reaches mutation. Ambiguous or missing prior groups remain protected by the refresh matching and removesAutoSelect guard. An incompatible sibling may therefore prevent subsequent refreshes until the source becomes fully compatible. User-owned groups and loopback cleanup remain under existing policies.

## Future source binding

An operator-provided structured URL can be added as its own subscription. A flat feed has no reliable key for a separate static JSON group. Do not attach by label, member overlap, array position, current host or port. For 7B.6 consider a versioned association of local source UUID, separately authorized structured-source UUID and stable upstream document key scoped to that source. Require explicit mapping consent and a dry-run diff. Keep credentials, headers and redirects isolated per origin. Fetch and validate complete snapshots before one fenced reconciliation, retaining old rows on ambiguity or loss. Include association references in backup remapping and test deletion, rebinding and ID preservation before enabling automatic synchronization.

## Transport and strategy boundaries

Native v2 weighted definitions continue to use the NF Core contract. External weighted names and settings.weights remain incompatible without a documented scheduler and matching vectors. Single-endpoint VLESS HTTP/2 stream-one and Reality auto retain the 7B.4 rules.

For packet-up, exercise concurrent POST queue limits, sequence handling, payload placement and chunk sizes, cancellation of blocked writers, retransmission and address checks on every new connection. For stream-up, establish both streams under controlled TLS, verify asymmetric failure closes both, and measure cleanup on pause, network replacement and shutdown. Require fresh numeric destination enforcement for every dial and packet path. A separate download address needs independent resolver, TLS, ingress and dependency checks before admission. No transport code or core pin changed in this stage.

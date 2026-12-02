# Import/export audit: protocol inventory

Baseline: material-interface at 7b8a06d2b38c734a319a1b1fa3924475a0a0a287.

This is a source-code capability inventory, not proof of third-party interoperability or successful device tests. “Conditional” means the existing serializer and policy can reject advanced or incompatible fields. An Xray capability flag is not a guarantee that build() accepts every option.

| Profile | Standard URI | SN | Xray JSON export |
| --- | --- | --- | --- |
| VLESS / VMess | Conditional | Yes | Conditional: TCP, WS, HTTPUpgrade, gRPC, XHTTP |
| Trojan | Conditional | Yes | Same transport restrictions |
| HTTP / HTTPS | Conditional | Yes | TCP only, conditional TLS |
| SOCKS4 / 4a / 5 | Conditional | Yes | SOCKS5 only |
| Shadowsocks | Conditional | Yes | Conditional cipher/options |
| Hysteria 1 | Conditional | Yes | No |
| Hysteria 2 | Conditional | Yes | Modern only, conditional |
| TUIC | v5 conditional | Yes | No |
| Naive | Conditional | Yes | No |
| Mieru | Conditional | Yes | No |
| Trojan-Go | Conditional | Yes | No |
| AnyTLS | Conditional | Yes | No |
| SSH | No | Yes | No |
| WireGuard | No | Yes | Conditional |
| AmneziaWG | No | Yes | No |
| ShadowTLS | No | Yes | No |
| Custom config | No | Yes | Not translated |
| Proxy Chain | No standalone URI | Portable chain bundle | Xray import handles supported detour graphs; not a standalone chain exporter |
| Neko plugin profile | UI excludes standalone link | Decoder recognizes legacy type | No |

## Existing coverage

- ShareLinkRoundTripTest: public clipboard and sharing paths, advanced options fallback, mixed groups and portable chains.
- ExternalShareCompatibilityTest and StandardLinkSecurityTest: external URI conventions and security aliases.
- XrayRoundTripTest, XrayAdditionalImportTest, XrayAdditionalExportTest, XrayChainImportTest, XrayCoreExportIntegrationTest: supported transports, JSON templates, extra protocols and chains.
- ShareQrCodecTest: QR encode/decode.

## Gaps to review in subsequent stages

- Compare active source fields directly, independent of byte serialization and re-export equality.
- Xray export/import: capability check vs actual conversion, defaults and unsupported active options.
- Standard URI: transport-specific options, duplicate or malformed parameters, TLS/security semantics.
- SN: versioned layouts, nested fields, dormant versus active values, complete AWG field coverage.
- QR and bulk import: capacity, malformed data, partial import reporting and chain dependency preservation.

The first additional regression fixture exercises every public persisted WireGuardBean field and inherited AbstractBean field, including AWG 3.1, auto MTU, NAT and dialer options. It is deliberately synthetic and tests serialization only, not the validity of a runtime tunnel configuration.

Do not add unsupported Xray or standard URI protocol claims merely to fill the matrix.


## Stage 3 — Xray JSON import

- Modern and legacy account layouts: protocol-specific fields and credential types.
- Transport envelopes: reject mixed nested XHTTP settings, conflicting transport aliases and invalid gRPC/mKCP values.
- TLS/REALITY: shared primary and download validation, explicit hybrid mode, conflicting aliases, TLS version range.
- Additional profiles: HTTP, SOCKS5, Shadowsocks, single-peer WireGuard and Hysteria2.
- Mixed native chains: reuse runtime TCP/UDP policy and preserve physical hop order. Unknown capabilities are not proof of compatibility.
- File/clipboard path: reject trailing data for recognized Xray JSON, propagate validation errors and insert managed Xray profiles atomically.
- Scope: imports managed outbound profiles, not the full Xray routing, DNS, or inbound policy. Subscription chains, Xray-specific unsupported parameters, and independent download detours remain unsupported.
- Verification: regression workflow uses the existing Preview compile/test workflow without forcing a native rebuild. A successful device connection is not implied by these source changes.


## Stage 4 — Standard Link

- Existing protocol-specific serializers and StandardLinkPolicy remain in place.
- VLESS/VMess/Trojan: reject conflicting singleton parameters and invalid numeric/security fields; preserve hybrid aliases.
- Shadowsocks/SOCKS/HTTP: legacy credential decoding, URI delimiter isolation, TLS verification aliases.
- Hysteria/TUIC/Naive: port ranges, speed extensions, obfuscation, pinning, relay flags and concurrency validation.
- AnyTLS/Mieru/Trojan-Go: REALITY prerequisites, port binding and encryption validation.
- Shared URI builder: only the authority is modified when adding an explicit default port; never replace matching path/query text.
- XHTTP standard capability: validate normalized transport equivalence after share conversion; otherwise use the existing SN fallback in compact exports.
- Tests compare selected original connection fields directly. The JVM suite and device/third-party checks are still required. Non-standard protocol extensions are not claimed to be universally portable.


## Stage 5.1 — SN schema inventory

The compressed URI uses sn://type?payload (zlib and Base64URL), and the legacy URI uses sn://type:payload (uncompressed Base64). Both share the same binary schema. The outer versions are now declared in SnProfileSchema; the current serializers are checked against the registry without changing their wire format. Nested StandardV2RayBean, AbstractBean metadata and subscription versions remain independently checked. The SOCKS v0 test constructs the historical layout directly rather than merely wrapping current bytes in the legacy URI.


## Stage 5.2 — independent SN fields

Audit all current registered non-WireGuard bean fields, including inherited metadata. The new field-level test mutates one field at a time and verifies the restored value; selectors are exercised across transport, TLS, SSH auth and Hysteria versions. Inactive fields in conditional legacy layouts are deliberately excluded in that variant and checked in an active variant instead. The legacy hybrid boolean is derived from the authoritative mode. Old V2Ray schemas without a hybrid flag now use auto instead of implicitly disabling it; existing explicit true/false remain unchanged. No binary version bump.


## Stage 5.3 — WireGuard and AWG SN migration

All fields of the current WireGuard v7 serializer are already independently covered by ShareFieldInventoryTest. No schema or runtime changes are required by this source audit. WireGuardSnMigrationTest constructs independent binary fixtures for reader layouts v0–v7, checks both URI encodings, explicit zero MTU/keepalive and defaults for absent fields, and compares generated native endpoint JSON for plain WG/WARP, multiple peers and representative AWG parameter sets (1.0, 2.0, 3.1). These are synthetic fixtures, not live server tests. Legacy stored Reserved is preserved by SN but intentionally not passed to AWG. Multiple peers and dialer are checked on plain WG only, matching current runtime policy.


## Stage 5.4 — portable chain bundles

Keep bundle version 1 and package-local indexes; dependencies are emitted before dependent chains and remapped by identity in the existing database transaction. Repeated hops and distinct profiles with identical settings are not deduplicated by value. Apply the existing runtime transport policy to each expanded chain at export and import, including nested chains, fixed WireGuard listen ports, full config hops and external engine restrictions. Reject coerced bundle version/name values, trailing JSON, duplicate supplied IDs and mismatched lookup IDs. Unknown transport capabilities remain unknown, not proof of connectivity. Subscription groups and group front/landing routing are not encoded by this bundle.


## Stage 5.5 — SN integrity and final validation

Preserve the current zlib/Base64URL and historical uncompressed encodings, all existing per-profile size and version checks, and strict trailing-data rejection. A portable bundle additionally charges each independently decoded or encoded leaf against a 16 MiB aggregate raw member budget, preventing a small outer JSON from multiplying the 4 MiB per-profile limit by hundreds of members. The single-profile import path now propagates SN parser failures directly; mixed subscription lists retain their existing tolerant behavior. Regression fixtures cover the aggregate boundary and the managed single-link import path. No binary format change or native core change. Full JVM/device regression remains pending.


## Stage 6.1 — QR payload selection

The existing ZXing codec, quiet zone, UTF-8, detector verification and mask selection are unchanged. ProfileQrPayload now centralizes explicit format selection for the production share menu and tests. Standard uses the existing loss-prevention policy; SN handles standalone profiles and portable chains; Xray Modern and Legacy use compact JSON from their respective exporters. No silent format substitution. The asynchronous chain export captures its display name before starting. Menu availability is a capability check, not proof that every option or payload fits a QR symbol; the exporter and codec still validate at generation time. Tests exercise production payload selection and both Xray formats. Device scanning and new JVM tests remain pending.


## Stage 6.2 — QR capacity and exact raster

Retain ZXing's exact capacity decision and error correction L. Reject input above the absolute version-40 numeric character ceiling before encoding; byte-mode and multibyte payload limits are smaller. Generate a module matrix with the complete quiet zone, scale by integer pixels (at least three per module) and verify the actual returned raster with the normal detector. Bound raster dimensions to 1600 pixels. A small window that cannot display the full verified bitmap reports an error instead of scaling it down. No truncation or automatic format substitution. Tests include dense ML-DSA-65-size payloads, small requested rasters, quiet zones, Unicode overflow and oversized SN content that remains intact outside QR. No multi-symbol format introduced; physical camera behavior remains to be tested.


## Stage 6.3 — QR scanner import

ScannerActivity previously called RawUpdater without the managed chain callbacks; portable SN bundles could not reach the transactional ID reconstruction path. Camera and gallery now use QrImportPayload, preserving Xray/SN chain dependencies and committing each decoded profile batch via createImportedChains. Count includes newly reconstructed chains; group selection changes after successful insertion. Subscription forwarding and sanitized error notifications remain intact. Gallery selection claims the import session before launch, resets it on cancellation, and bounds decoded image dimensions to 4096 pixels on both modern and legacy Android paths. Camera permission denial leaves gallery import available. Added parser-level tests for bundle identity, both Xray formats, invalid content and subscription forwarding. Camera/picker lifecycle and physical image decoding still require Android device verification.


## Stage 6.4 — production QR round trips

QrRoundTripFixture connects ProfileQrPayload, ShareQrCodec, ordinary ZXing image detection and QrImportPayload in a single test path. Existing valid Standard Link fixtures are reused, along with SN profiles including advanced TLS/ECH/mTLS and AWG 3.1 synthetic settings. The Xray suite adds compact Modern/Legacy QR round trips for supported protocol families, comparing reconstructed connection fields and re-exported JSON. The nested SN Bundle test checks order, shared dependency identity and serialized leaf data. These tests exercise the actual production raster and parser but not the Android camera, gallery UI or Room transaction; those require device/integration verification. No production code or core changes in this stage.


## Stage 6.5 — QR errors and scan session lifecycle

Camera and gallery import ownership is now represented by an atomic QrScanSession with explicit ready, picker, importing, retry and closed states. Pending picker ownership is restored on activity recreation; canceled or duplicate results cannot claim another active import. On a wholly failed import, the user explicitly acknowledges a generic error to rearm scanning rather than repeatedly processing the same camera frame or closing immediately. Successful gallery batches finish even if some images fail; duplicate gallery URIs are ignored and subscription forwarding ends the batch. Error messages do not include scanned credentials. QR dialog arguments are checked without non-null assertions. Pure JVM tests cover session transitions, not Android lifecycle delivery. No native core changes. Full regression and device verification still pending.


## Stage 7 — regression gate

The branch-only audit workflow now runs on Android source or test changes as well as workflow edits. It invokes Preview compile-only, unit tests enabled, ARM64 fast mode and no forced core rebuild. The SN field inventory exercises the inherited HTTP binary layout on synthetic transport variants; this is not a claim that those variants are supported at runtime. Before merging, require successful compilation and unit tests on the latest commit, followed by a Preview APK and device checks.

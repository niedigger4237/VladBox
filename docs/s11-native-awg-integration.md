# S11B.1/C.1 — native AWG managed-chain groundwork

Pin the green NF Core ba0bcd879216713fc9a2859a554411c8cadd3a67 for both ROOT and embedded builds.
Extend the managed Proton over AWG graph's outer endpoint to admit validated ip/id/ib.
Keep the inner Proton UDP endpoint, DNS and detour unchanged. Generated native candidates
replace the generator's legacy I1/I2 only, retaining other AWG fields and enrolled credentials.
No arbitrary imported profile rewrite. Six native profiles are available to the preparation API;
existing auto-selection and UI defaults stay unchanged until integration tests pass.
Tests cover generated candidates, account reuse, both-hop parity, managed import/clone/export/render,
and invalid profile rejection. The standalone WireGuardBean / INI editor path is not yet migrated.
WP Toolkit, runtime network recovery, per-network cache and real mobile verification remain separate.

## S11B.2 — integrated native candidate selection

Expose the bounded twelve-candidate list to the existing Proton Converter auto-selection path.
Adaptive mode verifies a cached candidate first, then ranks native QUIC, legacy QUIC, native
non-QUIC, and legacy SIP tiers. FIRST_VERIFIED stops at the first successful complete probe;
LOWEST_LATENCY checks all candidates. The manual/unverified path remains the legacy default.
Both existing HTTPS probes are required and cancellation/preparation failure behavior is unchanged.
Keep legacy diagnostic IDs stable; report the actual native profile in logs and results.
Keep one native generator seed per registration session so the domain is stable across candidates.
There is no persistent/per-network preference, runtime recovery or independent native endpoint
port rotation yet. Prior integrated preview 50139043597 passed. New CI pending.

## S11B.3 — bounded WARP candidate pool

Generate ten native candidates per selection from existing WARP numeric prefixes
(162.159.192/195, last octet 1..10), the four established UDP ports and the bundled
domain catalog. Keep six legacy fallback candidates unchanged, maximum 16 attempts.
All six native profiles remain present; four additional candidates cover QUIC variants.
Use distinct endpoints for the initial native set; preserve an admitted cached exact
(endpoint, strategy, domain) tuple by replacing a same-strategy candidate. Domain is
part of candidate identity and is used in both actual probes and exported config.
No arbitrary scanning, no new registrations, no changes to peer-dependent AWG fields.
Diagnostic lines log validated endpoint/profile only, not domain or credentials.
Previous selection CI was still in progress at implementation time; new CI required.
No persistent network cache or runtime recovery changes.

## S11B.4 — bounded physical-network hints

Use the existing VpnDnsCacheNetwork physical scope (boot/handle/interface/DNS) plus registration route mode.
Store only verified candidate tuples in an activity-owned in-memory LRU (8 contexts, 30-minute
monotonic expiry). Unknown scope never reuses or stores a hint. Reuse still runs both HTTPS
probes. Check the captured scope before each candidate/probe, after the probe and before
publishing a verified result. Reject a detected change instead of caching success for the wrong
network. Reset and disabling reuse clear hints. Exhaustion removes the current scope's hint.
No new network permissions, SSID collection, subscriber identifiers, credentials or disk persistence.
Scope snapshots are not a continuous handover monitor and cannot identify a reconnect as the same
network after the handle changes. Runtime recovery, durable carrier-level cache and standalone
AWG editor are not implemented here. Previous CI 50142759456 and 50143782938 passed.

## S11C.2a — standalone AWG profile schema and editor

Append IP/ID/IB to WireGuardBean binary layout v12; v0–11 retain independent fixtures.
Expose the fields in AWG 2.0 editor, with EN/RU labels, INI import/export and native endpoint
options. Preserve I2–I5 and reject manual I1 conflicts instead of silently clearing user data.
Plain WG and Proton stream admission remain unchanged; switching off AWG clears new fields.
Standalone sing-box JSON continues to use the existing custom ConfigBean path; no automatic
conversion to editable WireGuardBean is added. INI with IP/ID/IB is an NF Core extension,
not a promise of compatibility with arbitrary external clients. WARP Generator remains next.
New CI required; network-cache CI was running at start of this step.

## S11C.2a follow-up — schema registry and runtime cache

CI 50151051151: 1595 JVM tests, 14 failures. Nine failures were the SN registry still
advertising v11 while WireGuardBean writes v12; five were Maven HTTP 429 fetching the
Android 15 Robolectric runtime. Advance only the WG registry entry, extend the independent
all-field serialization fixture to exercise IP/ID/IB, and retain historical fixtures.
Prime the exact Android 15 runtime alongside Android 14 with the existing SHA-512 checks
and mirror fallback. Keep both cache keys independent. No test exclusions or compatibility
relaxations. New full preview required.

## S11C.3a — native I1 in Hub WARP Generator

Add an opt-in native profile to AWG format (six supported profiles), with a distinct NF Core
INI filename. Old AWG, WireSock, Mihomo and Xray export paths remain unchanged. Native mode
uses declarative IP/ID/IB, no generated CPS I1/I2, and retains explicit I2–I5. Reject conflict
and incompatible formats before registration; clear only previously automatic signatures
when changing modes. Preserve generated domain in the edit path. Verify all six native outputs
through the actual WireGuardConf reader, advanced booleans, redaction, repeat rendering and
invalid options. Prior CI 50154593362 passed. This is manual generation, not standalone auto
selection; WP Toolkit and runtime Recovery remain separate. New CI required.

## S11C.3b — standalone verified WARP generator

S11C.3b.1 extracted standalone outer endpoint composition without changing Proton's
two-hop requirements (CI 50159117574 passed). S11C.3b.2 uses Hub's real INI reader
and endpoint builder for the actual exported profile, with an isolated HTTPS probe,
numeric peer and full dual-stack routing (CI 50161725897 passed). S11C.3b.3 adds
single-hop selection with the existing bounded candidate catalog, ordering and modes;
it returns the exact successful rendering (CI 50164764005 passed).

S11C.3b.4 exposes opt-in verified selection in Hub WARP Generator; manual generation
remains the default. The same enrolled account is reused. The separate session-local
hint cache uses physical network scope and registration route, bounded to eight
contexts and thirty minutes. Known network changes abort publication; unknown
network scope cannot use or store hints. Every reused hint must be probed again.
Progress is localized; success shows measured HTTPS latency and selected endpoint/profile.
Editing a verified output explicitly returns to manual mode and clears verification.
Logs carry attempt count, validated profile label and latency, not domains or keys.
No durable cache, WP Toolkit integration, runtime recovery or actual operator tests.
Manual signature/endpoint overrides, restricted routes, single-stack and incompatible
AWG 3.1 boolean options remain outside verified selection. New CI and real device
verification required.

## S11D.1 — opt-in direct outer AWG recovery

Both embedded VPN and ROOT now pin Core 71ccb969530ccab8d9137e7c8e0fa91286f3c503.
For experiments use the existing full sing-box JSON profile path. Set the boolean
`nf_awg_adaptive_recovery` beside `amnezia` only on the direct physical endpoint.
The ordinary editor, INI import and generated configurations leave it off.
Standalone and outer AWG with chain consumers share S10 admission. Only one
numeric userspace UDP peer with declarative QUIC and enabled pauses is eligible.
After a successful S10 reopen, one original retry precedes up to two temporary
browser alternatives within 45 seconds. Cooldown is five minutes. A matching
authenticated response can prioritize a later retry. No user profile change.

DNS, inner-detour failures, loss of the physical network and UDP open errors
do not independently authorize this trial. A silent UDP black hole can also
cause a handshake timeout. S10 supports local readiness and graph ordering,
not proof of inner HTTPS health. No extra reconnect owner or service changes.
The WP Toolkit probe uses the separate generator snapshot ba0bcd8 without
runtime recovery. See [device checks](s11-device-checks.md) before promotion.

## S11G.1 — experimental core synchronization

ROOT and embedded VPN now use the same reviewed NF Core snapshot 0977990a113b854732d2562ef1329461d5f1ca09.
This includes S11F.2, S11D.2 and S11F.3a/b: CPS publication, bounded TCP
listener recovery, owner-managed detour AWG trials, IPv6 length validation
and AWG 3.1 ambiguous transport authentication. No editor/import/generator
default is changed. The existing full JSON profile may explicitly opt in
on a numeric single-peer QUIC AWG ClientBind with a real detour; S10 owns
the network reset. The native physical path keeps its separate admission.
Do not opt in on unrelated protocols or infer remote reachability from a
logical ClientBind reset. The original profile remains unchanged.
The Preview build and real device matrix are required; do not release.

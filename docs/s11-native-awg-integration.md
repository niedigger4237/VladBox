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

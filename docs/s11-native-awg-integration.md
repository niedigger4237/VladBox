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

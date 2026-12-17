# M7A.2 — LxBox Cloudflare MASQUE interoperability

Reviewed LxBox db4e4800174848f59e173bda0f0a8fc871a6f939 and sing-box-lx
d5b7200f0eb148c8f95fcbd407c0fdff77c36e98 (option/masque_lx.go,
protocol/masque/outbound.go, transport/masque/profile.go, client_h2.go,
SPEC 074). Convert the flat Cloudflare JSON at the import/build boundary,
not in the database schema. Preserve explicit SNI, endpoint, key material,
host addresses and H2/H3/Auto; Auto uses the same endpoint as LxBox.
Do not reuse the legacy NF Core registration profile. Reject unsupported
fields and mixed dialects rather than silently dropping options. Current
MTU is 1280; standard profile, idle timeout, disable_sni and other
unmapped options remain unsupported. No live credentials in fixtures.
Core changes: H2 Capsule-Protocol header, connected UDP dial for H3,
both causes on failed Auto fallback. Keep existing pinning, sequential
bounded fallback policy and NF Core lifecycle. No claim of wire parity or
device success until CI and real device tests.
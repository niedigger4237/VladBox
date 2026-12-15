# M7A.3 — MASQUE TLS server name

Reviewed sing-box-lx profile defaults (d5b7200f0eb148c8f95fcbd407c0fdff77c36e98).
NF Core static WARP credentials now default to www.cloudflare.com only
when the TLS server_name is absent/empty. Explicit names, legacy registration
and L4 defaults are unchanged. Peer ECDSA public-key verification is unchanged.
Both transports use the selected TLS config; log the selected server name.
LxBox imports preserve explicitly supplied names; missing names are resolved
by the core, not stored in the app. WP Toolkit has an editable SNI in MASQUE
settings, separate from its account registration, with hostname validation
and preservation across all export formats. The built-in Hub WARP Generator
does not yet have MASQUE account generation: that is M7D, not part of this fix.
No live-network success claim; use the Preview to test connectivity.

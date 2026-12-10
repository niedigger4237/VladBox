# ROOT System DNS — managed physical network DNS

## Current implementation

Adapted from [AndroidLibBoxLite](https://github.com/Asterisk4Magisk/AndroidLibBoxLite/tree/30ad55d3bfd314cc9eb1f90aa3c6e6394ed64f24),
with source attribution and licensing retained.

For managed bundled ROOT configurations on Android API 29+, the plain local
`dns-local` and `dns-direct` transports are rewritten to the private
`nf-android-system` marker. DNS tags and rule references are unchanged.
System Bootstrap DNS uses dns-local. Raw JSON, external cores and ordinary
VPN keep their existing behavior.

The embedded DEX observer obtains the active eligible physical network's DNS
endpoints through ConnectivityManager and sends validated snapshots over a
private inherited socketpair. It performs no DNS queries itself. The core's
standard local DNS transport uses its own outgoing sockets and existing ROOT
bypass policy. No global netd, UID, DNS-port or provider-IP exemption is added.
The observer runs only for CLI run with the marker, stops on reload/exit,
and requests graceful shutdown on channel loss. Existing boot configurations
retain the marker.

Only the current eligible physical network is accepted; no cross-network
fallback. Active or strict Android Private DNS publishes an empty snapshot
rather than silently downgrading to plaintext. Automatic Private DNS inactive
is treated as ordinary network DNS. Empty snapshots return an explicit error.
Use explicit encrypted DNS when required. The private marker uses only generation-scoped memory caching when eligible. This is network-provided DNS, not Android's native resolver.

## Validation

Preview run [46241614260](https://github.com/niedigger4237/VladBox/actions/runs/46241614260)
passed native compilation; the subsequent run
[46242483654](https://github.com/niedigger4237/VladBox/actions/runs/46242483654)
passed JVM tests and APK assembly using the native cache. The user confirmed
working DNS and connectivity in BPF2SOCKS (including provider DNS with Local
and remote DNS with Remote Preferred), then reported successful resolution
and connectivity in the three remaining ROOT modes: TUN2SOCKS, TUN and MIXED.
These are initial device checks, not exhaustive DNS-policy or leak tests.
The user subsequently confirmed successful Wi-Fi/mobile handover and Service
Control checks. Start on Boot is deferred; Private DNS behavior still needs
explicit validation.

## Retired native diagnostic

The earlier standalone ROOT native resolver used android_res_nsend via
libandroid. On mobile data the isolated probe succeeded with ROOT off
(18 ms) but timed out after five seconds with BPF2SOCKS active. The core
received repeated SOCKS UDP flows to the carrier DNS server. The pinned
BPF2SOCKS implementation classifies by executing UID/GID, whereas Android
native resolution creates upstream sockets in the system resolver process.
The managed DNS observer avoids depending on those sockets.

Stage 5 removes the obsolete 0016 native probe patch, android-dns-probe CLI
and its host test invocation. The 0017 transport registration/cache policy,
0018 managed observer and protocol/helper tests, and nf_root_android_dns
build tag are retained. The ordinary VPN native resolver is untouched.
The cleanup requires a fresh native build and regression check.

## Lifecycle audit

The snapshot reader is stopped and joined before clearing DNS state or starting a new observer. Intentional stop suppresses late frames and read errors. Host regression tests exercise stop versus frame/error delivery, duplicate suppression, empty snapshots and unexpected observer failure, with the Go race detector enabled. Device and CI checks remain pending for this change.

## Diagnostic audit

The Java observer reports changes to default network handle, DNS endpoints and availability reason via stderr (no default network, lost network, unavailable properties, ineligible network, active/strict Private DNS, no usable DNS, or ready). The core reports helper start/stop, accepted initial snapshot and changed endpoint count. Diagnostics are state-change only; no query names, Private DNS hostnames or per-query logging is added. Snapshot protocol, DNS routing and cache policy remain unchanged. Validate visibility in the supervisor logs on device.

## Cache audit

Protocol v2 carries a strictly increasing observer generation, including changes to the active network with identical DNS endpoints. Every applied snapshot receives a fresh process-local cache generation; the transport environment includes it, and existing sing-box environment checking rejects cache stores across changes. Managed DNS uses normal TTL memory cache only; no persistent cache, non-expiring cache, optimistic responses or RDRC/response-checker caching. Global and per-rule cache disable flags still apply. Empty snapshots bypass caching. No change to other DNS transports. Host tests cover generation changes with identical endpoints and empty snapshots; full core compilation and device tests remain pending. Network callback latency still bounds how quickly changes are observed.

## Final audit regression gate

The native build now also runs DNS Client tests with the race detector: same-generation cache hits, changed generations, unavailable network, no cross-generation cache stores, disabled/non-expiring cache and response-checker exclusions, asynchronous exchange and lookup. The fixtures use a synthetic transport, not real Android network sockets. Full CI and device verification are required before merge; Start on Boot is still pending.

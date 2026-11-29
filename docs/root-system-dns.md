# ROOT Android System DNS — isolated diagnostic (stage 1)

The standalone Android ROOT core currently uses the Linux local resolver.
The embedded VPN resolver is a separate implementation. This patch adds a
native DNS wire exchange using the NDK API (Android 10+, dynamic libandroid
lookup to retain the API 24 build baseline). It does **not** replace the local
transport, change DNS rules, modify firewall policy, or enable a fallback.
Only the bundled ROOT CLI is built with the diagnostic command.

After rebuilding the core, use its actual executable path as root:

```sh
/path/to/libsingbox.so android-dns-probe example.org A
/path/to/libsingbox.so android-dns-probe example.org AAAA
/path/to/libsingbox.so android-dns-probe example.org HTTPS
/path/to/libsingbox.so android-dns-probe example.org TXT
```

Each probe requests no Android cache lookup/store, has a five-second caller
deadline, and reports only the response code, number of answers, and duration.
A zero network handle requests unspecified network selection from Android.
The optional --network-handle accepts an Android Network handle, not netId.
A reply with zero answers is not a transport error (e.g. NODATA).
The resolver result or cancellation consumes the descriptor; do not close it
again. No fallback to direct/public DNS is allowed.

Run with ROOT disabled first, then with each ROOT mode active and a working
network Direct DNS, with Private DNS off and enabled. Compare response codes,
timeouts and capture/log evidence. In particular test UDP/TCP 53, Private DNS,
network handover and a fresh query without a cache hit. Netd creates the actual
upstream sockets, so successful probe alone does not prove no recursion or
bypass; inspect actual captures before enabling. Do not globally exempt netd
or DNS ports as a shortcut, since this can bypass managed DNS for other apps.
The production transport, network selection, cache invalidation and
Service Control/boot integration remain pending on-device verification.

## Stage 2 — managed bundled ROOT integration

Android API 29+ managed ROOT configurations now replace only plain local
`dns-local` and `dns-direct` transports with the private
`nf-android-system` type. Tags and DNS rule references remain unchanged;
system Bootstrap DNS uses dns-local as before. Raw JSON, external core and
older Android keep their original behavior. The embedded VPN registry is
unchanged. The rewrite occurs before ROOT boot snapshots are created.

The new transport uses the Android-selected default network (handle 0) for
every exchange and does not silently fall back to public DNS. For the initial
integration, both the core and Android DNS cache are bypassed for this
transport; the other DNS transports retain their cache behavior. Requests
are bounded to five seconds after admission, 32 concurrent total and two
per identical question. This is a conservative circuit breaker, not a
guarantee against netd capture; legitimate bursts can also get a busy error.
Do not claim provider/Private DNS routing correctness without device tests.

The user confirmed the isolated probe succeeded both without ROOT and with
ROOT active. Real managed transport operation, all four modes, handover,
Private DNS, and boot/Service Control remain to be tested.

## Stage 3 — confirmed mobile-network recapture

Device evidence: on mobile data, the no-cache native probe succeeds with ROOT
off (18 ms, two A answers), but times out after five seconds with BPF2SOCKS
active and Local Direct DNS. The core receives repeated SOCKS UDP flows to the
carrier's DNS server on port 53. AWG successfully establishes its session.
A private Wi-Fi router DNS can avoid capture due to existing CIDR exclusions.

Pinned bpf2socks v1.2.4 (be058b9ac8d7b8ba05ddba9424d159ca0dab7a28),
`bpf/cgroup_prog.c`, checks the executing task UID/GID with
`BPF_FUNC_get_current_uid_gid`. AOSP resolver creates the upstream socket in
the system resolver process. Android may chown/tag plain DNS sockets for the
requesting UID, but that does not change the executing task UID in the cgroup
hooks. The public NDK raw DNS API provides no per-request SO_MARK setter.
A blanket netd/DNS UID, port or carrier-IP bypass would also exempt unrelated
application DNS and is not an acceptable managed DNS fix.

The transport now warns at most once per 30 seconds per tag about native
resolver deadlines and admission-guard rejections, without printing domains.
This is diagnostics only, not a capture fix. No routing exceptions added.

Potential paths requiring separate validation:
- A resolver-side mark/classification for requests from the ROOT core only.
  This requires system resolver integration and a verified mark contract
  across cgroup BPF, iptables and sing-box TUN.
- A separate managed network DNS transport that obtains the active network's
  DNS servers and opens its own protected direct sockets. This is not the
  Android native resolver; Private DNS strict/automatic policy, network changes,
  autonomous boot and Service Control must be explicitly handled before use.
  Do not silently downgrade encrypted Private DNS or substitute public DNS.

Until a capture-safe solution is verified, use an explicit Direct DNS and
explicit IP-literal encrypted Bootstrap DNS in ROOT on affected networks.
Avoid explicit System DNS DNS Rules on these networks.

## Stage 4 — managed network DNS

Adapted from AndroidLibBoxLite commit 30ad55d3bfd314cc9eb1f90aa3c6e6394ed64f24, preserving source
attribution and licensing. The private nf-android-system marker now wraps
standard local DNS with a context-scoped managed source. The embedded DEX
observer reads ConnectivityManager link properties, sends validated DNS
endpoints via an inherited socketpair, and never performs DNS queries.
Core direct sockets use the existing ROOT bypass mechanism; no new UID,
port or IP bypass. Original native probe remains diagnostic only.
Observer runs only for CLI run with the marker, closes on stop/reload,
and requests graceful shutdown on channel loss. Ordinary VPN and raw
local transports remain unchanged. Existing boot configurations retain
the marker.

Only the current eligible physical network is accepted. Active or strict
Android Private DNS publishes an empty snapshot, rather than silently
downgrading to port 53. Automatic Private DNS inactive is treated as
ordinary network DNS. Disable Private DNS for initial tests; use explicit
encrypted DNS if required. Empty snapshots return a clear error. Cache
remains disabled for the private marker. This is network-provided DNS,
not the original Android resolver or its Private DNS implementation.

Host codec and helper tests wired into the build. Build/device, SELinux,
handover, all four ROOT modes, boot and Service Control not yet verified.

Stage 4 patch format correction: regenerate the three modifications against the pinned extended source using contextual unified hunks. Exact old-line matches and identical reconstructed output checked; actual git apply/build still require CI.

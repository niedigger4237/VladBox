# DNS rule strategy migration (sing-box extended 1.14.3)
Pinned core: `d9442d14b19ddd02605bf3ee893a171947038e19`.

- Keep supported global `dns.strategy`, outbound `domain_resolver.strategy` and route resolve action strategy.
- Omit generated DNS-rule overrides equal to the global default.
- Generated FakeIP remains IPv4-only: with dual-stack or IPv4-only global defaults, omit its IPv6 range and legacy rule strategy. The pinned FakeIP transport returns NOERROR with empty answers for an unconfigured address family. The router skips FakeIP during internal lookup. With IPv6-only global defaults retain the legacy IPv4 exception; the DNS client would otherwise reject A before calling the transport.
- Preserve distinct Direct and Remote strategies, including explicit Remote rules when Direct is the global default. A different preferred family for internal DNS lookups cannot be represented faithfully by query_type matching: new-mode lookup ordering uses the global or caller lookup strategy.
- Do not generate query_type rules alongside retained legacy strategies: this combination fails the pinned router's startup validation.
- Raw imported configurations and user JSON overrides are not automatically rewritten. They may independently require migration.
- The FakeIP change targets A/AAAA responses, not arbitrary DNS question types; runtime behavior for HTTPS/SVCB and caller-supplied lookup strategies must be checked on the pinned core. Do not promote this branch before testing.
- This affects generated configs across service modes, not firewall, BPF, tethering, or route rule generation.

## Modern and Legacy modes
`dnsEngineMode` defaults to modern when no saved value exists; explicit Legacy selections are preserved; both saved per-resolver preferences remain intact. Modern uses a separate global preference (`dnsGlobalStrategy`, default auto = service IPv6 mode). The DNS main server and routing order stay unchanged. Managed generated rules omit legacy strategy. FakeIP rules match A/AAAA only; other queries continue through remaining DNS rules. With IPv6-only, IPv4 FakeDNS is disabled in modern mode (legacy still uses the prior exception). ROOT TUN continues to exclude FakeDNS. Imported raw JSON and custom overrides are not rewritten. A custom rule-set or override requiring legacy DNS can still conflict with modern query_type. No core or firewall changes.

## Routing profile backup and restore

Version 1 JSON backups selected with Routing profiles and DNS rules include
`routingProfilesV1`, a snapshot of all profiles and the selected profile ID.
The active rules table and DNS preferences are authoritative at export time.
The older active-only `rules` and `dnsRulesV1` fields remain for older readers.
A full routing snapshot replaces all routing profiles; an older active-only
backup affects only the selected profile. Settings-only imports preserve DNS
rules. Full profile DNS snapshots are validated before import; invalid
Evaluate references or unsupported managed rule combinations are rejected.
Android backup rules also include the routing profile preferences file.
The JSON format does not include DNS cache databases or SRS file contents.

## Advanced DNS response rules in Modern mode

The existing global/per-profile Custom Config merge supports `dns.rules+` (append)
and `dns.+rules` (prepend). Prefer append to preserve generated bootstrap,
domain, block and FakeIP precedence. Appended rules apply only if earlier
rules do not terminate evaluation. Do not use prepend unless intentionally
overriding the generated DNS policy.

Example (only unmatched example.org requests, no change in DNS transport):
```json
{
  "dns": {
    "rules+": [
      {
        "domain_suffix": ["example.org"],
        "action": "evaluate",
        "server": "dns-remote",
        "tag": "example-answer"
      },
      {
        "domain_suffix": ["example.org"],
        "match_response": "example-answer",
        "response_rcode": "NOERROR",
        "action": "respond"
      },
      {
        "domain_suffix": ["example.org"],
        "action": "route",
        "server": "dns-remote"
      }
    ]
  }
}
```

This illustrates explicit response-based selection; the fallback can cause a
second DNS lookup. It is not automatically enabled and is not a recommended
performance optimization. If a matching generated rule already terminates,
this example is not reached. Internal lookups also obey the global strategy.

Managed Modern configurations now receive structural validation after both
custom JSON merges, before core startup. Legacy rule strategies, missing or
forward evaluate references, duplicate tags, direct address response filters
without match_response, nested evaluate/respond and evaluate on FakeIP are
rejected with a rule path. Raw full-core configs and Legacy mode are untouched.
The core still validates SRS metadata, available servers, full option schemas
and conditional runtime response availability; the application check is not
a replacement for sing-box check or device testing.

## Optimistic DNS Cache
Optional Modern setting: `dnsOptimisticWindow`. The application default is 72h; Off remains selectable. The explicit
Default (3 days) selection emits `dns.optimistic: true` and inherits the
core's default stale window (3 days in the pinned version). Manual windows
30s, 5m, 1h, 24h, 72h emit `dns.optimistic: {"enabled":true,"timeout":"5m"}`
with the selected duration. Existing 72h selections remain explicit. The window is measured from original TTL expiration, not query
timeout. Pinned core returns stale entries with TTL 1 and triggers its own
refresh. No application polling, extra worker, persistent cache enablement,
or firewall changes. Legacy, URL-test generation and raw imports do not
receive the managed setting. Saved preference survives mode switching.
Per-rule disable_cache remains valid (FakeIP bypasses DNS cache in the core).
Custom JSON can override the generated option; after merging, Modern mode
rejects enabled optimistic cache combined with global disable_cache or
disable_expire. The core remains authoritative for option schema and timing.
Imported/older ROOT cores must support sing-box 1.14 before enabling.

## DNS query timeout and memory cache capacity

Both the original v1.14.3 and pinned extended core use 10s by default
(`constant/timeout.go`) and clamp the in-memory LRU capacity to at least
1024 (`dns/client.go`, NewClient). Modern managed settings expose
`dnsQueryTimeout` and `dnsCacheCapacity` separately from the optimistic
stale window. Default omits each field independently; manual settings emit
`dns.timeout` as a duration and `dns.cache_capacity` as an integer.
Allowed durations: 3s, 5s, 10s, 15s, 30s. Allowed capacities:
1024, 2048, 4096, 8192, 16384. The application default is 4096; the explicit Default selection inherits the core value. Invalid saved values inherit core defaults.
These are bounded application choices, not upstream recommendations.
Capacity counts cached entries, not bytes; larger capacity may consume
more memory. DNS timeout applies to an individual query and background
refresh, not the entire proxy connection; rule/explicit resolver overrides
can take precedence. No changes to FakeIP cache, disk caching, resolver
routing, legacy managed settings, URL-test settings or raw full imports.
User JSON overrides retain their existing precedence.

## Server domain resolver and bootstrap audit

Original v1.14.3 `common/dialer/dialer.go` selects an explicit
domain_resolver before route.default_domain_resolver. With an explicit
resolver it can resolve the server locally even with a detour; the detour
still carries the outbound connection. WireGuard endpoint peer resolution
also uses these query options (`protocol/wireguard/endpoint.go`).
Do not remove explicit resolvers from chained outbounds or change the
selected DNS transport automatically.

Managed bootstrap stays dns-local -> dns-direct -> dns-remote
(dependency order; dns-remote has proxy detour). The default outbound
resolver remains dns-direct. Explicit resolver values provided by protocol
builders (WireGuard advanced dialer) and custom outbound JSON are preserved
instead of being overwritten by the generated default. URL tests retain
their prior direct resolver behavior; customOutboundJson still merges
after generated fields, as before. Raw full config imports are unchanged.
An explicitly configured resolver using a proxy that requires that same
resolver to start can still cause a cycle; the core validates dependencies,
and user overrides are not silently redirected. No change to system local
DNS selection or firewall/tethering.

A shared first hop can already have tag "proxy" or a selector name rather
than the proposed g-ID. Resolve its actual existing tag before linking
the previous outbound's detour or external mapping route. No change to
the order or intended members of chains. Unit tests exercise tag selection
and resolver policy; full chain startup and Android network tests remain
required.

## Optional Bootstrap DNS

Available in both Legacy and Modern managed modes (including URL tests).
System DNS preserves the previous `dns-local` bootstrap. A selected
IP-literal resolver adds `dns-bootstrap`, with no detour or domain_resolver;
only domain-based `dns-direct` server addresses reference it. An IP-based
Direct DNS or a local/DHCP Direct DNS does not need this bootstrap.
The Remote DNS resolver remains dns-direct; server resolvers, FakeIP,
SRS rules, TUN and firewall/tethering are unchanged. Presets provide
Cloudflare, Quad9 and Google UDP, DoH and DoT; encrypted presets use literal
IP plus provider TLS server_name. Custom permits UDP/TCP/DoT/DoH, IPv4 and
IPv6, optional port and DoH path, optional TLS hostname. No insecure TLS
or automatic fallback to system DNS. With no TLS name, certificate
verification uses the IP. A configured IPv6 bootstrap requires IPv6
connectivity. User JSON overrides keep existing precedence. Raw full
config imports bypass managed settings. Actual reachability and TLS
verification depend on the network and chosen provider.

## DNS routing mode

The existing dnsMain preference is now labeled DNS Routing Mode.
Stored direct (Split DNS) and remote (Remote Preferred) values remain
compatible. Split now follows the effective default traffic outbound:
Proxy -> dns-remote, Bypass/direct -> dns-direct. Remote Preferred always
defaults to dns-remote. Both retain DNS Routing rule mappings (Bypass -> Direct,
Proxy (including an explicitly selected proxy profile) -> Remote, Block -> predefined NOERROR) when DNS Routing is enabled.
The shared Remote DNS transport still uses the main proxy/selector detour;
selecting a pinned traffic profile does not create a per-profile DNS transport.
Only accepted traffic rules with DNS-eligible conditions generate automatic DNS rules.
Explicit DNS targets retain precedence.
Direct Only (direct_only) does not generate dns-remote, remote server
bootstrap exceptions, or generated DNS rules referring to dns-remote.
Proxy domain rules resolve using dns-direct and its legacy strategy.
The DNS Routing switch still governs user-derived DNS rules; FakeIP,
forced bootstrap/server exceptions, and traffic routing remain independent.
FakeIP may still synthesize A/AAAA when separately enabled; Direct Only
means all ordinary managed DNS resolution is direct, not that FakeIP or
blocking is disabled. URL-test generation always uses Direct DNS.
Remote settings remain saved but hidden in Direct Only. Raw config imports
and custom JSON overrides retain precedence; user overrides explicitly
referencing dns-remote must be adapted before choosing Direct Only.
Managed Remote DNS requires a network transport (e.g. DoH) through the proxy.
Platform local/DHCP is rejected because it cannot reliably honor the detour.
Previously saved local/DHCP Remote settings must be changed before connecting
in Split or Remote Preferred. Direct Only ignores the saved Remote setting.
System DNS and Direct DNS still permit local resolution.

## Persistent DNS cache audit (not enabled)

Verified against original SagerNet/sing-box v1.14.3 and pinned extended
d9442d14b19ddd02605bf3ee893a171947038e19:
- option/experimental.go supports experimental.cache_file.enabled,
  path, cache_id, store_dns and separate store_fakeip. Managed ConfigBuilder
  does not currently enable a cache file; raw/custom configs may do so.
- dns/client.go Start initializes the in-memory LRU only if there is no
  persistent DNS store. storeCache/loadResponse use the disk store instead
  of LRU when active. dns.cache_capacity does not bound that disk store.
- DNS cache keys include the transport tag, client subnet and environment
  hash where available. A reused dns-direct/dns-remote tag alone does not
  identify the DNS provider or proxy configuration.
- Persistent responses retain their expiration timestamps and obey the
  optimistic stale window. FakeIP mappings are controlled independently by
  store_fakeip; do not enable it as a side effect of store_dns.
- experimental/cachefile/dns_cache.go uses asynchronous writes; queued
  responses are not guaranteed to survive an abrupt termination. The core
  cleans expired entries at startup and periodically (optimistic timeout / 2,
  otherwise one hour). Cleanup walks only the active cache_id namespace;
  repeated new IDs can retain inactive namespaces. Bolt file size need not
  shrink after deleting entries. There is no disk capacity setting analogous
  to the memory LRU.
- experimental/cachefile/cache.go opens a Bolt file with a lock; separate
  simultaneously running cores must not share a writable database.
  The upstream default creation mode is 0666 before umask/platform
  restrictions, so directory ownership/permissions matter.

Deployment constraints:
- Embedded Android core chdirs into app no_backup (libcore/nb4a.go).
  Use a dedicated private cache directory, not external storage.
- All four ROOT modes use RootDaemon and asteriskd's workingDirectory
  /data/adb/nekobox/run; root boot configurations can survive app restarts.
  Use an explicitly protected root-owned location, not the embedded
  database and not a generic relative cache.db.
- DNS cache contains queried names and answers. Disabling persistence must
  stop writes; an explicit clear operation must remove retained data only
  after the corresponding core has released the file. Do not unlink a live
  Bolt database. Keep user-supplied cache files untouched.
- Managed persistence needs stable isolation by effective resolver/outbound
  context, including routing profile and proxy selection. A selector can
  change its remote egress while the core stays alive; a static profile ID
  is insufficient. Scope churn needs bounded cleanup or a current-scope-only
  store with a verified shutdown/handoff. Avoid automatic persistence in
  selector/external-core cases until these are addressed.

First implementation should be opt-in, use a private current-scope store
with safe invalidation after verified shutdown, exclude URL tests and
exports, respect custom cache_file settings, and expose clear-cache
behavior. Explain the memory-vs-disk distinction in UI, preserve
Optimistic DNS Cache independently, and test restart/expiry, profile and
resolver switching, selector switching, embedded VPN and each ROOT mode
(including boot start and tethering). No runtime settings or native
lifecycle changes are introduced by this audit.

## Experimental embedded VPN implementation

Modern + ordinary VPN only, default memory. Runtime injection (not exports,
URL tests, temporary selector checks, ROOT, or raw/custom selected ConfigBean
profiles). Selector groups, external plugins and unrecognized outbound types
fall back to memory. Explicit experimental.cache_file is never modified or
cleared by managed startup. Disabling persistence clears the reserved file
on the next ordinary managed VPN start; it does not clear user cache files.
The storage choice remains saved when temporarily ineligible.

One private no_backup/nf-dns-cache-v1/cache.db (0600, directory 0700).
No per-profile file or cache_id accumulation. A SHA-256 scope identifies
the effective static DNS/route/egress config, selected proxy/routing profile
and clear generation; scope changes reset the database rather than reuse
answers. Scope metadata contains no raw configuration. Core lease + actual
DB flock checked before unlink; fallback to memory on unavailable lock or
preparation failure. Raw external process/core is not modified. A 32 MiB
startup threshold resets an oversized file after acquiring locks; not a
hard live size cap. No automatic FakeIP persistence. The existing memory
capacity remains a memory-only option. Optimistic TTL is unchanged.
Clear Saved DNS Cache attempts immediate deletion only when both locks
permit it; otherwise increments the clear generation and requests reload.
An unavailable file is retried at next eligible VPN startup. Active RAM
cache is not cleared by this action. Android build/device validation and
ROOT implementation (boot/handoff, native cache locks) remain outstanding.

## Experimental ROOT persistence

Separate ROOT storage preference (Memory by default). Applies to the
bundled core in Modern DNS for TUN, TPROXY, TUN2SOCKS and BPF2SOCKS with
static managed configurations; selector groups, external plugins,
external cores, ConfigBean and explicit cache_file are excluded.
Scope includes proxy/profile, effective DNS and static egress, ROOT mode,
bundled binary fingerprint and clear generation. A single root-private
/data/adb/nekobox/nf-dns-cache-v1/cache.db is independent of VPN storage.
After boot-monitor handoff and verified STOPPED/NO_STATE, the app invokes
the preparation asset with root-only directory/file checks, nonblocking
lease and bbolt-compatible DB flock, no-follow checks, 32 MiB startup
threshold and filesystem sync. Unavailable preparation keeps memory
cache. No live DB unlink. A missing socket with incomplete cleanup
evidence does not permit preparation. Explicit user cache_file options
are left untouched. ROOT clear/storage changes are applied at the next
verified interactive start, not by direct root deletion from the UI.
The existing verified boot publication and TUN templates carry the
same cache path, and Service Control uses that same static config; no
native supervisor/firewall/TC/tether script changes. Autonomous restarts
do not run the size preflight or consume new app preferences until a
verified interactive start. Native/device validation remains outstanding.

## DNS interception audit (five service modes)

Managed ConfigBuilder prepends sniff, protocol DNS hijack and port 53 hijack
before user traffic rules. Fixed a dependency: Protocol/Both must request
DNS-only sniffing when general Traffic Sniffing is disabled. Port/Off do
not enable additional sniffing. General sniffing retains default sniffers.
Confirmed the sniffer list is supported in option/rule_action.go in both
SagerNet/sing-box v1.14.3 and pinned extended d9442d14b19ddd02605bf3ee893a171947038e19.
URL tests and full raw configs are unaffected; custom JSON can override rules.

- Ordinary VPN: Android VpnService.Builder advertises plan.dns4 and routes
  it even with bypassLan. TetherVpn and TetherIpv6 install TCP and UDP 53
  DNAT to the session's virtual DNS address, independent of the hijack
  setting. LeakGuard drops forwarding and local INPUT port 53 until the
  owned tunnel route is ready. Turning hijack Off does not necessarily
  disable the core's intrinsic TUN DNS handling. Do not remove DNAT or
  change the address plan as part of the sniff fix. Current watchdog checks
  hooks/routes, not exact DNS rules inside the owned NAT chain; inspect
  that separately with tests for guard ordering and netd resets.
- ROOT TUN: core auto_route/auto_redirect and configured UID/interface
  scopes; strict_route=false, downstream local subnet route exclusions.
  DNS to local gateway/private resolver can remain outside core capture.
  No blanket local exclusion removal: this would risk DHCP and hotspot.
- ROOT TPROXY/TUN2SOCKS: asteriskd pinned v2.3.2
  a31fd6dfdbfb515b8c18cc91bc3637b523f0b255 has enable_local_dns branches
  in supervisor/supervisor_xtables.c that act before local bypass and
  some app policy handling; app explicitly leaves enableLocalDns=false.
  A public DNS server reached through captured traffic uses core rules,
  but local gateway/private destinations can bypass those rules.
  Do not turn on global enableLocalDns: early PREROUTING capture is not
  limited to selected downstreams; app selection must be preserved.
- ROOT BPF2SOCKS: helper-fed SOCKS traffic reaching sing-box can be hijacked;
  traffic excluded by native local/app/interface selection cannot.
  Audit exact TC/cgroup policies and IPv6 before changing native behavior.
- DNS Enhancement is a different asteriskd feature requiring a compatible
  Android resolver companion (network/dns.c, supervisor/supervisor_dns.c).
  App publishes dnsEnhancement=null; enabling it blindly is not a fix.

DNS hijack only affects traffic actually captured by the core. DoT (TCP
853), DoQ (UDP 853 or other ports) and DoH (HTTPS/QUIC) are encrypted;
the DNS sniffer does not decrypt them. Direct/Bootstrap resolver queries
outside the VPN are intentional, as are selected app exclusions. No
unconditional DNS leak protection or kill switch claim is warranted.
Future device matrix: phone and Wi-Fi/USB clients, gateway/private and
public DNS, UDP/TCP 53, IPv4/IPv6, all four hijack modes, per-app policy,
Private DNS, DNS over HTTPS, network switching, service-control/boot,
and tethering hot-refresh. Verify using packet capture at physical
uplink and core logs without logging user queries by default.
No changes to native firewall, tethering, Service Control or boot.

## Scoped tether DNS interception (stage 1)

Ordinary VPN's existing DNS DNAT is unchanged. Its watchdog now reads
the owned NAT chain and checks exactly one TCP and UDP port-53 redirect
per downstream, with the session DNS destination. A missing/altered rule
uses existing guarded reconciliation. No new chains, hooks or journal
formats.

Experimental opt-in ROOT TPROXY only, default off. Requires bundled
managed core, exact discovered downstreams, boot disabled and an
unqualified port-53 hijack at the head of the effective core route.
Patched native config accepts an optional nfTetherDnsHijack boolean
without breaking existing 11-field network objects. The native chain
builder inserts only selected-interface TCP/UDP 53 TPROXY rules before
local bypass, after IPsec exclusions, never OUTPUT. Ignores excluded
interfaces, preserves IPv6 enable policy and existing TCP6 socket
handling. Native hot refresh rebuilds the same owned chains, with no
additional hooks/cleanup. No global enableLocalDns or DNS Enhancement.
Boot prefix selectors, raw/custom overridden capture, external cores and
other ROOT modes are not enabled. TUN2SOCKS local routing, ROOT TUN
nftables and BPF2SOCKS TC/cgroup handling require separate work.
Native build/Android device testing outstanding; no leak-free claim.

## Scoped tether DNS interception (stage 2: partial HEV)

ROOT TUN2SOCKS gets its own opt-in preference, default off, independent
of TPROXY. Requires the same managed bundled core, exact downstreams,
boot off and effective unconditional port-53 hijack. No change to the
global enableLocalDns flag or native route effects. For IPv4 non-local
UNICAST only, the owned HEV PREROUTING chain marks UDP/TCP 53 and returns
before private-CIDR bypass, after the native IPsec and local-address
exclusions. This reuses existing routing table 168 and the existing
hot refresh/rollback machinery. The addrtype match is required; native
rule creation must succeed. IPv6 is deliberately unchanged.

This does not intercept the handset's own gateway DNS: Linux's priority-0
local routing table precedes asteriskd's mark rule at priority 14599.
Do not move the local routing rule or enable route_localnet globally.
A separate local DNS input path (with owned, downstream-only delivery,
listener isolation, IPv4/IPv6, lifecycle cleanup and boot/hot-refresh
verification) is still needed. Do not call this a full DNS leak fix.
NDK compilation and Android integration remain unverified.

## HEV gateway DNS: staged rule planner, not enabled

The existing mark-based IPv4 non-local interception is unchanged. The
local destination is delivered by Linux's priority-0 local table. An
extra transparent listener is not sufficient: sing-box TProxy UDP
writeback opens a socket at the original destination (port 53), which
can conflict with Android's existing DNS listener (original v1.14.3
protocol/redirect/tproxy.go). Prefer a distinct high-port direct inbound
with a first, inbound-specific hijack-dns action and reverse NAT. The
direct inbound supports both transports (protocol/direct/inbound.go,
option/direct.go). Do not globally change the local table or enable
route_localnet.

buildScript/experiments/hev-gateway-dns contains an isolated Kotlin
rule planner with 18 host checks. It does not execute commands or enter
the APK. Exact verified active downstream names only, never upstream,
ignored, reserved or wildcard names. For each enabled family it plans
LOCAL destination TCP/UDP 53 REDIRECT to a reserved high port, and
INPUT acceptance only for original-direction DNAT with original port
53 on those downstreams. Direct connections to the high port are
dropped. The caller must expand ignored selectors, verify link identity,
reserve the port and check real kernel support. The IPv6 rules are
candidates, not proven support; test link-local gateway and response
source/conntrack separately.

Required before activation:
1. Register distinct NAT and INPUT chain/hook identities in the native
   transaction plan and owned resource catalog, with exact cleanup and
   crash reconciliation. Do not reuse FakeIP ICMP resources.
2. Install and verify input isolation before opening the listener.
   Bind TCP/UDP to the selected port, validate exclusive ownership, and
   prepend a tag-specific hijack-dns rule. The listener must be ready
   before NAT hooks are published. Reject collisions/unsupported
   core configs and fail safely with no interception.
3. Extend hot-refresh transaction to NAT and filter groups, preserve
   guard order during cross-table commits, and verify every family.
   Keep input guard until redirects/owned conntrack are removed and
   listener stopped; retain cleanup obligations on failure. Handle
   established flows and reused interfaces by precise conntrack
   cleanup rather than flushing shared state. Verify Service Control,
   boot config publication and failure rollback before enabling.
4. Test IPv4/IPv6 UDP/TCP on a real Android device (SELinux, addrtype,
   REDIRECT, conntrack DNAT state, INPUT policy, reverse NAT, DHCP,
   local access, switching Wi-Fi/USB, shutdown, core crash).
   Host here has no CAP_NET_ADMIN, so no live netfilter validation.

Do not present the planner as runtime gateway interception. Existing
TUN2SOCKS behavior and experimental opt-in are unchanged.

## HEV non-local IPv6 DNS (opt-in extension)

The existing HEV IPv4 mark/return rule pair remains unchanged. When IPv6 is
already enabled, additional pairs match TCP/UDP 53 only on exact eligible
downstreams and destinations in 2000::/3 or fc00::/7, explicitly excluding
addrtype LOCAL (IPv6 UNICAST is not sufficient to exclude local addresses).
Existing local-address and IPsec exemptions stay first. No link-local,
multicast, gateway DNS, additional route, NAT hook, or OUTPUT rule is added.
The same owned MANGLE chains, dynamic refresh and cleanup path are used.
The existing opt-in, bundled-core, port-hijack and no-boot constraints remain.

Reviewed the supplied asteriskd a31fd6df source. Baseline and isolated
modified native rule builder compiled with host GCC; actual queued command
checks passed for IPv4, IPv6, disabled/empty, ignored and invalid selectors.
Full patched Android NDK build and on-device packet tests remain outstanding.
Service Control pause leaves the core alive, so a future gateway listener
requires a guard spanning core lifetime (not just traffic-rule lifetime).
The existing gateway config/planner remains unconnected.

## HEV gateway native transaction prototype

The supplied pinned asteriskd source was inspected. The service pause removes
traffic rules without stopping the core. Native operation lookup currently
uses only system->rules_runtime.plan, and the stock private-chain verifier
checks exact rule presence and count but not order. Do not attach a wildcard
DNS listener to that single traffic lifecycle.

buildScript/experiments/hev-gateway-dns/native_gateway_dns.c now builds
separate native transaction descriptors for INPUT guard and PREROUTING NAT,
using the unused native DNS IDs differentiated by table/family. The separate
staged ownership arrays are not yet registered in the production catalog.
The guard generates unconditional TCP/UDP high-port drops in both families
when inactive; only active eligible downstreams and original-direction DNAT
from port 53 receive exceptions. NAT is generated only when active and for
enabled address families; LOCAL and limit-iface-in constrain redirects to the
incoming interface. The native queue API is used, never shell strings or live
commits. An additional exact-order verifier rejects reordered, duplicate or
missing rules in a normalized native listing. Actual kernel save formatting,
IPv6 REDIRECT/link-local handling, reverse NAT, and hook priority still need
Android verification.

Host test, from extracted pinned source root (EXPERIMENT points at the C file):

    gcc -D_GNU_SOURCE -DNF_GATEWAY_HOST_TEST -std=c17 -O0 -I. "$EXPERIMENT" $(find . -name '*.c' ! -name asteriskd.c) -ldl -lz -o /tmp/nf-gateway-test
    /tmp/nf-gateway-test

49 assertions passed with the supplied native sources and the non-local IPv6
helper patch; standalone experiment also compiled with -Wall -Wextra -Werror.
No CAP_NET_ADMIN or iptables executable was available to test live rules.

Before runtime activation, register the independent runtimes and catalog;
verify INPUT hook precedence, guard readiness before spawn, listener ownership,
redirect publication only after readiness, closed guard during service pause,
precise conntrack cleanup and retained obligations after failure. The boot
monitor must resolve exact downstreams before enabling NAT. Do not treat the
prototype as a working gateway DNS redirect. No APK build inputs changed.

## HEV gateway lifecycle coordinator (staged)

The existing upstream lifecycle pause retains core and, for HEV, the helper.
Full stop returns early if quiescing or removal cannot be verified, before
stopping the core. A gateway listener must not rely solely on that traffic
lifetime. The isolated gateway_lifecycle.c coordinates two independent
rule lifetimes via a synchronous, verified, idempotent backend contract:

- Prepare: reserve exclusive ownership, install and verify closed INPUT
  guard for both families, start the owned core, verify listener readiness
  and guard again. No NAT or open guard during startup or waiting.
- Resume: verify the exact downstream snapshot, open only the guarded DNAT
  exceptions, publish NAT, verify NAT and INPUT and recheck link identities.
- Pause: close INPUT first, withdraw NAT, drain only the old snapshot's
  owned conntrack tuples. Keep core and closed guard alive.
- Refresh: pause and drain the old immutable snapshot before using the new
  one. A reused interface name is not proof of unchanged ifindex/address.
- Failure/stop: attempt to stop owned core even if NAT withdrawal or
  conntrack cleanup fails; preserve the guard, old snapshot and outstanding
  obligations until verified cleanup succeeds. Never release the port
  ownership while rules or flows remain. Failed verification triggers stop.

The epoch token refers to an immutable backend snapshot; the controller does
not itself resolve interfaces or implement conntrack. All callbacks remain
unwired. The production backend must implement ownership, exact link and
listener checks, cross-table commits, precise conntrack deletion, and durable
crash recovery. It must use existing core process identities, not spawn a
second core. A stopped coordinator after an error is not a successful
resume or refresh; callers must propagate the failure to the native lifecycle.

Reproduce the host fault-injection test:

    cc -std=c17 -Wall -Wextra -Werror -DNF_LIFECYCLE_TEST buildScript/experiments/hev-gateway-dns/gateway_lifecycle.c -o /tmp/nf-lifecycle
    /tmp/nf-lifecycle

Actual host output: PASS 69 checks (47 fault positions). The backend is a
simulation, including partial installs and persistent NAT, conntrack and
core-stop failures; this is not live firewall validation. The staged file
also compiles without the test macro with -Wall -Wextra -Werror.
No APK build inputs, app settings, existing MANGLE refresh or other root
modes changed in this stage.

## Native gateway firewall adapter linked at build time

gateway_backend.c now connects the coordinator's firewall callbacks to the
actual supervisor xtables snapshot, queue, batch flush and removal APIs.
The INPUT and NAT slots keep independent ownership and expected listings,
including pending versions after a partial cross-family commit. A new slot
must be absent; existing entries must match exactly. Verification requires
an exact ordered chain and a unique hook at position one. Removal verifies
known rules before enqueueing exact hook deletion and chain cleanup, then
checks absence. Unknown state is retained as a cleanup obligation rather
than flushing foreign rules. This is an in-memory adapter, not durable
crash recovery. It cannot make a read/commit atomic across other writers.
The lifecycle retry can remove the guard after core, NAT and flows are gone
even if a previous attempt to close the guard failed.

The native build now compiles gateway_backend.c (which includes the staged
planner and coordinator as a single translation unit). No supervisor call
site or core config enables it yet; LTO may eliminate the unused code.
The non-firewall operations are explicitly delegated to a mandatory callback,
not stubbed as successful. Exclusive listener/port ownership, immutable link
snapshot checking, precise conntrack cleanup, and durable crash recovery
must be implemented before activation. Then integrate Service Control and
boot resolution with the real supervisor. Existing mode rules stay unchanged.

Host validation against the supplied pinned sources with the non-local IPv6
patch: GCC C17 -Wall -Wextra -Werror for the adapter, full host GCC and
Clang links with -D_GNU_SOURCE, 13 adapter listing/ownership tests and 73
coordinator assertions (47 fault positions). The host tests use real native
parsers and queued command generation, but synthetic listings. No live
iptables, Android NDK build, or device packet test was performed. Kernel
normalization of listing syntax and competing netd changes remain unverified.

## Strict HEV DNS listener observation

The pinned upstream readiness implementation in process/process.c
(process_listener_file_matches, system_context_listener_ready) searches a
TCP port marker and explicitly does not verify socket ownership. The new
gateway_socket.c is separate from that path and is linked by the native
build. It re-reads the existing verified core identity (PID, process group,
start-time ticks, executable device/inode and core spec/argv), reads all
four /proc/<pid>/net TCP/UDP tables, requires wildcard listening addresses,
and matches every relevant listener inode against /proc/<pid>/fd.
It takes two socket observations and rejects changes or unreadable tables.
TCP accepted connections and TIME_WAIT are not mistaken for listeners.
It returns observed transport/family bits, NOT a boolean readiness claim.

Host validation: PASS 27 socket checks, including actual TCP/UDP IPv4
sockets, IPv6-only socket, loopback rejection, changed inode and missing
transport, and a live foreign UDP socket owned by a different process.
The new translation unit compiles with GCC C17 -Wall -Wextra -Werror;
full host supervisor link with gateway_backend.c and gateway_socket.c
succeeded against the supplied pinned source with the prior IPv6 patch.
The test checks table/FD ownership primitives and invalid identity rejection,
not full readiness of a real sing-box child. Android SELinux/procfs access,
full NDK build, listener readiness and live DNS are not verified.

Do not infer IPv4 coverage from an IPv6 wildcard socket: dual-stack needs
an explicit IPV6_V6ONLY observation or separate listeners. This is not
atomic port reservation, nor proof that another process cannot hold a
duplicate socket FD. Recheck immediately before NAT publication and during
reconciliation; never activate on missing ownership evidence. Existing
readiness of other modes is unchanged.

Conntrack deletion remains deliberately disabled. Port 15353 alone, a
destination port of 53, DNAT status, or a matching gateway subnet does not
establish flow provenance. A production cleanup backend needs a collision-
checked session ownership mechanism plus immutable old tuples (including
family, protocol, both directions and zone), kernel identity checks and
verified deletion. Do not choose a CONNMARK bit without auditing netd,
vendor firewall and other VPN marks; never flush shared conntrack.
No new runtime activation or settings change.

## Exact conntrack request builder (not activated)

gateway_conntrack.c constructs an individual CTNETLINK DELETE request only
after matching an old owned inventory entry and a fresh GET observation:
both tuple directions, TCP/UDP, address family, zone, kernel ID, session
mark, DNAT status, original DNS port and redirected listener port. It
rejects the existing ASTERISKD_DNS_MARK_MASK bits, missing ownership
evidence, SNAT, dying entries and mismatched identities. No default
CONNMARK allocation is made. Test mark/zone values are synthetic only.

Android common kernel ctnetlink_del_conntrack verifies the supplied tuple,
zone and CTA_ID; a tuple-less DELETE can flush the table. See
https://android.googlesource.com/kernel/common/+/2d76dea417beb11b47beb4933a41f184bec6966a/net/netfilter/nf_conntrack_netlink.c
The builder always supplies the complete original tuple, zone and ID,
with REQUEST|ACK and without dump/flush flags. It does not send messages.
Kernel ID checks are not a guarantee of atomic mark/provenance matching.
A real backend must prove mark exclusivity, serialize trusted writers,
obtain validated complete dumps and fresh GETs, handle omitted default
zone explicitly in the parser, validate ACKs and recheck absence. An
ambiguous entry must retain cleanup debt; never issue a bulk deletion.

Host validation: PASS 42 conntrack request checks, including IPv4/UDP,
IPv6/TCP, rejected changed identity, foreign mark, zone, NAT status and
tuple differences, plus request attribute/header checks. Standalone
C17 -Wall -Wextra -Werror compile and full GCC host link with prior
gateway modules succeeded. No netfilter operations were executed; the
host lacks CAP_NET_ADMIN. Android NDK and device tests remain pending.
The build links this module but runtime gateway capture remains disabled.

## Durable gateway firewall write-ahead journal

gateway_journal.c stores a separate bounded, versioned record with generation,
boot/session identifiers, port, downstream epoch, cleanup debt and a
payload. It uses a trusted private directory descriptor, a cooperating
exclusive flock, no-follow opens, regular single-link 0600 files, CRC32
(integrity, not authentication), file fsync, atomic rename and directory
fsync. A damaged or unknown record blocks replacement; a stale temporary
file is not interpreted as a committed record. A failed save after rename
requires reload rather than assuming the previous generation is current.

gateway_backend.c now includes the journal and serializes exact old and
pending IPv4/IPv6 guard and NAT rule images before any batch flush for
creation, refresh or removal. A missing journal or failed checkpoint
prevents firewall mutation. Firewall checkpoints preserve cleanup debts
and never assert completion for core/conntrack. The session owner must
supply the lock and verified identities. No startup call site has been
enabled; decoding the firewall payload, reconciling actual owned resources
and implementing durable process/link/conntrack obligations remain required.
The ordinary upstream state format and other root modes are unchanged.

Host validation against the supplied pinned source with prior IPv6 patch:
PASS 34 journal checks (real filesystem, independent process exits with an
uncommitted temp, corrupted record, generation conflict, lock contention,
foreign session, symlink and private-directory checks); PASS 26 backend
checks (including exact persistent pending rule image and failed checkpoint).
Both translation units compile with C17 -Wall -Wextra -Werror in the host
tests; full GCC host link with previous gateway modules succeeded. No live
firewall mutation or Android NDK/device validation was performed. File
system durability across actual power loss has not been tested.

## Same-boot gateway firewall recovery reader

gateway_recovery.c decodes NFFW01 checkpoints, reconstructs only the four
fixed gateway chain/hook identities independent of today's configuration,
validates every saved image against the narrow generated rule grammar and
rejects wrong boot IDs, unknown flags, mismatched family/port, malformed
lengths and trailing data. Saved commands are evidence only, never replayed.
The recovery preflight compares current chain contents with old/pending
images and rejects additional foreign references. The existing backend
checks ownership again during deletion and verifies absence.

The recovery cleanup API requires actual non-firewall callbacks proving
the old listener stopped and old flows drained; NAT removal precedes flow
drain and INPUT removal. It does not clear the journal or assert that
process/conntrack/port recovery completed. No call site is activated.
A different boot must be reconciled separately; current recovery refuses
it. A foreign or ambiguous resource blocks removal rather than guessing.
Preflight and commit are not atomic against external firewall writers.

Host validation: PASS 32 recovery checks using real filesystem records,
native generated rule images and synthetic listings, including different
current settings, mismatched boot, invalid flags with valid CRC, foreign
references and changed rules. C17 -Wall -Wextra -Werror compile and full
GCC host link with previous gateway modules succeeded. The native build
now compiles gateway_recovery.c including gateway_backend.c once.
No live iptables operations, Android NDK build or device tests performed.
Still required: durable process/link/conntrack evidence, actual recovery
callbacks, new-boot handling and supervisor/Service Control call sites.

## Supervisor startup admission fence

The gateway recovery module now exports nf_gateway_admission_check.
build_asteriskd.sh patches supervisor/supervisor.c to call it for BOX
ownership after the global control listener is acquired and state store
opened, but before system_reset_telemetry_state overwrites old evidence.
This is a real production supervisor call site, shared by start, monitor
and boot. It does not execute firewall commands or enable a DNS listener.

Normal admission with no journal and no temporary record takes a read-only
fast path. If a journal exists, acquire its independent directory lock,
validate the record, and allow admission only for a clean record with no
debts, epoch or payload and no temporary file. A malformed, unreadable,
locked, dirty or ambiguous record fails admission without deleting files.
This intentionally also blocks switching to a different BOX ROOT mode
while old gateway DNS cleanup is unresolved. It changes no other mode's
ordinary traffic rules. No runtime journal producer is activated yet.
The lock is not held across a successful admission; future runtime
activation must establish a session-long lock under the control listener.

Host validation: PASS 27 admission checks and PASS 32 existing recovery
checks. Admission tests use real filesystem files, symlink, outstanding
debt, lock contention, clean record, interrupted temp and corrupt record.
The modified recovery translation unit compiled with GCC C17 -Wall
-Wextra -Werror. A full host supervisor binary with the admission call
and previous IPv6 patch linked successfully against the pinned source.
This was not the complete downstream Android build, and no live firewall
or Service Control/boot/device integration test was run.

Automatic cleanup is still NOT wired: the fence blocks unresolved state
rather than calling the recovery API with unproven listener and conntrack
callbacks. Before activating the gateway path, implement durable process
and flow evidence, real cleanup, re-admission and the Service Control
lifecycle hooks. Do not interpret this check as completed DNS hijacking.

## Reconcile previous-boot gateway journal during actual startup

Startup now attempts automatic reconciliation of a dirty gateway journal
before telemetry reset, using a temporary native action reactor only when
the ordinary admission check fails. The control listener remains held.
The kernel boot UUID is read from procfs and parsed strictly. A valid
journal from a different kernel boot is decoded under its exclusive lock;
old processes and in-memory conntrack cannot survive a kernel reboot.
All IPv4/IPv6 filter, NAT and mangle listings must be readable and none
may refer to any of the four gateway chain names. Only then atomically
commit a new clean journal generation and re-run admission. No firewall
rule or conntrack entry is deleted by this path. Missing/malformed
listings, same-boot debt, foreign references, corrupt journals, temp
records, lock failures and interrupted startup remain fail-closed.
The old boot/session identifiers are retained for the clean CAS record.
A fresh session can replace that clean record later.

Host validation: PASS 31 new reboot recovery checks (actual boot ID,
filesystem journal, synthetic firewall listings and injected absence
callback), PASS 27 admission checks and PASS 32 same-boot reader checks.
The changed recovery unit compiled with C17 -Wall -Wextra -Werror; the
modified supervisor linked against the pinned host source and previous
gateway modules. The complete downstream Android NDK build, real
iptables inspection and on-device reboot tests have not been performed.
Same-boot automatic cleanup still requires real old process/flow
identity and deletion callbacks. Gateway inbound remains disabled.

## Same-boot recovery before gateway core spawn

A certified pre-core checkpoint (NFFW01 byte 7 = 1) is now emitted only
after the gateway reservation callback succeeds for a clean new session.
The future supervisor integration must invoke that reservation before any
gateway listener/core spawn; no alternate spawn path may bypass this
contract. Before invoking NF_START_CORE, the adapter clears certification
and durably records core cleanup debt. Guard opening and NAT publication
are rejected while pre-core or without core debt. A failure to checkpoint
prevents the spawn callback. Older uncertified checkpoints do not qualify
for same-boot recovery.

The existing production startup reconciliation now also attempts same-boot
recovery of certified closed-guard-only records, with no epoch, NAT or
core/flow debt. It reconstructs and verifies the old guard, removes only
known rules through the existing native backend, checks absence of all
four chain names, then commits a clean generation. Ambiguous records,
active-session debt and failed cleanup retain the startup fence. No
conntrack deletion or old process termination is attempted.

Host checks using supplied pinned source: PASS 28 pre-core tests, PASS 31
reboot, PASS 32 recovery, PASS 27 admission, PASS 26 backend. The pre-core
tests exercise real journal files and simulated guard removal/spawn
callbacks. The source also compiles with GCC C17 -Wall -Wextra -Werror and
links with the host supervisor including its previously patched admission
call. The committed source blob hashes match the tested local files.
Full downstream Android NDK build and live firewall tests remain undone.
The gateway runtime producer is still not enabled; this recovery path
does not constitute active gateway hijacking or recovery of running
sessions. Next work must implement actual durable child/flow provenance,
or choose an alternative design that avoids the shared conntrack problem,
then wire runtime call sites and validate on Android.

## Same-boot recovery after verified core exit, before redirect publication

The NFFW01 payload now optionally contains an explicit, fixed-width
32-byte core identity extension (flag byte 7 = 2). It records PID, process
group, start ticks, executable device and inode. NF_CORE_READY first calls
the real lifecycle backend, then revalidates the upstream supervisor's
recorded child against its actual process identity and argv specification.
It commits the evidence before permitting guard opening or NAT install.
A failed checkpoint is not treated as successful readiness. A crash before
identity publication still has ambiguous spawn debt and is fenced.

The existing startup reconciliation can now recover a same-boot journal
with verified core identity and only closed INPUT guard/core debt, before
any NAT/conntrack debt or downstream epoch was acquired. The recorded PID
and whole process group must be absent (signal 0 returns ESRCH) and the
TCP/UDP listener port must be absent in two procfs observations. Checks
are repeated after guard removal. It does not signal a live or reused
PID, delete conntrack entries, or remove a guard based on an incomplete
process identity. A live core, occupied port, failed inspection, open
guard image or NAT/flow debt blocks this recovery path. The port check is
not an atomic reservation or a proof against concurrent external writers.
Old journal formats remain readable but do not authorize post-core cleanup.

Local host validation against the pinned source with the previously
applied admission/IPv6 changes: 32 post-core recovery, 28 pre-core, 31
reboot, 32 recovery reader, 27 admission, 26 backend and 29 socket
assertions (205 total). The post-core test creates an actual independent
session child (/bin/sleep as a test double, not sing-box), reads its
identity, persists it, confirms recovery refusal while alive and while
the port is occupied, then tests recovery after exit with a simulated
firewall removal callback. The changed C units compile with C17 -Wall
-Wextra -Werror; full host link succeeded. Committed source hashes match
the tested sources. Live Android iptables, actual sing-box readiness,
full downstream Android NDK build and conntrack are not validated.

This is not recovery of an active redirect session. A durable identity
alone cannot prove provenance or absence of redirected conntrack flows.
Before enabling gateway capture, resolve flow ownership and drain,
wire real lifecycle callbacks and verify the resulting build and behavior
on Android. Do not advertise full same-boot recovery yet.

## Read-only CTNETLINK GET

gateway_netlink.c includes the existing exact delete request builder once
and adds a real read-only NETLINK_NETFILTER transport for a single
CT_GET with original TCP/UDP tuple and zone. A fresh unicast socket,
bounded poll and receive, kernel sender address, local port, sequence,
message type and framing checks are required. Both tuples and kernel ID,
status, mark and zone are decoded. Missing default zone is interpreted as
zero; direction-specific zones are rejected. Duplicate known attributes,
truncated messages and a mismatched tuple/family/zone fail. Only a matching
kernel ENOENT error means absent; any other failure is not absence.
The native build now compiles gateway_netlink.c instead of gateway_conntrack.c.

Host tests: PASS 32 netlink checks (synthetic IPv4/UDP and IPv6/TCP
responses and malformed/error response cases), PASS 42 existing conntrack
request checks. Standalone C17 -Wall -Wextra -Werror compile succeeded.
Host supervisor link succeeded using the locally patched pinned sources
and previously tested recovery/socket modules. The committed netlink blob
matches the tested file. A real read-only GET returned -1 on the host,
which lacks CAP_NET_ADMIN; no successful live conntrack observation was
established. No DELETE was sent. Full Android NDK build remains untested.

This transport is not a full conntrack inventory or proof of flow ownership.
No live delete API, mark reservation, dump completeness guarantee or runtime
call site is enabled. A complete verified inventory and exclusive session
ownership are still necessary before deleting entries. Gateway DNS remains
disabled. Avoid introducing a global conntrack flush as a workaround.

## Consolidated recovery: no speculative conntrack deletion

Instead of allocating another conntrack mark or deleting entries by port,
the native Netlink code now provides a bounded read-only multipart CT_GET
dump for IPv4 and IPv6. A possible TCP/UDP reply source-port match retains
the cleanup obligation regardless of mark or zone. The parser requires
uninterrupted NLMSG_DONE, rejects malformed/foreign/truncated messages and
does not consider errors absence. Each family scan is bounded by two
seconds and 16 MiB. These are observations, not an atomic snapshot.

The existing startup reconciliation now tries active-session recovery for
a journal with verified core identity and full cleanup debt. Only if the
old PID/group and port are absent and the old chains match does it close
the INPUT guard, withdraw owned NAT, verify NAT absence across tables,
observe conntrack drain twice, recheck listener absence and remove the
owned guard. It commits a clean journal only after resource absence.
If the port remains referenced or netlink fails, startup retains debt.
Closing an already-owned guard no longer requires the current app's mode
or downstream settings. There is no live DELETE or mark allocation.

This conservative fallback is not a bounded-time stop/refresh solution:
entries may persist for a long time or be refreshed, and uncertain or
partially removed guards can still require recovery by reboot. Concurrent
firewall writers and in-flight flows have not been validated on Android.
Do not activate the listener solely on the basis of this fallback.

Executed on the local Linux host with the pinned upstream source plus
local prior admission/IPv6 edits: PASS 42 netlink assertions, PASS 20 active
recovery assertions, and PASS 32 post-core, 28 pre-core, 31 reboot, 32
recovery, 27 admission, 26 backend, 49 native planner assertions. The
active recovery test uses simulated cleanup, not real firewall calls.
GCC linked the native supervisor with the updated modules. All three
modified source blobs matched the locally tested content. Real GET/DUMP
both returned -1; no successful live conntrack inspection was established.
No NDK/APK build or live Android firewall test was run. Gateway inbound
and the normal runtime lifecycle are still not wired. Next priority:
production runtime integration and actual Android build/device validation,
not further isolated modules.

## Conntrack ownership inventory (return to targeted deletion approach)

The existing gateway_netlink.c dump transport now has an optional scan
context. nf_gateway_ct_mask_available checks candidate mask occupancy
across both families, all protocols and the private listener port. It
rejects the upstream reserved ASTERISKD_DNS_MARK_MASK (0x61000000).
Zero masked bits at scan time do not imply exclusive future ownership.
nf_gateway_ct_inventory requires an independently verified exclusive
owner, prior NAT withdrawal and retained guard. It selects only matching
TCP/UDP DNS DNAT records with the expected mark, port, zone, original
and reply tuples, status and ID, rejects partial-mask/port collisions
and duplicate original tuples, and exposes no partial list on failed
or interrupted dump. No mark is allocated and no delete is sent.
Before runtime use, audit device connmark writers (including netd/vendor
and other VPNs), establish an actual lifetime ownership contract and
persist the session identity. A fresh GET is still required before
every DELETE. Do not set verified_exclusive based on a successful dump.

Executed host tests: PASS 64 netlink checks (22 added), PASS 42 original
conntrack request checks. GCC C17 -Wall -Wextra -Werror standalone
compile succeeded; full host link with local pinned admission/IPv6
source and other gateway modules succeeded. The committed netlink blob
matches the tested local file. Real GET/DUMP returned -1 in the host
without CAP_NET_ADMIN. No Android NDK build, device mark audit, real
conntrack deletion or gateway listener activation was performed.

## Marked NAT and INPUT generator (not active)

AOSP netd documents low 20 bits (0x000fffff) and strict flags
0x01000000/0x02000000; the pinned asteriskd reserves 0x61000000.
See https://android.googlesource.com/platform/system/netd/+/4875b7de3f4adf63a4f93364305fbc9d87a3b539%5E2..4875b7de3f4adf63a4f93364305fbc9d87a3b539/
and current Controllers.cpp. Vendor kernels, modules and other mark
writers may use additional bits. Older netd implementations may clear
more bits when saving packet marks. No range is guaranteed free.

The marked generator in native_gateway_dns.c restricts trial masks to
0x00f00000, checks nonzero value/mask and subset, requires an independent
exclusive-owner assertion, emits a masked CONNMARK --set-xmark for matching
local DNS only when the mask is clear, then a REDIRECT requiring the exact
mark, and a matching INPUT exception with the existing original-direction
DNAT checks. The closed guard remains unconditional DROP. The masked SET
preserves other bits in the single-operation formula, not a guarantee
against concurrent read-modify-write races. Test masks are not device
allocations. The previous unmarked caller and WAL grammar are unchanged.
Do not call marked generation in production until a device audit, actual
lifetime ownership, kernel target compatibility, persistence of mark/mask
and recovery grammar are complete.

Actual host tests: PASS 76 native generator checks (27 added), PASS 26
backend, PASS 32 recovery, PASS 20 active recovery. The planner compiled
with GCC C17 -Wall -Wextra -Werror and the full host link succeeded with
the locally patched pinned source. The committed source blob matches
the tested file (d2b1db7bdbd4936b43dc092267e55c6cf24bb16d).
No real iptables, Android NDK or device mask audit was performed.
Next: audit actual device CONNMARK writers and kernel support, persist
the chosen mask, then wire marked rules and targeted DELETE. Gateway
capture remains disabled.

## Marked gateway firewall backend and persistent session identity

The native backend can now bind a validated caller-supplied mark/mask
before resource reservation, only for a clean new session and with an
independent exclusive-ownership assertion. Once bound, the mark cannot
be replaced by another bind. Active NAT and INPUT generation use the
marked planner for both the pending image and the actual queued rules.
A closed guard needs no authorization to write new marks. A checkpoint
is required before the firewall batch flush as before.

NFFW01 flag byte 7 bit 2 indicates an eight-byte big-endian extension
(mark and mask) before the slot records. Unmarked records retain the
old layout. The reader validates the candidate mask and exact marked
grammar, including the paired CONNMARK/REDIRECT lines in NAT and the
corresponding INPUT match. It rejects a mismatch between saved mark
metadata and rule images. Recovered metadata explicitly does NOT restore
live mark authorization; it allows conservative recovery/closing only.
Older readers will refuse the new optional extension rather than
misinterpret it. The existing no-delete drain remains unchanged.

Host validation with the pinned locally patched asteriskd source:
32 marked-WAL tests and 196 regression checks (26 backend, 32 recovery,
27 admission, 31 reboot, 28 pre-core, 32 post-core, 20 active recovery).
C17 -Wall -Wextra -Werror compile and complete host link succeeded.
Both committed C source hashes match the locally tested sources:
bdd3e0e01070bf4c261c60aabdf8a058bc8965b2 and
76c14e85a67ed34eb1d1800bda25911f1d8b6336.
Tests exercise real local journal files and queued rule generation,
not live Android firewall mutation. The mask in tests is synthetic.
No device ownership audit, CTNETLINK DELETE, full NDK/APK build or
gateway listener activation has occurred. The bind API is not called
from the production supervisor lifecycle; do not grant exclusivity
based on mask occupancy alone. Next work is actual ownership validation
and the exact delete transport, with a device audit before live use.

## Exact DELETE transport with fresh checks (not activated)

The existing gateway_netlink.c now includes a per-entry DELETE transport.
It requires independent verified ownership and a mandatory live recheck
callback under the session lock. It issues GET for the old original tuple
and zone, validates the fresh record with the existing exact request
builder (ID, mark, both directions, DNAT status), rechecks ownership and
withdrawn NAT/closed guard, then sends a single bounded unicast DELETE.
The kernel sender, port, sequence, echoed header and ACK body are checked.
Both a success ACK and ENOENT require a fresh GET confirming absence and
a final ownership recheck. No blind retry, no deletion of replacement
records, no tuple-less request or global flush. Ambiguous failures retain
cleanup debt. Kernel tuple/ID comparison does not atomically verify the
mark; the exclusive-writer contract remains mandatory.

Executed locally against the supplied pinned source with existing local
supervisor patches: PASS 22 simulated DELETE transport tests, PASS 64
Netlink tests, PASS 42 exact request builder tests (128 total).
GCC C17 -Wall -Wextra -Werror transport compile and full host supervisor
link succeeded. The committed transport blob d8660899c81da861913658a1d5526eb77eb986c9
matches the tested file. Live read-only GET/DUMP returned -1, no successful
real conntrack read was established and no actual DELETE was sent.
No full NDK/APK build or device testing was performed.

The production supervisor does not call this API. The next practical
blocker is a device-specific audit of mark writers and support for the
proposed rules, followed by the actual exclusive ownership mechanism.
A read-only iptables/ip6tables snapshot helps identify conflicts but
cannot prove exclusivity against future rules, nftables, eBPF or vendor
writers. Do not automatically approve a mask based on the snapshot.

## Bounded marked drain connected to staged lifecycle

The existing Netlink transport now offers a complete-inventory drain pass,
limited to 32 deletes and stopping initiation of additional deletes after
two seconds in its deletion loop. This is not a hard whole-call deadline:
dumps, live verification and individual requests have their own costs.
It validates the entire initial inventory, checks each entry, and
requires a second complete empty inventory before success. A nonempty
result or any ambiguity retains debt. No table flush is performed.

The native backend now requires a separate live mark verification
callback before marked reservation, opening the guard or installing NAT.
NF_CONNTRACK_DRAIN for a marked session uses the native drain pass only
with a verified exact closed INPUT guard, no NAT references, and an
independently maintained ownership contract. The default zone is used;
other zones cause collisions rather than deletion. The existing unmarked
callback and conservative crash recovery remain unchanged. Restored WAL
metadata never authorizes live deletion.

Host tests against the locally patched pinned upstream source: 11 drain,
22 DELETE, 64 Netlink, 42 request-builder, 18 drain guard, 32 marked WAL,
26 backend, 32 recovery, 27 admission, 31 reboot, 28 pre-core, 32 post-core,
20 active recovery and 73 lifecycle assertions (458 total).
The three changed C blobs match locally tested files. Native C17
compilation with warnings-as-errors and x86-64 Linux supervisor link
succeeded. Live GET/DUMP were unsuccessful; DELETE was simulated.
No Android NDK build or real Android firewall mutation was performed.

The runtime supervisor still does not call the marked reservation
and ownership-verifier API. A device audit is now needed before that
choice: capture iptables-save, ip6tables-save, IPv4/IPv6 ip rules and
nft/bpftool net listings if available, with hotspot and target ROOT mode
running. Review for vendor/netd and other mark writers; a snapshot can
rule out observed conflicts but cannot guarantee future exclusive
ownership. Do not grant the callback based solely on a successful
snapshot or an empty conntrack dump. If a trustworthy contract cannot
be established, keep exact DELETE disabled and use the conservative
drain path instead. Gateway hijacking itself remains inactive.

## Device audit: active HEV on Android

A user-provided read-only firewall audit confirms the active HEV process,
sing-box, downstream and IPv4 eBPF matcher. The observed CONNMARK writers
save only mask 0x000fffff and use strict bits 0x01000000/0x02000000.
The route and bandwidth MARK operations are packet marks, not connmarks.
0x00800000 is an observed nonconflicting connmark candidate, not an
exclusive reservation. nft and bpftool were unavailable; vendor/eBPF
writers and future rule changes are not excluded. Do not authorize
targeted deletion from this snapshot alone.

A concrete compatibility blocker: the legacy ip6tables NAT query
returns "Table does not exist" on the audited device, while IPv6 filter
and mangle are readable. The existing IPv6 tether forwarding block is
present. IPv4 NAT is readable. The staged recovery function
nf_live_names_absence currently insists on readable listings for every
family/table, so this environment can reject cleanup of IPv4-only
sessions. Before activation, add a capability-aware IPv4-only path and
distinguish a kernel-confirmed unavailable NAT table from permission,
command or inspection failures. Do not suppress arbitrary IPv6 errors,
remove the IPv6 guard, or advertise IPv6 gateway capture on this device.
No device changes, live conntrack tests or mark authorization were
performed during this audit.

## Device compatibility: optional legacy IPv6 NAT

The staged gateway backend now checks NAT6 availability before reservation
when IPv6 is requested. A successful complete listing is accepted; only
the exact legacy ip6tables missing-table diagnostic with version-problem
exit code 3, empty stdout and no additional stderr is treated as absent.
Other command, permission, truncated-output, nft or unknown failures
block reservation. This is a report from the same legacy firewall
backend, not proof about unrelated nftables or eBPF resources.
The session plan omits IPv6 NAT when unavailable while keeping both
INPUT guards and never opening the IPv6 DNS-port guard in that case.
The core configuration and existing tether forwarding policy are not
changed. Recovery absence checks tolerate the same narrowly recognized
missing legacy NAT6 table only; every other table remains mandatory.
Recovery of a previously installed IPv6 plan still requires its
normal ownership checks.

Executed locally: 18 capability parser and command-result tests with
mocked command execution, compiled against the actual supplied pinned
asteriskd headers. No privileged command ran. Additional assertions for
the IPv4-only plan and closed IPv6 guard were added to NF_BACKEND_HOST_TEST
but not executed; the current downstream branch sources were not
available as a local checkout. Full native link, NDK and APK builds
for these commits remain unverified. The staged gateway path is not
enabled in production. Device mark ownership remains unconfirmed.

## Read-only connmark collision preflight

The staged marked reservation now checks complete iptables-save and
ip6tables-save outputs (including raw and any listed security table),
then the existing dual-family/all-zone conntrack occupancy scan, then
the independent mark verifier again. Unknown or overlapping results
reject marked reservation. The unmarked path is unaffected.
The parser checks CONNMARK reads and writes, including default masks,
save/restore and bitwise operations; save-mark can change bits in
both the ctmask and nfmask. Packet MARK is a different field.
Missing required tables, incomplete sections and unrecognized CONNMARK
operations fail closed. The scanner does not establish exclusivity:
it does not inspect arbitrary vendor/eBPF/nft writers or prevent future
rule changes. No ownership callback is automatically granted.
Production gateway activation and targeted deletion remain disabled.

Local standalone compile of the actual committed gateway_mark_audit.c
(blob de57f5b7f8d3b7589e437eabfa8f89c100e9422c), included with
pinned upstream headers and mocked command execution, passed with
GCC C17 -Wall -Wextra -Werror. 420 assertions passed, including bounds
checks while reading the user-supplied diagnostic and rule/parser tests.
The observed mask 0x00800000 did not overlap captured IPv4/IPv6
CONNMARK rules; 0x01000000 was detected as occupied in both families.
The uploaded diagnostics were not copied into the repository.
Seven backend assertions were added but not executed in this turn.
No complete checkout, full host link or NDK/APK build was available.
No live firewall/conntrack command was executed. The new wrapper and
reservation integration were reviewed but not compiled as a whole.

## Interrupted activation and final guard removal

Recovery now retains the validated last WAL operation. In addition to
the full active debt mask 31, a record with core evidence, epoch and
debt mask 7 is recoverable if there is no NAT plan and the saved
operation is GUARD_CLOSED, GUARD_OPEN or GUARD_REMOVE. This covers
a crash between publishing an epoch and installing NAT. The old
core/process group and listener must be absent; normal exact preflight,
guard closure, NAT withdrawal and read-only port drain are required.

A GUARD_REMOVE checkpoint can be retried even when the previous
attempt removed some or all INPUT chains. This special case requires
closed guard images and no NAT plan; it does not reopen or recreate
the guard. All live absence checks are repeated before removing any
remaining exact owned rules. Ambiguous or foreign state remains fenced.
Neither path authorizes targeted DELETE or adoption of a live orphan.

Local validation: copied the exact eligibility helper and its closed
image predicate into an isolated C17 mock-state harness. GCC with
-Wall -Wextra -Werror passed, and exhaustive enumeration of 114688
state combinations matched the expected eligibility. This is a
predicate test, not a kernel or full supervisor integration test.
Additional assertions were added to NF_ACTIVE_HOST_TEST, not executed
here. The container cannot resolve github.com to obtain the branch
checkout. Full branch host/NDK/APK builds and device execution remain
unverified. No changes to the production activation or other root modes.

## Initial integration with the real supervisor core lifecycle

The build patch now connects an opt-in gateway session to the existing
asteriskd core spawn, identity checkpoint, readiness, stop and release
callbacks. No second core process or separate service controller is
introduced. The internal native network field nfHevGatewayDnsPort is
optional, accepted only with nfTetherDnsHijack in TUN2SOCKS; the app
does not publish it yet. Existing 11/12-field configs remain accepted
and take the no-op path. This is deliberately a guard-only stage,
not a working DNS capture configuration.

When explicitly configured, the adapter checks the candidate port,
takes the existing private state directory lock, accepts only a clean
or absent WAL, generates a boot/session identity, installs closed
dual-family INPUT, and persists spawn intent before the upstream
core launch. The original process identity is recorded immediately
after upstream verification. Readiness checks the closed guard and
TCP/UDP socket ownership; IPv6 wildcard observation is not proof of
IPv4 reachability. Stop and release retain the lock and journal until
the old process and port are absent, conntrack is drained, exact owned
guard resources are removed and the clean WAL commit succeeds.
Runtime disposal alone never declares clean state.
No NAT publication or CONNMARK authorization is added by this step.

Validation in this turn: applied equivalent new core/config hooks to
a local copy of the supplied pinned asteriskd archive; supervisor.c
and core/config.c compiled with GCC C17 -Wall -Wextra -Werror.
This is a compilation of the two upstream translation units, not a
complete checkout/build of the patched branch or a link of the new
adapter. NF_RUNTIME_SESSION_HOST_TEST has been added for the disabled
path, WAL lock, generation, dirty record and temporary record; it has
not been run here. The entire build patch, adapter integration, NDK
and APK remain unverified. No real device commands were executed.

Next integration must publish NAT only after real socket and link
eligibility checks, quiesce it before upstream rule withdrawal,
and reconcile downstream changes in the existing supervisor. The
mark verifier remains mandatory for the marked deletion path; do not
enable it from a collision-free snapshot.

## Runtime rule boundary: native-only NAT experiment

The existing supervisor rule-install callback now calls the gateway
publisher after the upstream rules have passed verification. Quiesce
calls gateway withdrawal before removing upstream traffic hooks.
Ordinary app-generated configs still omit nfHevGatewayDnsPort and
both hooks are no-ops. The native-only test opt-in uses unmarked
REDIRECT plus read-only conntrack drain; it is not a replacement for
the proposed marked targeted-delete production path, which remains
disabled because the mark lease is not proven.

The test publisher probes NAT6 before creating the guard, requires
the closed guard and verified core identity, exact selected downstream
names that are UP and have an IPv4 address, stable ifindices around
publication, and explicit owned TCP/UDP listener observations in each
required family. IPv6 wildcard does not prove IPv4 readiness. Empty
downstreams keep the guard closed. The test does not yet independently
verify upstream/downstream role, address changes on an unchanged
ifindex, or dynamic reconciliation. It checks old conntrack port
absence before publishing; old mappings are never actively deleted.
Guard open precedes REDIRECT; guard close precedes NAT removal.
The final stop path can discharge historical NAT/flow debt only
after the core is gone, NAT is absent and read-only conntrack drain
succeeds. A busy or unreadable table can defer cleanup and prevent
resume; no claim of seamless service-control cycles is made.

Validation: the four new rule-hook substitutions were applied twice
to the local previously patched pinned upstream source (idempotent).
supervisor.c and supervisor_rules.c compiled with GCC C17
-Wall -Wextra -Werror. An isolated host harness with the exact
link-snapshot function and stubbed eligibility passed invalid port,
empty selection, loopback and nonexistent link cases. The new
NF_RUNTIME_SESSION_HOST_TEST assertions are committed but not run.
No full adapter link, NDK/APK build, privileged firewall operation or
Android test was performed. Dynamic tethering and a trustworthy
marked cleanup contract remain necessary before user activation.

## Dynamic downstream changes through the existing reactor

The native-only gateway experiment now participates in the existing
nf-tether-request / nf-tether-ack transaction. Before changing selectors,
it closes INPUT, removes its owned NAT and checks for the absence of
old conntrack mappings. New REDIRECT is published only after upstream
rules and hotspot TC reconciliation succeed; the request ifindices
are checked again before an applied ACK. A failed publication attempts
withdrawal and returns a lifecycle failure; rollback to the old
selectors also requires verified gateway republish. Disabled gateway
sessions take no-op hooks. The previous restrictions on hot refresh
(service control, boot selectors and system IPv6 guard) remain intact.

A live snapshot records exact selected names, ifindices and the
canonical set of IPv4/IPv6 interface addresses and netmasks, with a
bounded 32 addresses per interface. Publication compares snapshots
before/after rules, and ordinary reconcile verifies the published
snapshot, owned firewall and core listeners. Unexplained drift
withdraws the gateway and reports failure instead of adopting an
unclassified interface. Role classification is still supplied by
the existing Android downstream discovery. A busy or unreadable
conntrack table rejects hot refresh and can require the normal
stop/restart path; this is not seamless dynamic marked cleanup.
No targeted CTNETLINK DELETE is authorized in this runtime path.

Build patching now uses a fresh temporary git archive of the already
pinned asteriskd commit. This prevents later substitutions inside
the base patch from breaking reverse-apply detection on cached
checkouts, without modifying that checkout. The temporary export
is removed on exit. The full build script has not been executed.

Local validation this turn: extracted the new link snapshot helpers
into a C17 harness using the pinned supervisor headers and stubbed
eligibility; 26 checks passed, including a read-only observation
of a real host interface, name/ifindex/address/mask drift and
canonical ordering. A separate C17 harness containing the patched
hot refresh function with simulated effects passed 13 checks
(success, begin failure, publication failure, stale links, rollback
and disabled path). Both compiled with -Wall -Wextra -Werror.
The fresh archive and git apply mechanism was tested in a disposable
local Git repository. These are isolated tests, not a full branch
link or Android build. Additional runtime host assertions were
committed but the complete test unit was not executed. The native
opt-in still is not emitted by the Android app. Service Control,
boot integration and real marked ownership remain outstanding.

## Service Control pause/resume integration

The pinned upstream TUN2SOCKS service-control lifecycle already retains
the owned core and helper while pausing traffic. Its pause invokes
quiesce_traffic, which withdraws gateway NAT and closes INPUT; resume
invokes apply_rules. No second service-control engine is needed.
The gateway now preserves the last published exact downstream
snapshot (including an empty selection) over a service-control pause.
A new pre-apply hook runs on resume before installing upstream traffic
rules. It requires the same downstream identities, closed verified
guard, old NAT absent, old conntrack port mappings absent, verified
core identity and required owned socket families. Publication repeats
the identity check, and continues to compare the pre/post snapshots.
The snapshot is discarded with the session, not persisted as a mark
lease. Existing disabled sessions take the no-op path.

Current limitation: the Android hot downstream request path is still
disabled with Service Control enabled. Therefore a changed downstream
or busy/unreadable conntrack on resume fails closed through the
existing lifecycle error path; it is not automatically adopted and
seamless resume is not guaranteed. There is no active conntrack DELETE
or new mark authorization. The app still does not emit the native
opt-in field. Boot and application config integration are outstanding.

Validation in this turn: applied the two new service hook substitutions
to the previously patched local pinned upstream supervisor_rules.c;
GCC C17 -Wall -Wextra -Werror compilation passed. A separate C17
harness of the new resume preflight with mocked external effects and
the exact snapshot comparator passed 28 checks, covering no-op,
missing session, matching and changed interfaces, closed guard,
core, NAT, occupied and unreadable conntrack, required socket family
and empty snapshots. These are isolated checks, not a full linked
supervisor test or actual pause/resume on Android. New assertions
in NF_RUNTIME_SESSION_HOST_TEST were not executed in this turn.
Full NDK/APK and full patched-branch link remain unverified.

## Start on Boot: staged HEV exact-downstream template

The existing autonomous boot monitor is reused for a future explicit
nfHevGatewayDnsPort configuration. RootBoot.publish validates the HEV
base with an empty downstream array, native opt-in and Service Control
disabled. The daemon template must be structurally identical except
for the runtime core path and exact downstream placeholder. Only then
does publication append gateway 1 to the policy and copy the daemon
template before arming the boot marker. Normal boot configurations are
unchanged. RootDaemon does not emit this opt-in or template yet.

The monitor waits for two matching Android tether observations, renders
only validated names from the current snapshot (unique nonzero uint32
ifindices, no wildcard/internal names, at most 16 links), and uses the
existing shutdown/status/restart transaction under the handoff lock.
The HEV core JSON is unchanged; no ROOT TUN forwarding rules are
installed or removed by this branch. After shutdown, discovery must
still match the rendered snapshot, otherwise launch the known-empty
base and retain attempted software IPv6 guards until reclassification.
A failed native stop or unresolved WAL prevents replacement. The
monitor does not authorize conntrack deletion. A busy or unreadable
conntrack table can still block a restart; no seamless boot refresh
or recovery of a failed boot service is claimed. Combined Service
Control and gateway boot is intentionally not armed by this stage.

Validation: the exact new renderer was extracted into a local shell
harness, passed sh -n and 24 cases for empty/valid selections, invalid
names, duplicate interfaces/ifindices, bounds and missing/repeated
placeholders. Committed test_boot_template.py exercises the complete
monitor through --render-hev; that repository test, full monitor
syntax check, Kotlin compilation, full NDK/APK build and Android
boot/restart behavior have not been run in this turn. No live device
changes. Next: app-side config generation and a full integration
build, before user-facing activation.

## Application config integration (activation fenced)

HevGatewayDnsConfig is now part of the application source. RootDaemon
prepares the gateway direct inbound and its first inbound-specific
hijack-dns rule on a copy of the effective managed sing-box JSON.
Existing DNS servers, DNS rules, outbound routes and inbound definitions
remain unchanged. The paired native network field nfHevGatewayDnsPort
is emitted only when the transform succeeds, with exact downstreams
and nfTetherDnsHijack enabled. Known app/helper ports and inbound
listen ports are checked; the native adapter must still check real
socket ownership and firewall readiness. Boot publication prepares
the empty downstream base and exact daemon template from the same
paired configuration, rather than copying live interface identities.

ENABLE_RUNTIME is deliberately false. The first prospective test
path is restricted to managed bundled IPv4 TUN2SOCKS, reliable Android
downstream discovery and no combined boot+service-control session.
Existing nonlocal DNS interception remains unchanged, as do other
root modes. This does not authorize marked conntrack deletion. No UI
setting has been added, and the new wildcard listener is not enabled
by existing preferences.

Validation: the exact application transformer (Git blob
18629f139c69df5f59af6f20e341b413d2e89341) was compiled with local
kotlinc using the Gson classes bundled in the local Kotlin compiler
JAR. The standalone checks plus the disabled gate assertion passed
21/21. The test now targets the application transformer instead of a
duplicate experimental implementation. RootDaemon, RootBoot, full
native link, Android Gradle/NDK build and real core/device tests
remain unverified. The next step is a full build and correction of
integration errors, not further feature expansion.

## HEV compatibility: eliminate xt_addrtype from newly installed DNS rules

Device log on Android 16 / WildKernel 6.6.119 showed startup apply_rules
failure with the hotspot wlan2 active and the xt_addrtype revision
unavailable. With Hijack Tethering disabled, ROOT TUN2SOCKS worked.

The existing HEV nonlocal DNS path now uses the upstream dynamically
reconciled local-bypass interval before its interface-scoped TCP/UDP 53
rules. For HEV DNS enabled sessions the local address builder also
retains addresses on otherwise excluded interfaces and IPv4 network/
directed broadcast addresses collected from broadcast-capable links.
That expands the existing general local-bypass set for those sessions,
not just DNS matches. Static IPv4 special ranges are returned before
the DNS mark; IPv6 remains limited to global/ULA prefixes. This is a
conservative address-based substitute, not a full equivalent of every
kernel FIB address type. The temporary Kotlin capability gate was removed.
Other ROOT modes and disabled HEV DNS sessions retain their old behavior.

The gated gateway planner now matches exact /32 and /128 destinations
assigned to each selected UP ingress, bounded to 32 targets across
families. Both unmarked and staged marked NAT rules share a frozen,
sorted target set for journal rendering and installation, rechecked
before and after the table commit. Recovery accepts the previous
addrtype grammar for comparison/removal, or the strict exact-host NAT
grammar; it never replays old addresses. The INPUT guard behavior and
mark authorization gate are unchanged. The application activation
fence remains false; no live gateway or DELETE test was performed.

Validation this turn: all 10 base patch hunks and 35 substitutions
matched the pinned upstream text; no live addrtype match remains in
the patched supervisor_xtables.c. Locally compiled the modified
supervisor_xtables.c, supervisor_network.c and rules_local.c using
GCC C17 -Wall -Wextra -Werror and the pinned upstream headers with the
new config field. An isolated test harness using the new HEV helper,
broadcast helper and real patched local address builder passed 329
assertions (including per-argument checks). Another isolated harness
with copied exact-host validation, target comparator, NAT builder,
and new recovery parser passed 413 assertions against simulated rule
queueing. The complete new target collector, backend/recovery link,
committed host test suites, NDK/Kotlin/APK build and Android behavior
have not yet been verified. Next build should verify the existing
HEV interception with the hotspot active before enabling the
experimental gateway path.

## Restricted IPv4 gateway preview activation

The 571a996 preview built successfully (Actions run 45902258162).
The user's Android device log confirms startup with wlan2 selected,
the legacy nonlocal DNS path active, and orderly stop. It does not
prove DNS packet interception. The preview activation now enables
the experimental exact-host gateway NAT path only for managed bundled
IPv4 TUN2SOCKS with Hijack Tethering requested, Start on Boot off,
Service Control off, normal (not monitor-only) launch, reliable
nonempty downstream discovery, and an eligible core configuration.
Other cases retain the previous path. Initial publication uses the
existing compensating withdraw hook on failure.

No new mark ownership is claimed; conntrack deletion is NOT enabled.
A busy/unreadable conntrack table can block startup, refresh or
cleanup and subsequent admission; retain the closed INPUT guard and
journal, do not flush global conntrack or delete the journal.
First verify DNS requests directly to the hotspot gateway with the
hotspot already active, then orderly shutdown after flows expire.
Boot, Service Control, dual-stack and seamless dynamic tethering
are not part of this first device trial. The activation commits have
not yet been built or tested on Android.

## Stop/reconnect failure: opt-in marked live drain

Device log 01:55:28–01:56:29 confirms owned TCP/UDP listener
readiness and successful DNS resolution. Shutdown fails explicitly
because conntrack mappings remain; subsequent admission rejects
unresolved WAL. Waiting briefly does not resolve the lifetime issue.

The preview now falls back to non-local HEV DNS unless a private
root-owned runtime file nf-hev-ctmark-lease contains exactly
"NF_HEV_CTMARK_V1 0x00800000" followed by a newline. This is an explicit
device-owner administrative reservation of a bit for a cooperating
firewall environment, not a guarantee against arbitrary privileged
writers. The native path verifies file type, ownership, mode, link
count, contents and inode/device, audits visible IPv4 and IPv6 legacy
iptables mark users, and checks candidate conntrack occupancy before
reservation. The prior device audit suggested this candidate only;
new kernel evidence is required each time. Closed-guard and NAT
absence checks precede bounded per-record fresh GET and exact DELETE
of marked entries. An ambiguous observation, foreign collision,
lease loss or incomplete drain retains the existing guard and WAL.
Old unmarked mappings and recovered WALs never authorize deletion.
The existing recovery path may require expiry or device reboot.
No global conntrack flush, guard bypass, or WAL deletion is used.

IPv4 only, Start on Boot and Service Control off remain the initial
trial constraints. The native and Kotlin changes have not yet passed
an Android build or live marked DELETE validation. Normal operation
without the reservation uses the prior non-local path. Do not enable
the reservation if another firewall, module or program uses this bit.

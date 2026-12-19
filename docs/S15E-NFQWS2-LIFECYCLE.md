# S15E — local ROOT diagnostic lifecycle

Base: main 516213a2d55af0efbc82710ab0813a990fd968a0.
This is not a VPN transport. No changes to existing VPN routing, NF Core, or
connection recovery. No real endpoint is accepted. Start mode installs no
rules. Local mode reserves 127.0.0.1:23016 before starting the root process;
the only temporary rule is IPv4 OUTPUT on lo, exact loopback source and
destination, destination port 23016 and the app UID. No packet modification,
Lua, or debug packet logging. The queue consumer uses pass-through only.

## Device test

1. Stop Hub and other queue consumers. Install the trusted binary yourself;
   this APK does not download or distribute it. Expected path
   /data/local/tmp/s15-test/nfqws2 (root:root, 0700). Obtain SHA-256 from
   your trusted prior artifact independently.
2. Settings > ROOT settings > NFQWS2 diagnostics. Check ROOT/NFQUEUE, compare
   the SHA-256, and explicitly authorize the binary. ROOT staging requires a
   real root-owned /data/adb directory with 0700 permissions. If staging or
   SELinux prevents execution, the diagnostic fails rather than relaxing policy.
3. Start queue (no rules) or run local test. Local test uses eight sequential
   synthetic TCP connections with matched SHA-256 and exact bytes; the queue
   must report packets and zero pending/drops. RAW readiness is inferred from
   successful nfqws2 startup with registered queue, not a separate syscall probe.
4. Stop or leave the screen. Default network changes request stop, never
   re-install or restart any rules. A root-side 30-second read deadline and
   EOF handle caller death; startup is bounded after launch. No background
   service, auto-start, system firewall flush, SELinux change or external capture.
5. Confirm CLEANUP PASS. On abrupt device reboot / SIGKILL / root manager
   malfunction, cleanup cannot be guaranteed; do not blindly remove other
   processes/rules. Read the queue and inspect the exact tag shown in logs.
   A stale /data/adb/niefigger-s15e.lock deliberately blocks another session.
   Manually inspect and remove the empty lock only after verifying there is
   no session; no automatic force recovery. Queue collisions/rule detection
   are preflight checks, not a lock shared with other apps.

## Licensing

Hub source is GPL-3.0-or-later as recorded in LICENSE. No new Maven dependency,
native binary, Lua script, or upstream Zapret source is incorporated.
Upstream bol-van/zapret2 v1.0.9 docs/LICENSE.txt is MIT (2016–2026 bol-van).
The previously used dea1hwatcher/nfqws2-android URL redirects; the exact
Android port artifact and its transitive third-party notices were not
independently verified in this stage. No redistribution is authorized by
this diagnostic. The operator supplies and explicitly verifies the installed
binary hash; hash equality is not a claim of publisher authenticity.
If bundling an Android binary later, audit the exact artifact, build and
all linked dependency licenses first.

## Validation

Host source tests: shell parse, rule scope, digest/conflict guards,
manifest exported=false, EN/RU resource parity. JVM tests exercise exact
loopback SHA-256, repeated connections and cancellation. Preview workflow
reuses existing signed arm64 APK build. Neither CI nor source tests validate
Android RAW/SELinux, actual ROOT queue traffic, network handover or physical VPN.

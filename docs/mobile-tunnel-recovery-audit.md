# Mobile tunnel recovery audit

Base: material-interface at dc0943f5d6da6c0502c679c7e58d1358bf5c6803. Independent of audit/legacy-cleanup and audit/performance-power. No merges without approval.

## 1. Incident, 2026-12-03

Source: user-provided NieFigger Hub log, 29,585 lines (not committed, contains private network data). Use the inner sing-box timestamps (+03:00).
- L24092: 15:31:06 default interface rmnet_data1 index 18. L24097: System DNS helper network identity A.
- L28039: 16:11:18 authenticated AWG response. L28064: 16:11:53 peer silent for 12 s. Repeated initiations/retries, session expired at 16:14:18 (L29098). No subsequent authenticated response before restart.
- L29486: 16:15:29 default interface rmnet_data4 index 31 after restart. L29495: System DNS helper network identity B (same DNS servers). No authenticated reply in first restarted session.
- L29561/L29567/L29568: 16:15:46 same rmnet_data4 index 31 after next restart; authenticated response and session established.
- Four default-interface notices in entire file, only around startup; exact moment of mobile change not recorded. Service Control armed, ROOT BPF2SOCKS. Neither an observer failure nor carrier/peer outage is proven. First restart on new interface also failed, so avoid assuming a stale socket is sole cause.

## 2. Existing recovery architecture

ROOT CLI uses sing-box native interface monitor; the embedded VPN DefaultNetworkListener and RefreshAndroidNetwork path are distinct. RootServiceObserver observes session health; RootTunNetworkMonitor handles tether/downstream snapshots and is not a physical uplink monitor. Preserve Service Control ownership and Waiting boundaries.

Reviewed 0020-root-wireguard-rebind.patch: ROOT native interface callback compares name/index, restarts WireGuard device on changed/dirty valid interface, not whole service. Eligibility requires Android CLI, auto-detect, no explicit interface/address/netns/detour. 0021-vpn-wireguard-handover.patch covers embedded VPN separately. zz-nf-wireguard-handshake-recovery.patch enables self-healing only for single peer, pauses enabled, eligible root/VPN transport and native UDP listener. Existing wireguard patches include detector threshold >=30s and >=5 retry events, bounded backoff, UDP reopen, escalation, repair, cancellation and idle/underlay wake handling. Do not increase handshake frequency or add a second independent service restarter.

Important correction to initial interpretation: 0004-awg-handshake-logging.patch promotes ordinary AWG handshake messages to INFO/WARN; other device.Verbosef messages go to lowercased DEBUG. The provided log has no case-insensitive recovery/underlay/rebind messages but cannot establish whether recovery attempted. Actual installed core identity and enabled recovery policy are not proven by app version alone.

## 3. Diagnostic-only first batch

Promote an explicit allowlist of existing recovery event formats (candidate, reopen, confirmation, restart/repair, continuation, underlay refill) from DEBUG to INFO, without promoting per-packet or arbitrary peer messages. Add one INFO startup record with effective recovery enabled / endpoint policy / native UDP flags. No changes to network selection, timers, retries, transport, Service Control, routing or native ownership. Existing logging gates and error handling otherwise unchanged. Build with patched bundled core: patch fingerprint invalidates Go cache automatically; no forced native helpers rebuild. Branch-scoped Preview with JVM tests, full ARM64 APK; check Go regression tests and patch application before device install. This is diagnostic, not a fix. Exact core identity and log-level on device must be checked; external selected core may bypass changed bundled core.

## 4. Next gates

1. Verify CI and install diagnostic bundled core build. Record startup eligibility and reproduce mobile-only failure, collect INFO log with recovery transitions, time of interface changes and whether device was idle. Do not upload keys/configs.
2. If root callback missing, inspect pinned sing-tun route/netlink monitor and compare Android network identity with kernel interface/route events; design coalesced, session-fenced notification rather than periodic unconditional restarts.
3. If recovery enabled but no candidate/reopen, audit detector/timer eligibility, pause gate, bind generation and cancellation. If reopen succeeds but no authenticated traffic, distinguish endpoint outage/UDP carrier path/NAT and evaluate existing escalation policy.
4. Regression: four ROOT modes, embedded VPN, mobile-to-mobile and Wi-Fi/LTE, screen-off, Waiting/resume, hot switch and teardown. Measure recovery latency and power. Do not merge into other audit branches without approval.

## 3.1. Diagnostic patch composition correction

Run 47117107609, Go job 144290934937, failed before Go compilation: all earlier sing-box patches applied, but zzzz-nf-chain-peer-counters.patch could not apply its transport/wireguard/endpoint.go hunk. Its context requires the two EnableNieFiggerHandshake* calls immediately followed by e.pause assignment. New diagnostic lines had been inserted between them. Move only the startup diagnostic before the two calls, preserving the later patch's exact three-line context and the existing recovery eligibility expression. Hunk line counts unchanged. No changes to traffic accounting, recovery policies, network monitor or timers. This is a patch-composition fix; new CI still needs to verify the entire patch series and compilation. No merge.


## 5. ROOT physical interface detection — source audit

Inspected pinned sing-box-extended d9442d14b19ddd02605bf3ee893a171947038e19 route/network.go and its go.mod; exact sing-tun revision bca4bf029237 (v0.9.7-0.20261009020158-bca4bf029237), monitor_linux.go, monitor_android.go, monitor_shared.go. ROOT CLI creates native network monitor and default-interface monitor; callback schedules NetworkManager updateInterface, logs updated default interface, then conditionally ResetNetwork, which calls endpoint InterfaceUpdated. Our 0020 patch checks valid interface name/index or dirty flag before WireGuard device-only restart with bounded transient retries. Embedded Android VPN has a separate platform callback path.

Confirmed coverage gaps, not established incident causality:
- Native subscription includes RTMGRP_LINK, IPv4/IPv6 IFADDR and ROUTE, but no direct IPv4/IPv6 rule multicast subscription. Android selector derives default routing table from RuleList masks and chooses routes[0].LinkIndex from that table. Rule-only default-network change might not trigger rescan unless another subscribed event arrives. Android Network Handle is not compared.
- Linux monitor coalesces notifications with a one-second throttle; default-interface monitor resets a one-second trailing timer on each update. Sustained notification traffic may defer the check. There is no unconditional periodic reconciliation in this monitor. Non-ENOBUFS read error ends loopRead after logging; ENOBUFS causes a rescan notification. ErrNoRoute clears default and notifies once; later recovery relies on events (other check errors schedule retry).
- Upstream defaultInterfaceChanged compares index/name/MTU/flags/hardware address/address networks (IPv6 addresses masked to at most /64). Even when it emits same-interface changes, our ROOT rebind predicate only considers name/index/dirty; route table or Android Network identity alone is not a restart trigger.
- No evidence yet that any specific gap occurred in user's incident. Do not infer exact time of rmnet change from startup snapshots. First restart on new interface still had no reply.

Next: validate diagnostic CI 47117443638 (in progress at inspection). Prefer a small pinned sing-tun Android rule-event subscription change with tests/patch verification, then assess bounded non-starving reconciliation and Android callback comparison if needed. Do not add unconditional restart, parallel polling or route mutations. Preserve existing VPN/Service Control/power gates and measure behavior on device. Documentation only; no code changes or additional build triggered by this audit note.

## 5.1. Android policy-routing multicast coverage

Diagnostic retry 47117443638: Go and ROOT helper jobs passed; JVM/APK job still in progress when inspected. Add the smallest independent monitor change: subscribe to RTNLGRP_IPV4_RULE and RTNLGRP_IPV6_RULE (group numbers converted to masks; combined 0x40080) only on Android, preserving existing link/address/route groups and existing event coalescing. On EPERM/EACCES/EINVAL from the expanded bind, warn and try the original subscription, so a restricted device can retain its old coverage. Other errors retain existing behavior. No route mutations, network selection changes, periodic polling, debounce changes or automatic restart additions.

Use exact sing-tun v0.9.7-0.20261009020158-bca4bf029237 and upstream published module checksum h1:B9tUcRf1FAatPyzN8sKEvIHMvKNkFMBZikeIOL4gqtQ=; verify version and checksum entry, download/copy into sibling sing-tun-nf, apply checked patch, use local replacement in both ROOT and embedded libcore sync. Include patch directory in both native Go cache keys and diagnostic workflow paths. Add host test for mask and Linux unchanged; actual kernel multicast delivery, SELinux fallback and mobile interface handover require device test. Patch source anchors checked against pinned monitor_linux.go; full patch application/Go test/APK build pending CI. No other audit branch or external core repository changed. No merge.

Post-commit review detected a malformed build_root_core.sh insertion in a72e79a: replacement-string interpolation interpreted the dollar followed by quote at the end of the test regex as a suffix expansion. Restore the original script and insert exactly the two intended lines using literal replacement. Original 81 lines, corrected 83 lines (including final split entry). Run 47119094945 superseded; do not use any artifact from it. Rule subscription patch unchanged. New build still requires validation.

## 5.2. Bounded default-interface event coalescing

Current rule subscription run 47119233982 still compiling when inspected; earlier diagnostics run 47117443638 native jobs passed, Android build in progress. Separate patch 0002 changes shared sing-tun default-interface scheduling, not interface selection or recovery. Upstream resets the one-second timer for each notification; sustained events can indefinitely postpone rescan. New scheduler arms once on first event, coalesces all later events without resetting deadline, releases pending slot before check so an event during check schedules a follow-up. Existing checkAccess serializes scans. No repeating timer in quiet state. Close marks scheduler closed, cancels pending timer and rejects further requests; postCheckUpdate and emit check closure (an already executing check/callback is not forcibly interrupted). This common monitor source is used on Linux/Windows/Darwin including Android; our packaged targets are Android. No new restart triggers, routing mutations, network handle or periodic polling added. Added deterministic host tests with injected asynchronous timer factory: 1000 events do not create/reset a timer, one follow-up during a check, quiet state, close and queued callback cancellation. Run selected module tests with race detector. Patch composition and all native/APK tests pending. Do not install superseded or failed builds. No merge.

Post-review refinement: an in-flight check now holds a scheduler running flag and at most one requested follow-up, armed only after completion. This prevents an accumulation of timer callbacks blocked behind checkAccess during slow netlink queries. Close clears the follow-up; an already executing operation may finish. Added deterministic slow-check burst and close-during-check tests. Combined overlapping diff contexts and verified each hunk's original lines/counts against pinned upstream monitor_shared.go. Run 47119686682 superseded by this refinement. No runtime verification yet.

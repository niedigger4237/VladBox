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

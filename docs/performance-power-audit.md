# Performance and power audit

Baseline: material-interface dc0943f5d6da6c0502c679c7e58d1358bf5c6803 (README-only change after tested merge 55e26d6); previously validated Preview 46964826169 and device hot reload/SRS cleanup. Isolate runtime changes on audit/performance-power; no automatic merge.

## 1.1 — background work inventory (source review)

- Embedded VPN TrafficLooper suspends on screen-off via StateFlow, retains native counters, drains on stop, fences screen/session changes and emits foreground callbacks only when needed. Do not disable native counting or change rate baseline semantics.
- RootTrafficLooper closes Clash traffic stream when screen off and absolute totals have been verified; legacy delta-only external cores retain collection to preserve totals. Waiting stops sampling. Reconnect retry 1–15 s; UI interval configurable but native stream tick is one second. No change without evaluating native stream and notification requirements.
- DashboardFragment uses dashboardVisible && screenInteractive to dispose tab effects; Overview chart only advances local time each second, active chain lookup is one-shot per visible session/revision, memory sampler runs 10 s expanded/30 s collapsed while visible; Connections/Proxies/Rules loops live in active tab composition. Existing lifecycle guards are meaningful; no permanent dashboard polling observed.
- RootServiceObserver uses native watch lease 300 s, terminal hints independently confirmed, fallback 5 s (Service Control) /10 s otherwise, 2 s terminal/transition; retry backs off to 60 s. Preserve terminal detection and policy responsiveness.
- RootTunNetworkMonitor starts only with relevant selectors, manual interfaces or IPv6 guard. Watchdog every 15 s; request immediately returns when health is not RUNNING, so Waiting still has scheduled lightweight callbacks (up to four/minute, not four root commands). Running checks can require status, dumpsys and guard reconciliation; idle fast path already skips route dump when reliable empty. Candidate for stage 1.2: suspend only watchdog schedule during non-running epochs, rearm on verified RUNNING with immediate reconciliation; keep callback registrations, intervals, identity fence and safety checks. Review native ownership before changes.
- ROOT log forwarding uses file events + adaptive idle delay (base 1.5 s up to 12 s absent event support), bounded batches and reader cleanup; RootReadShell reuses read-only libsu shell, mutations use isolated commands. Further review actual event availability and idle work before optimizing.
- No measured RAM, CPU, battery drain, wakeups, thermal or process-count delta from source inspection. Do not claim quantified battery savings.

## Next stages

1.2 ROOT idle/Waiting scheduler and tether safety; 1.3 log forwarding and native observer overhead; 1.4 Dashboard and traffic statistics, allocation/retention; 1.5 AWG/native recovery and memory cache behavior, only evidence-based changes; 1.6 device baseline comparison (same profile/network, screen-off and foreground, Connected and Waiting; adb dumpsys meminfo and batterystats where available, process/thread counts, duration, no log-level changes between runs) and CI. Do not claim device improvement without measurement. No runtime edits in stage 1.1.

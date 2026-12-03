# Transport handover audit

## Scope and baseline

Branch audit/transport-handover starts at merged legacy-cleanup 28c97a2f99c04656090a9dc8a22d5af0078a556c (includes mobile recovery 44e8a14). Keep original audit branches and material-interface unchanged. User approved separate transport recovery audit. Stage 1 is source inventory only, no runtime modifications. Review pinned sing-box-extended d9442d14b19ddd02605bf3ee893a171947038e19, not current upstream HEAD.

## 1. Existing behavior

- route/network.go: notifyInterfaceUpdate sets networkResetPending; dispatchInterfaceUpdateLocked pauses on missing default interface, wakes on available default, cancels earlier update context; updateInterface serializes via resetRunAccess, updates network environment and consumes pending reset. ResetNetwork closes tracked connections, calls InterfaceUpdated on endpoint/inbound/outbound listeners, then router.ResetNetwork. Preserve this central lifecycle; existing native changes in sing-tun improve rule event coverage and bound interface check scheduling.
- protocol/vless, vmess, trojan/outbound.go: InterfaceUpdated closes configured transport and resets multiplex dialer. VLESS TCP without transport relies on tracked connections and subsequent dialing. transport/v2rayxhttp/client.go Close closes both main and optional download XmuxManager. Need test that subsequent dial after close works for actual patched XHTTP implementation; no assumption about resuming an established stream.
- protocol/hysteria2 and tuic/outbound.go: InterfaceUpdated calls client.CloseWithError(network changed). Existing QUIC lifecycle needs real reconnect testing; no claim of QUIC migration or preserved streams.
- protocol/shadowsocks/outbound.go: InterfaceUpdated resets multiplex when present; non-mux traffic relies on tracked connections and subsequent dial.
- protocol/naive/outbound.go: InterfaceUpdated calls Cronet NaiveClient.CloseAllConnections. Need audit native vs external plugin path independently; do not promise equivalent behavior for plugin-based profiles.
- protocol/ssh/outbound.go: InterfaceUpdated closes clientConn. Connection lifecycle and concurrent access require separate review; no code change based on inventory alone.
- Existing 0019-root-dial-handover.patch: retry failed connect for ENETUNREACH, EHOSTUNREACH, ENODEV in eligible ROOT default dialer branch only, not established streams or higher-level operations. Bounded one-second retry window after initial attempt, delays 150/250/400 ms, explicit NetNs/TCPFastOpen exclusion, cancellation checks. Not all dial/listen paths covered. Retain.
- WG/AWG existing native binding/recovery and same-interface refill are specialized. Leave eligibility, recovery budget and device restart unchanged.

## 2. Observed gap

RootProxyInstance.startMonitoring starts passive RootUnderlayObserver only when managedRecoveryEndpoint (nonraw and wireguard endpoint present). RootUnderlayObserver uses Android default network callbacks as invalidations, reads fresh physical active network/handle/interface, rejects VPN/incomplete observations, conflates events, unregisters on cancellation. It performs no polling, no DNS lookup and no recovery itself. RootRecoveryPower.sendUnderlay invokes existing authenticated loopback endpoint; current session/PID/state checks fence stale notifications. Core nfUnderlayHandler accepts a rescan even without WireGuard endpoint: requires Android CLI context, auto_detect_interface and native monitor implementing RequestNieFiggerInterfaceCheck. Optional same_interface field additionally triggers WG-only refill with independent cooldown. Shared rescan is not a forced ResetNetwork: if native monitor observes no relevant difference, callbacks need not run. Same handle/interface or new Android handle with unchanged kernel metadata is not guaranteed to reset any non-WG session. Avoid claiming full recovery merely from HTTP 204.

## 3. Planned stages

1. Completed source inventory; no runtime changes.
2. Audit managed config and actual selected/adopted core eligibility, loopback controller availability, service start/wait/reload lifecycle, raw/external/plugin behavior, selector/chain. Decouple rescan observer admission from WG-specific power/refill eligibility only when evidence supports it. Reuse same native scheduler and fences, no added periodic work or unconditional resets. Add focused tests for admission and no duplicate sender. Do not alter DNS policy.
3. Check XHTTP (main and download pools), VLESS TCP/TLS, VMess/Trojan transports and multiplex, Shadowsocks and SSH reconnect lifecycle. Test transient errors and cancellation without replaying application data.
4. Inspect pinned QUIC and Cronet implementations, connection ownership and recovery after network loss; external Naive plugin separately. Prefer existing hooks; patch only demonstrated deficiencies.
5. Device matrix: ROOT modes and ordinary VPN separately, Wi-Fi/mobile switch, airplane toggle, same-interface handle change if observed, Service Control Waiting/resume, hot switching, selector/chain, DNS/tethering and background operation. Test new connections, failure duration, duplicate resets, not continuity of old TCP streams. Existing AWG regression must remain green.
6. Integration only after branch CI and practical device gates; no merge now.

Limitations: source review verifies hooks, not actual per-protocol recovery times or real network migration. Upstream dependency clients, external plugin processes, full selector/chain and embedded Android VPN path have not yet been audited in this stage. App and native files unchanged; no compile needed for this documentation-only checkpoint.

# S15 transport compatibility hotfix

The S15 lifecycle branch was based on stable main and pinned NF Core 0977990a, which rejected proton_tcp_byedpi before dialing. Restore the existing S14 application and pinned core (48cbcd1c), retaining the S15 loopback-only diagnostic module. The converter already emits the correct transport and optional strategy; no converter or core change is necessary.

WireGuard storage v12 remains readable with an empty strategy; v13 preserves explicit strategies. The test covers legacy and explicit profiles using synthetic keys. A build contract checks the actual pinned core checkout and registration. No changes to ordinary transport behavior or physical VPN interception are introduced by this hotfix. Direct network handshake success is not established.

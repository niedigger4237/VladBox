# M7A.5c1 — protect IPC reliability

Device evidence from the 2026-12-15 17:20 UTC export: matching H3 UDP local ports 48654 and 58617 captured at TUN; three IPC send/receive failures. Separate explicit H3 attempt timed out at CONNECT-IP, then recovered. LxBox db4e480 / sing-box-lx d5b7200 use direct service protect. Hub retains its own IPC because URL tests use another process.

Replace the pinned libneko raw recvmsg implementation with deadline-bounded net.UnixConn SCM_RIGHTS and explicit success/failure acknowledgement, preserving pathname and one-byte wire protocol. Missing listener (ENOENT) is permitted for offline tests; other errors propagate. Keep protection available while closing the main native box and retain the VPN service reference through cleanup. Failure to start IPC stops main core startup. Host tests exercise delayed sender, concurrent requests, rejection, missing listener, multiple descriptors. No core protocol, TLS, routing or ROOT daemon changes.

Residual: a socket opened before VPN establishment can still be unprotected if no listener existed at dial time; this patch does not serialize URL-test admission with VPN startup. Also a stale pathname after abrupt process death may fail closed until next server startup. Test on device before claiming either issue solved. Do not infer that all CONNECT-IP timeouts are IPC faults.

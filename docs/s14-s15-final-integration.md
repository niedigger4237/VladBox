# S14/S15 final integration candidate

This branch is based on accepted main, not the experiment tree. Obsolete S15 diagnostic code is not included. The archived S14/S15 branches are unchanged. No experimental transport is registered, and the stable core pin is unchanged.

Kept: explicit numeric manual endpoint for ordinary Proton TCP, without catalog only for a single source; explicit input validation and preserved credentials, allowed routes and DNS. Legacy v13 strategy is inert storage metadata only (Room, backup, SN). Standard profiles still write v12. An archived experimental profile must be explicitly edited to a supported transport; it is never silently upgraded or downgraded. The converter does not export the retired transport.

Deferred: automatic guest endpoint lookup (API 2064 and account integration not validated on the device), experimental TCP strategies and their core hooks. No changes to normal UDP, AWG, Stealth, MASQUE, proxy chain, recovery or transport routing.

The previous main architecture/namespace audits already failed. A clean integration must not alter checkpoints simply to hide failures. Full CI, APK inspection and physical Android regression remain gates for merge.

# S25B — Diagnostic snapshot freshness

S25A [signed Preview CI](https://github.com/niedigger4237/VladBox/actions/runs/52305510061) passed all jobs. The read-only diagnostic dialog previously retained a manual point-in-time snapshot until the user refreshed or closed it. A stop or replacement of the Android service session while the dialog was visible could leave old counters on screen.

Associate a local observation with the session ID already returned by the existing Binder read. Use the existing MainActivity service-state flow (mapped to distinct active session IDs) to suppress outdated presentations. This does not add network or Binder polling. Display a local check time for the current result and a refresh-required message for a mismatched session. Session IDs and time metadata are UI-only; the Core DTO, protocol code, export, routes and pins are unchanged. A current ID does not guarantee a fresh protocol state between manual reads.

JVM tests cover matching, stopped/replaced, disconnected followed by connected, and unavailable reads. The existing signed ARM64 Preview and JVM suite run in CI. Physical validation of this new dialog behavior is pending.

# S23B — Local session diagnostics UI

Experimental app branch only. Retains the S23A Core pin and the existing compile-only workflow.

- Logs → Session diagnostics opens an on-demand, read-only snapshot. Refresh is manual; export and normal logs are unchanged.
- An appended AIDL call checks the connected service's session ID on service Main. The UI checks the same ID and binder after the read. Closing the dialog invalidates outstanding UI results.
- The in-process core is sampled only for exact configured MASQUE outbounds and WireGuard endpoints, at most eight entries per protocol (16 total). The result contains no tags, credentials, addresses, or exception text. No user-supplied queries, network probes, or changes to traffic.
- External ROOT core is explicitly unsupported. No shell commands or alternate network access are attempted.
- A native diagnostic state does not establish Internet access or prove an exit IP. Entries are a point-in-time view; refresh after connection changes.
- JVM regression tests cover protocol selection, duplicate entries, redaction, limits, malformed input, and empty states. Android compile and integration require CI; visual/device validation remains separate.

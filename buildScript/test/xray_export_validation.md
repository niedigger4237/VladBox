# Xray standalone export compatibility

Preview Build with `Run Unit Tests` enabled downloads pinned upstream Xray
Linux x86-64 releases (Legacy v25.3.6, Modern v26.10.31) outside the project
and tests the actual JSON emitted by `XrayJsonExport.export` using
`xray run -test -config <file>`. Downloads are SHA-256 checked. The modern
asset is pinned by digest; the old release uses its published digest sidecar.
No live proxy or internet connectivity test is performed; only configuration
parsing/building. Test fixtures contain example.org and public RFC 7748 test keys.
No user profiles or native sing-box build changes.

Local tests can opt in by setting XRAY_LEGACY_BIN and/or XRAY_MODERN_BIN to
the corresponding executables and running the preview JVM tests. The external
checks are skipped locally when binaries are not provided. CI sets
XRAY_EXPORT_CHECK_REQUIRED=1, so missing binaries or failed Xray validation fail
the build. Gradle reruns the test task rather than accepting cached results.

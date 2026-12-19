# S14 Preview

Native Proton export: import a plain Proton WireGuard conf, load the trusted Proton endpoint catalog, select Proton TCP + ByeDPI (S14 Preview) and an advertised TCP port. The generated endpoint contains transport proton_tcp_byedpi. It requires the separate experimental NF Core (71eb2f4ea1ddf198124c8c21b97ed245274607f6). This transport applies only a generic first-frame split, not the full upstream engine. No UDP-to-TCP endpoint guessing or TLS changes. No real credentials in test fixtures; Android/operator connectivity unverified.

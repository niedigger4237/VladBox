# ROOT Android System DNS — isolated diagnostic (stage 1)

The standalone Android ROOT core currently uses the Linux local resolver.
The embedded VPN resolver is a separate implementation. This patch adds a
native DNS wire exchange using the NDK API (Android 10+, dynamic libandroid
lookup to retain the API 24 build baseline). It does **not** replace the local
transport, change DNS rules, modify firewall policy, or enable a fallback.
Only the bundled ROOT CLI is built with the diagnostic command.

After rebuilding the core, use its actual executable path as root:

```sh
/path/to/libsingbox.so android-dns-probe example.org A
/path/to/libsingbox.so android-dns-probe example.org AAAA
/path/to/libsingbox.so android-dns-probe example.org HTTPS
/path/to/libsingbox.so android-dns-probe example.org TXT
```

Each probe requests no Android cache lookup/store, has a five-second caller
deadline, and reports only the response code, number of answers, and duration.
A zero network handle requests unspecified network selection from Android.
The optional --network-handle accepts an Android Network handle, not netId.
A reply with zero answers is not a transport error (e.g. NODATA).
The resolver result or cancellation consumes the descriptor; do not close it
again. No fallback to direct/public DNS is allowed.

Run with ROOT disabled first, then with each ROOT mode active and a working
network Direct DNS, with Private DNS off and enabled. Compare response codes,
timeouts and capture/log evidence. In particular test UDP/TCP 53, Private DNS,
network handover and a fresh query without a cache hit. Netd creates the actual
upstream sockets, so successful probe alone does not prove no recursion or
bypass; inspect actual captures before enabling. Do not globally exempt netd
or DNS ports as a shortcut, since this can bypass managed DNS for other apps.
The production transport, network selection, cache invalidation and
Service Control/boot integration remain pending on-device verification.

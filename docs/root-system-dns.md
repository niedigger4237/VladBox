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

## Stage 2 — managed bundled ROOT integration

Android API 29+ managed ROOT configurations now replace only plain local
`dns-local` and `dns-direct` transports with the private
`nf-android-system` type. Tags and DNS rule references remain unchanged;
system Bootstrap DNS uses dns-local as before. Raw JSON, external core and
older Android keep their original behavior. The embedded VPN registry is
unchanged. The rewrite occurs before ROOT boot snapshots are created.

The new transport uses the Android-selected default network (handle 0) for
every exchange and does not silently fall back to public DNS. For the initial
integration, both the core and Android DNS cache are bypassed for this
transport; the other DNS transports retain their cache behavior. Requests
are bounded to five seconds after admission, 32 concurrent total and two
per identical question. This is a conservative circuit breaker, not a
guarantee against netd capture; legitimate bursts can also get a busy error.
Do not claim provider/Private DNS routing correctness without device tests.

The user confirmed the isolated probe succeeded both without ROOT and with
ROOT active. Real managed transport operation, all four modes, handover,
Private DNS, and boot/Service Control remain to be tested.

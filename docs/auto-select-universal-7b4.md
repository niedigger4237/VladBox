# 7B.4 · Single-endpoint XHTTP in Auto Select

Core [5b98d486](https://github.com/niedigger4237/NieFigger-Core/commit/5b98d486532696626706ee117dca56e3384bef2e) is shared by LibCore and the ROOT daemon. The application keeps Room 10, subscription v5 and the existing provider v1/v2 and user selection formats. No migration enables external weighted extensions. Older releases reject groups containing this transport.

## Admission and compatibility

The previous transport whitelist excluded XHTTP at both Xray member validation and physical bean validation. The ordinary importer and managed transport builder already handle XHTTP. SelectionXhttp now checks the raw member before conversion and the physical bean again at admission. UserSelectionSnapshot uses the same physical gate on manual and automatic candidates. An incompatible provider member aborts its structured package. No member is rewritten as TCP.

| Feature | Existing implementation | Auto Select |
|---|---|---|
| VLESS xhttp, splithttp | XrayJsonImport canonicalizes to xhttp | Both spellings, one settings object |
| stream-one | One duplex request | Allowed over HTTP/2 |
| auto | XhttpExtra.resolveMode uses security and download | Reality without download only, yielding stream-one |
| TLS auto, packet-up | Separate downstream and multiple POSTs | Excluded pending upload queue and cancellation tests |
| stream-up | Separate upstream and downstream requests | Excluded pending dual-stream lifecycle tests |
| HTTP/1.1, HTTP/3 | Native TCP and QUIC paths | Excluded, no fallback |
| TLS / Reality | Existing managed TLS and uTLS | Explicit SNI, h2 or default h2, existing certificate and Reality checks, no insecure flag, no Vision |
| host, path | HTTP authority and normalized URL path | Optional host, simple absolute path or default, no query, fragment, escape or alternate authority |
| headers, extra, xmux | Ordinary transport has options and pooling | Empty extra only, default internal pooling, no custom headers or pooling parameters |
| uplinkDataKey, uplinkChunkSize, uplinkDataPlacement | Packet encoding in v2rayxhttp/utils.go | Excluded |
| uplinkHTTPMethod | Request construction in dialer.go | Default only |
| scMaxEachPostBytes | Packet splitting in client.go | Excluded |
| serverMaxHeaderBytes | Inbound HTTP server limit | No outbound equivalence |
| downloadSettings | A second address, optional independent TLS, detour and manager | Rejected, including nested and native aliases |

Parsing a field alone does not establish interoperability. Additional modes need independent tests with a matching implementation. No ordinary URI or subscription identity changes are required.

## Destination and lifecycle

AutoSelectRuntime builds a managed physical outbound, keeps the original ingress bean and sets ServerResolverPolicy on the outbound. The group has no extra destination. Existing ROOT exclusions and bootstrap resolution see the sole server address. HTTP host and SNI are not appended to exclusions. VLESS creates the transport with its configured dialer and serverAddr. The HTTP/2 DialTLSContext callback uses that fixed destination even when the HTTP authority differs. No download dialer can be constructed by the admitted subset. New connections traverse the existing resolver and, for automatic members only, the numeric public-address gate. A reused connection retains its peer. The common dialer regression exercises mixed answers, cached results, mapped private IPv4, empty results and recovery on sequential and parallel paths. Manual and provider members retain their previous policy.

The XHTTP client previously shared named return values with asynchronous HTTP callbacks and waited for GotConn without selecting on caller cancellation. A single buffered first-result notification now transfers the addresses or initial error. Pending cancellation aborts the request. After establishment the stream owns cancellation. Failure releases pipe ends and XMUX usage. Close no longer assigns to a transport field concurrently used by http.Client. The shared fix also applies to ordinary XHTTP connections. The profile format and mode mapping are unchanged.

VLESS logical TCP/UDP capability comes from the outbound network setting. HTTP/2 uses TCP for the external connection. Group scheduling, observation, counters, Selector and established connection ownership are unchanged. Observer probes use member outbounds. No direct recovery route exists.

## Evidence and boundaries

* [Core CI](https://github.com/niedigger4237/NieFigger-Core/actions/runs/49223925281) includes a local HTTP/2 TLS server with a trusted test certificate. TestSingleAddress exchanges four bytes twice through the real transport, asserts the path and authority independently of the dial target, and cancels a stalled dial. This is a transport test without a remote VLESS or Reality service.
* The 90 existing Kotlin fixtures remain. The xhttp prefix exercises all six strategies across five modes with TLS and Reality members alongside TCP and gRPC. The mixed prefix exercises four user strategies across five modes, including manual and automatic XHTTP, Hysteria2 and other protocols, backup reconstruction and a synthetic forbidden DNS response.
* The native harness validates complete configuration construction, starts the core without service listeners, tests Selector on alternating modes and dispatches TCP/UDP. It never installs Android routes. Device handover, privileged ROOT exclusions, remote Reality authentication and sustained real traffic still require physical testing.

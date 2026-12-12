# Subscription format negotiation — stage 5A/5B

## Verified public contracts (2026-12-12)

- Remnawave Subscription Page [9045728](https://github.com/remnawave/subscription-page/tree/9045728e6e197a2581c6da40f4f92b170a8bad53): the public controller accepts a short UUID and optional client type; the middleware checks the backend contract's allowed types. Backend [6853666](https://github.com/remnawave/backend/tree/6853666801d6d1925b6aec55824106100485777a), `libs/contract/constants/subscription-template/template-type/request-template-type.constant.ts`, defines `json` and `v2ray-json`. [Response Rules](https://docs.rw/learn-en/routing-rules/) and [Templates](https://docs.rw/learn-en/templates/) explain provider-selected formats/templates. JSON selection is not a guarantee of a balancer or access; the provider controls its template, rules and authorization.
- Marzban [subscription documentation](https://gozargah.github.io/marzban/ru/docs/subscription#v2ray-json) describes `/v2ray-json` and JSON arrays. Current source [7f396db](https://github.com/Gozargah/Marzban/blob/7f396db3e703d71a28060bc9ce4a532ec64cb1f4/app/routers/subscription.py) exposes the explicit client-type endpoint including `v2ray-json`. This verifies format selection, not a promise of balancing templates.
- Happ [link and parameter documentation](https://www.happ.su/main/dev-docs/examples-of-links-and-parameters) describes JSON arrays and standard subscriptions. [Configuration sharing](https://www.happ.su/main/ru/faq/podelitsya-konfiguraciei) documents JSON export for permitted configurations. No universal third-party JSON request header or suffix was established.
- INCY [subscription format documentation, f4c928b](https://github.com/INCY-DEV/incy-docs/blob/f4c928b3885dce67d9eb7c02dcb0eb721392de8c/ru/dev-docs/subscription-format.en.md) describes full Xray configurations, arrays and client request headers. Its client identity and Premium API are not an open, generic third-party JSON format selector. No identity emulation or private API is implemented.

## Initial client policy

Keep the supplied URL and existing request settings unchanged. Never append a suffix automatically, probe guessed endpoints, infer providers by host, or impersonate another application. Users may supply their provider's documented format-specific URL. Existing auto-detection already accepts supported Xray JSON returned from ordinary endpoints, including /json. That generic suffix is not universally Xray-specific; it stays AUTO unless the user explicitly selects Xray JSON in the subscription settings.

A user-supplied HTTPS URL whose literal last path segment is v2ray-json selects the strict Xray response expectation (including a trailing slash or query). No second request or fallback occurs. The body must contain actual Xray JSON, plain or Base64, and each independent document must be Xray. The existing parser and AutoSelectValidator remain the semantic authority. Malformed/oversized documents fail; flat links, unrelated JSON or unsupported mixtures are not accepted as Xray JSON. The explicit parser uses the existing bounded JSON envelope validation (8 MiB decoded; 12 MiB encoded characters). The subscription HTTP request now sets a 12 MiB byte limit on native response reads, including unknown-length and transparently decompressed responses. Local content sources use the same byte limit. Oversized or interrupted bodies are not returned partially. HTTP error bodies are not read for bounded requests.

Existing HWID rules, scoped headers, refresh transaction and admission guard are unchanged. A format mismatch is a typed failure before refresh preparation or persistence. User Auto Select import and restore are still gated. A valid Xray response may contain ordinary profiles only, and a loopback URI never proves a balancer. Preserve user routing and DNS; do not assume provider-specific templates are equivalent.

RiseVPN's panel and permission to request an alternate format are not verified. No live subscription was requested. The 27-link response cannot reconstruct the exported 14-member group.

## Persisted preference

The group editor (Compose and legacy preferences) exposes Automatic / Xray JSON. The latter requires Xray JSON for the supplied URL or local content source, without rewriting it or sending undocumented headers. A user can supply the provider's documented /json or /v2ray-json URL and optionally an existing scoped Accept header. No generic Accept behavior is assumed. A literal HTTPS /v2ray-json endpoint is strict even in Automatic mode.

The subscription blob uses version 4 only for an explicit non-default preference; older v0–v3 records remain readable and default to Automatic. Full backups retain it, legacy SN subscription shares retain their existing v0 format and intentionally omit local request preferences. A refresh whose preference changes in flight fails admission inside the existing transaction.

## Structured response integrity

For subscription acquisition, structured JSON envelopes are validated before tree parsing, including Base64-decoded JSON and escaped keys. Malformed, duplicate-key or oversized JSON cannot fall through to extraction of embedded share links. Non-JSON block YAML and WireGuard INI remain on their existing paths; JSON-looking flow YAML with non-JSON syntax is intentionally not accepted as a structured subscription. Explicit groups and ordinary independent Xray profiles retain their order; malformed routing, missing targets or unsupported documents reject the entire response. The member (4096), definition-byte (8 MiB), document (1024) and profile (4096) budgets apply to the aggregate staged response, not independently to each configuration. No provider route or fallback becomes active.

## Bounded request lifetime

Subscription GETs use a one-shot native cancellation context and a 60-second deadline covering SOCKS-first routing, fallback and full response reads. The existing SOCKS-first and direct ECH/HTTP/3 fallback policy is preserved; no additional format probe is introduced. Parallel direct attempts choose the first complete successful bounded body, cancel and join the remaining workers, and close their transports. Failed SOCKS handshakes close their socket. Native HTTP status/size errors are redacted, and Kotlin cancellation invokes the native request cancel method before publication. Other unbounded HTTP consumers retain their existing response API and fallback path. The host harness tests cancellation, complete bodies, error-body closure and parallel attempt ownership without live subscription endpoints.

## Redirect privacy and diagnostics

Bounded subscription requests reject HTTPS-to-HTTP redirects and redirect targets with embedded user credentials. The automatically generated Referer is removed even on same-origin redirects. Scoped headers and authorization/cookie headers are stripped on origin change, insecure TLS, or a return to the original origin after crossing a boundary. The existing ten-hop redirect cap remains. Server-selected destination URLs are not rewritten. Local TLS test servers exercise an actual same-origin/cross-origin/return chain. These changes do not change the legacy unbounded redirect policy.

Fixed-label diagnostics now distinguish all four strategies, count structurally resolved memberships, and report the actual validated staged group count, member count and observer modes. No names, tags, addresses, keys, request URLs or response content are rendered. A mismatch between the requested Xray JSON format and the response gets an explicit fixed diagnostic. Structural counts are not a runtime admission decision.

## Remaining stage 5 work

Final refresh-retention and end-to-end regression audit; then finish stage 5E. Do not enable public Auto Select import before UI admission is ready.

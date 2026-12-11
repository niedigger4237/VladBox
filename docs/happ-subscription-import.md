# Happ subscription import — 1.0.2 candidate

Scope of the first patch: plain happ://add/ HTTP(S) subscription URLs, including a once-percent-encoded URL. Clipboard, file and QR use the existing SubscriptionFoundException confirmation path; Android VIEW handles the add host; subscription refresh unwraps manually entered Happ links. The confirmation does not display the subscription token.

HTTP subscription responses consisting entirely of VLESS profiles with 0.0.0.0:1 are rejected before metadata and database mutation. Other endpoints and mixed responses are not filtered. No automatic User-Agent change, new external request, key material, or dependency.

In the first patch, encrypted crypt through crypt5/crypto links were recognized and rejected with a localized message. See the authorized-key decoder below for the subsequent implementation. The referenced third-party repository has no declared license and embeds extracted private keys. Obtain a regular subscription URL from the provider or an authorized, licensed integration.

Tests: synthetic plain/encoded URLs, invalid schemes and encrypted variants, raw-import dispatch, exact sentinel vs mixed and ordinary profiles. Historical audit normalizes only the reviewed commit's exact modified sources, preserving old contracts. Existing and new JVM tests and a Preview on a device are still required. Static CI alone does not compile Kotlin or verify device behavior.

Main and NF Core are unchanged. No release publication or APK build is requested by this branch.

## Authorized-key decoder

The Kotlin decoder accepts caller-provided private keys through HappKeyProvider. Legacy RSA block framing and both authenticated crypt5 layouts are implemented using standard JCA and the already-declared Bouncy Castle library. No extracted key, external code, emulator or remote lookup was included. The default provider is deliberately empty: production import has no configured authorized keys and still reports encrypted subscriptions unsupported. The provider is injectable for integration/tests; a provider-provisioning UI is outside this patch. Generated test RSA pairs and synthetic URLs cover legacy versions, both crypt5 layouts, authentication failure, wrong/missing keys and rejection of non-HTTP(S) plaintext. These synthetic fixtures do not demonstrate compatibility with real Happ provider links.

The static audit's exact historical parser-consumer contract now explicitly admits the new regression fixture and requires its original source and workflow trigger. The subscription regression workflow runs compile-only JVM tests on the feature branch, without signing or assembling an APK.

## Shared subscription resolver — stage 1

`subscription.resolve.SubscriptionResolver` is the single entry point for Happ link recognition and resolution used by manual import, Android intent handling and subscription acquisition. Ordinary URLs and local content sources pass through unchanged; existing Clash and SN portable-import handling is unchanged. No new provider credentials, HTTP requests, serialization changes or client impersonation are introduced. The default Happ key provider remains empty. The resolver is covered by focused JVM fixtures; encrypted compatibility remains unverified for real provider links.

## Shared subscription admission — stage 2

`SubscriptionImportClassifier` owns explicit subscription recognition and the existing HTTP candidate wrapper. Android intent admission and profile-list dispatch share the policy while preserving their historical Clash/SN handling and HTTP-proxy precedence. The group editor validates plain Happ sources through the shared resolver without rewriting the stored link. Failed HTTP proxy detection no longer logs its potentially credential-bearing exception. Clipboard, file and QR already converge on `RawUpdater.parseRaw`; their confirmation and chain-import behavior is unchanged. No new network requests, keys, or database changes.

## HTTP transport extraction — stage 3

`SubscriptionHttpClient` owns the existing Libcore request setup and returns a response with the decoded body and lazy header lookup. Acquisition resolves the source, parses content, rejects unavailable sentinel profiles, and only then applies metadata. SOCKS5, H3, TLS policy, insecure-request setting and custom/default User-Agent behavior are retained. No automatic alternate client identity, redirect policy change, or retry is introduced. Response classification and typed errors remain a separate follow-up. The canonical Clash wrapper with a slash before its query is also recognized by stage 2 admission.

## Response diagnostics — stage 4

Remote response bodies are classified before configuration parsing: blank and obvious HTML documents receive distinct localized errors. Invalid configurations and empty profile lists are rejected before metadata mutation. Download failures use safe messages without the original exception or response body; only an unambiguous direct Libcore HTTP 401/403 prefix is classified as access denied. The existing Go API exposes no structured status, so other transport errors (including combined direct-transport failures) remain generic. No client restriction is inferred from HTML or sentinel profiles. Existing local-file parsing and network policy are unchanged.

## Provider adapter — stage 5

`SubscriptionLinkAdapter` defines wrapper recognition, a confirmation label and local resolution. Happ is the first registered adapter; manual import and intent admission now recognize the registry rather than hardcoding Happ, while acquisition retains the common resolver. `HappLinkAdapter` takes an explicitly supplied authorized `HappKeyProvider` and maps the existing parser results to typed, localized errors. JVM tests exercise resolution through the adapter with generated test keys and both crypt5 layouts. The production registry uses `HappKeyProvider.None`; there is no key provisioning, embedded third-party private key, or external decrypt service. The manifest still admits only the public Happ add host: encrypted Android deep links are not advertised until an authorized integration is available. Real encrypted Happ compatibility remains unverified and unavailable in the default app.

## INCY adapter — stage 6

The INCY adapter supports HTTP(S) subscriptions wrapped in `incy://add/`, `incy://import/` and `incy://crypt1/`. The latter uses the publicly documented AES-GCM format and public key material from the upstream MIT-licensed encoder (revision 455f00c34fa28d99b974bb30e9254b9f56fd7337); the license is retained in the decoder source. A pinned upstream test vector checks independent interoperability. The original crypt1 wrapper is stored in the existing subscription link field so refresh uses local decoding and ordinary link sharing does not automatically disclose the decoded URL. An optional sanitized name is used for the new group, not as an authentication assertion. This is not full INCY compatibility: raw profile/routing import and VPN-control links, premium API, device identity, provider-imposed restrictions, and other metadata are outside this stage. Plain wrappers are normalized to their URL; no new persistence fields or network behavior are introduced.

## Authorized local Happ key storage

Experimental, off by default, Android 23+. One provider-issued RSA PKCS#8 key is selected per operation, with an explicit key identifier and exact authorized HTTPS origin. The application does not acquire, bundle, or parse third-party key collections. Records are AES-GCM encrypted with Android Keystore, stored only under noBackupFilesDir; the enable flag is local, and records are not exported. A selected key can be removed or the entire local store cleared. Encrypted subscriptions keep their original link; decoded URLs must match the authorized origin before acquisition. Import confirmation includes the experimental warning; manual group editing shows the warning inline. Existing public Happ add links remain unchanged. Real provider compatibility requires provider-authorized test data; the checks cannot verify legal authorization. Root/compromised devices may defeat local protection. The existing network redirect policy is unchanged.

## HTTP subscription metadata — stage 7

Documented HTTP headers from Happ/INCY: profile-title (including base64 UTF-8), subscription-name fallback, Content-Disposition fallback, Subscription-Userinfo and profile-update-interval (hours). Only generated group names are replaced. Invalid metadata is ignored independently from valid configuration content. Numeric traffic and expiry fields are bounded, with overflow-safe usage calculation. The provider interval is a read-only suggestion on the group card; the existing local auto-update switch and interval are never overwritten. To avoid a database or serialization migration, the recommendation is encoded as the internal nf-recommended-hours field alongside canonical usage metadata in the existing subscriptionUserinfo string. This field is accepted only when reading stored metadata, never directly from the provider's usage header. Body directives and remote routing, URL replacement, announcements and support links are not processed in this stage.

## Transactional subscription persistence — stage 8

Confirmed first imports now download, classify and prepare before any database insert. A single Room transaction under the existing route and boot fences inserts the group and all initial profiles; publication, scheduling and notifications happen afterward. Manual creation of an empty group remains available through the group editor. The existing cleartext/connected-only confirmation is retained. Refresh acquisition returns an immutable metadata snapshot rather than mutating the group or subscription during I/O. The current group is re-read and checked in the existing transaction, metadata is applied only with the profile changes, concurrent custom names are preserved, and the caller snapshot is updated after commit. Local-file responses now also reject empty and all-unavailable profile sets. Existing matching, dependency checks, chain handling, schema and network behavior are retained. Tests exercise staged metadata and initial insertion ordering; actual device-level Room rollback and concurrent lifecycle tests remain part of integration validation.

## Final audit — stage 9

Manual refresh and first import now check cleartext transport after provider wrapper resolution, preserving the existing connected-only and user confirmation policy. Authorized local key store operations are fenced across UI and WorkManager processes using a stable lock outside the key directory; a refresh that has already resolved a URL before disabling keys is not retroactively cancelled. CI path triggers include the affected group, import, settings and resource paths. Regression fixtures cover wrapper transport decisions and existing import formats. Device testing is still required for Android Keystore, lifecycle behavior, real provider responses, and actual Room rollback. No release or Preview APK is generated by this audit.

## Device follow-up: dialog crash and redacted diagnostics

The device log showed a caught ClassCastException in Dialogs.tryToShow: a Material-themed context was cast directly to Activity. Unwrap ContextWrapper safely, guard cycles and check Activity lifecycle before display. Subscription diagnostics log only fixed categories, body character count, known header presence (not values), parsed count, whether all profiles are unavailable sentinels, custom/default user-agent selection (not the value), elapsed time, and typed failure. Never log subscription URL, raw body, raw headers or transport error messages. ECH DNS lookup failures are nonfatal in libcore/ech/ech.go: Client continues with tls.Client using the existing TLS configuration. A received sentinel response is not proof of an ECH-caused denial. No transport policy, identity headers, TLS settings or NF Core changes were made. Device reproduction is required to confirm the fix and investigate the provider response.

## Per-subscription HTTP request options

Optional Accept/Accept-Language request headers (strict allowlist, bounded, no credentials), app-specific origin-scoped HWID derived from the Android app-scoped identifier, and separately enabled Android version/model headers. All extra options default off/empty. Extra headers require HTTPS and certificate verification; native redirect policy strips scoped headers at different origins. No client impersonation, HWID cloning, or third-party identity material. Full SubscriptionBean serialization v2 reads old v1 records; share v0 intentionally excludes the new options. Full backups retain user preferences, not the underlying device identifier. Changing options during refresh rejects stale results. New Libcore binding requires native recompilation; upstream NF Core remains pinned. Actual provider acceptance is unverified.

Default-option subscriptions still write v1, keeping their old record shape. Subscriptions using new options write v2 and require a current reader; older app versions are not guaranteed to read those backups. The scoped redirect policy is request-local rather than mutating the reusable HTTP client.

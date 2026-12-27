"""Project accepted maintenance edits back to their exact historical inputs."""

from functools import cache
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
COMMITS = (
    "cf5aac0dbcc06c0f0bf7a1c4c9ff6a7c112880da",  # API 21 compatibility
    "15fbf1743795c8b983eb78a7966971ed5c6ecd45",  # Signed version policy
    "4d6d50244381e0fd4821f88b2453ce370f7d3d1b",  # Dead code and vector paths
    "311380d35db8d241ea617ec8df864049a2d65042",  # Preview source ancestry
    "14967d88d8834a48571abf7b04bc5040394f756c",  # Probe ownership and locale
    "27d622432947dd7ddc90d6bed68f7643ccd76463",  # UI rendering and resource cleanup
    "8295f05a096d797da6b7323453dca6e065be757e",  # Native ROOT TUN observer owner
    "1e28a0a0a6a62f4d8adaa9944d43326ce9255c22",  # Plain Happ URI admission and unavailable response guard
    "cb9a37451a779542c67d2f9f0d0b2e6afd1a64cc",  # Shared subscription source resolution
    "c67d18ae9474b31744821d5c0376e2112429aae1",  # Shared subscription import admission and editor validation
    "5e84126026a7505bc1c1aa8b605e70851c748db3",  # Canonical Clash wrapper and reviewed editor audit
    "82c0d395c5704aa06d6b1294e81e9ba8dc79ec84",  # Shared HTTP transport extraction
    "c740486a85984ca726c3dff8c205e759945d0630",  # Typed response diagnostics and transport consumer inventory
    "f2c77d2392468086d14b2e9fddafc4762d76beb9",  # Shared provider adapter registry and Happ integration
    "5556f7473fbef600a679a08630530054e3a7777d",  # Documented INCY provider adapter and import sources
    "b3241133d63348d296d50d60d6560f74ca686aa9",  # Local authorized Happ key storage and settings
    "fb476b7d1677a4cbbb60533624467f557f73b9ee",  # Local key removal and wrapper regression coverage
    "84a3239c840882c7f83feff028b3d09c0cf89605",  # Provider metadata and group card rendering
    "7ed1da8b7b21a140014aaaafa7d33c83ed569173",  # Atomic first import and staged refresh metadata
    "09a56be8193f687012da652c4333814d589dae1a",  # Final subscription transport and key-store audit fixes
    "dc7b2c5c0abb193f7f69b7f0a147dfb7409e2294",  # Device dialog fix and redacted subscription diagnostics
    "e065e6c8cda4afa7f9ef8aa02bedaea16b819f30",  # Opt-in subscription HTTP options and scoped native headers
    "6f860d8d1891a14ef2fcc11186b0e07f3e336d09",  # Legacy subscription records and request-local redirect policy
    "6c00b5d9de52b73a525ce58af10b8734decd8477",  # Stable installation pseudonyms and legacy identity migration
    "ccf547b28a59050ef139cfedea96fc21e573ee41",  # Known-provider HWID defaults and explicit import notice
    "243090caff7e2d526972c0beff127340233baf44",  # Response-based HWID negotiation and removal of provider allowlist
    "dce4f829a9605bf3dde4ba9fa9bff49045259b94",  # Android local HWID storage path and redacted failure diagnostics
    "a615a440334656aa4728a9db68a2cebb245e6cf5",  # Bounded subscription format and auto-selection topology diagnostics
    "968b4daf3e9f734536853183fa6c7111ca8091f6",  # Explicit Xray balancer topology analysis
    "aaa1729b4540b0a48a93f20f5e6253a9e16ed42a",  # Self-contained Auto Select definition
    "d3a578f80513bb395d58876e4f0e35f57ecfa37a",  # Auto Select persistence and guarded admission
    "414c27e5c0417f131047e5892b9800bb2bcd9c58",  # Staged explicit Auto Select import and atomic admission guard
    "e745b560683773cc030098f262cd5f6d60015e78",  # Portable Base64 decoding for structured subscriptions
    "f2bd0bf5c2e65fbc0acd55051778c2f9b03dd7f1",  # Unified NF Core pin for ROOT and gomobile
    "409a39ac0bd59a23cf444885948fb386643f9104",  # NF routing contract after per-connection groups
    "0fe58f0a045747f4228478a7d3a4bf67c78ca0e5",  # Strict Auto Select storage and admission
    "bf39e7462f6169db23f9b5e7f803af71165946b6",  # Native managed Auto Select runtime and service listeners
    "846e60e73e352f08702a6f2be5ccddcfde554e4f",  # Bounded Auto Select Clash status
    "d32c98a57ae4c87964b243360d8aba833776b40b",  # Kotlin to native integration regressions
    "982238f0002b496ab89e248fbcdeb35218d89754",  # Explicit subscription format expectation and validated response
    "8d1d3c9c06531734914c8545b81ea3d56af26daa",  # Persisted subscription format preference and refresh admission
    "d7f834d1a35db6376ca50abb98dbf8a5d26c4d88",  # Request-local subscription body bounds and redacted HTTP errors
    "73ba4023a8337b4e2b5f3f0452934b97b312ce1e",  # Atomic structured subscription parsing and aggregate Auto Select limits
    "c3fb54c53b35a856cca602780dd25497271b6d17",  # Bounded HTTP cancellation and transport ownership
    "e62956a936a6f2aa4d6d91ae4f297e10ad605b79",  # Subscription redirect privacy and fixed-label Auto Select diagnostics
    "65114c7d39e2df2b668d977f68b9c7cb387f4d87",  # Auto Select refresh retention and local/HTTP parsing parity
    "086d537f6a90de28e03787a500a5a3326432ea1a",  # Read-only Auto Select details and profile card admission
    "a0399e56d0bde9dca7ea9d1a64ce443cbfecc042",  # Exact Parcelable caller replay for Auto Select UI
    "87702bada1f1e42ead792caa074257f035188508",  # Session-bound Auto Select observations and read-only active profile identity
    "8a7ccf62db977a85641b1fb7e549a4b367f7bea9",  # Auto Select dashboard observations and independent manual probes
    "f15fb49396bd51a2251b1560ef4c4bb43227e0a6",  # Exact reviewed-source comparison for URL-test relocation audit
    "ed4690c45d0272f85f0328eb06d6d444c0c2148d",  # Auto Select topology restrictions and portable export guard
    "737c45dcbb6e2095794fec5230dcc067e9c65b5a",  # Auto Select import and restore admission
    "ded0fe043671a63a386a987ee239444ad0d645ee",  # Exact Parcelable caller replay for Auto Select import
    "2cec3095271b671695ce50cde2459aa15faf31c7",  # Transactional undo validation and managed strategy regressions
    "18fcd4aecba98e16aeab15b0a88a8a47f379c2bf",  # Force Resolve compatibility and exact undo UI replay
    "0f049007f88b54ee6f2000e987894e06f4978429",  # Pin VPN and ROOT to NF Core with explicit gRPC authority
    "8355cc9bd83e58203e805e20464d7e3d4def6bda",  # Preserve Xray gRPC authority independently from Reality SNI and reject unsupported modes
    "8ccbb16cc283b232dce84fcf04d2039ca28c2921",  # Bound decompressed profile archives and cover Happ subscription and native regressions
    "497a356bfe3b07a10fd5348d3f51fe63245e9cfe",  # Replay exact ZIP caller delta and test archive budget boundaries
    "5c0b45540fcb9a743da5d89236b44f9aff0560ea",  # Report subscription topology and warn about retained loopback profiles after commit
    "00838cd8b6b6f8ad1051f40ce69f258d02a1c424",  # Keep local endpoints out of force resolution and redact lookup failures
    "ec271a3826be392084eb22ec013f4dfd8c3c1f0d",  # Isolate dormant user groups in Room v8 and verify additive migration and rollback
    "718b64d192589aa4f65643ed8e830c0a73b1c040",  # Validate versioned user policies, member references and physical eligibility separately from provider imports
    "182a50d6e7f2408ecba01c3341bbc4afc49f9b39",  # Stage transactional selections and reconcile opt-in additions from admitted subscription inserts
    "9a9fc0aeda1da7dce6f5ee3e62f2b5b666a088b5",  # Fence user selection storage and preserve detached references during backup rollback
    "9016b0744853aa4135103c3f5452a920a3441ab0",  # Guard sampling budgets and document the dormant model and 6J runtime boundary
    "f40b192bdc95dcdaefaf450c784bcde076954b64",  # Bind local Auto Select owners to persistent proxy identities in Room v9
    "3bdcb88456c1cb3caed38ff5fb10d10255f4ec45",  # Render checked provider and user plans together and invalidate stale service sessions
    "562700981a21875d95aea3ccc2738db261505bde",  # Check both Kotlin plan adapters against NF Core and replay the reviewed read-only UI guard
    "c6892cb16c9a0f77ef06d1e27caa2feee3857e66",  # Credit logical VPN and bundled ROOT routes and guard legacy backup replacement
    "03f00cc4a614deb109620012c7d77652d6c657fd",  # Reconcile mixed refreshes per owner and require fresh candidate receipts for explicit edits
    "b13bb6c874ab3af442f389ca0909c9b2e6468795",  # Reuse successful session validation across traffic, latency and unrelated Room writes
    "aeded5e643cd3ab8b475361ba7f56d40e9244c45",  # Exercise mixed refresh, confirmation races, Room projections and 60 native configurations
    "2e308018a66fc8f017102e5eb556b93522419893",  # Check cancellation and session ownership before acting on conflated invalidations
    "a4ed0971cc099e13c77619f5cf1ccdda345d4d9a",  # Persist local selection names in Room 10 and commit reviewed membership and policy together
    "b81d21d00e58033e84e006483a6b0d276c7b22d1",  # Open the protected Material Auto Select editor, preserve provider details and guard deletion and backup
    "78ba11e24303db7d85d0d1e710165477251e0174",  # Connect handheld and subscription menus, test the editor and replay the exact profile menu delta
    "6bc1197c61c870e30cfacbe716ee490864a6a6e3",  # Add versioned linked backups, validate owner graphs and restore in two transactional phases
    "cf72e8af3eb908fee365d28ace1dfa2c4bb955cd",  # Duplicate and move local selections under profile fences and scope candidate conflicts
    "63f21dbb323d0b8c9cedd3c02c1538b0c7c9cc52",  # Bound single profile and WireGuard streams before parsing
    "21ef5425327cee5ad4009394933dd804afb4f91e",  # Refresh visible logical traffic from VPN ledger and ROOT credits and replay bounded file import
    "275e927f54d0d33ee80246b0529452e5f68258c4",  # Exercise portable selection graphs, ID remapping and restored Kotlin plans against NF Core
    "01d2bd13dbf013345200b16673d6ba64ec7354a2",  # Pin VPN and ROOT to the verified public server dialer
    "40a8dcbfcde79635554644628d6540d12587075a",  # Admit compatible subscription domains and scope only automatic physical transports
    "db29bc686c8f2a83ec97976ba4fcfef8bde48f06",  # Exercise seven domain transports after backup restore in all 20 strategy and service combinations
    "f66cd6dfdff5bf3ad1b7edf3526088a420cc9b2f",  # Require native scope rejection across all seven transports and document device verification
    "6eb4319e9738ff6f7de45b97bdafeb90a6bf6f03",  # Create guarded local Auto Select from committed initial subscription rows
    "46555622f11d45c3ab418c135f71f993bee123c1",  # Offer optional creation at import, remember consent settings and explain editor validation errors
    "a0c216679830cc6496b674692acb5e796378cdd9",  # Exercise subscription import, selection defaults, restore, runtime and editor feedback
    "4bf776a8da56bebb816d11837cbcf089c23efd40",  # Share automatic admission across initial import and refresh and require TCP for observers
    "82df1b91435c99fa3b09c9697a576aa3ee94734a",  # Version local subscription policy and general owner UUID without changing Room or shared links
    "fef9eaf20c18c9b48bc30dae66f225e63e514200",  # Reconcile general selections and guarded loopback cleanup inside initial and refresh transactions
    "d353cf84df739c0a8488ecccc9594722ea286832",  # Project linked selections onto their source tabs and keep physical storage IDs for operations
    "256d7bb7fa47ac3114ddb0af02d427c8d0a76edb",  # Expose global and per-subscription policy and cleanup settings in English and Russian
    "5f9a72077c11b4356a50ff9643cddcd4c2008fb1",  # Cover subscription cleanup, 27-row import, projection, owner identity and backup policy
    "4f3106bd4f1433b948fec8f8ef8aec1e47c62fdc",  # Protect hidden storage, preserve search ordering and support explicit general creation and TV preferences
    "2c7eb8ed6cf32d86e95ac643652beebf4aed35ff",  # Replay exact profile projection deltas in the Parcelable caller audit
    "4871887b4c56ff8e308e6cda52de17e6e27c9322",  # Publish cleanup results in the existing lifecycle-aware refresh summary
    "a99206c434b11196e8812cb89618dc552c8a1b5c",  # Preserve local overrides on cleanup and retry, enforce global disable and extend TV settings
    "2aa0c0b70f4a4d52eea736768ff3bf18fa3db27e",  # Read linked owners and source rows atomically and discard stale list publications
    "0efbebdd8be8e5ef0b02cf30f202ea24d4506b60",  # Scope owner validation to source, retain retry reasons and report effective import and cleanup decisions
    "c9d6c9ec19adbbe0f10d35b625b8793d4ed95cae",  # Keep transactional projection and owner DAO access inside UserAutoSelectStore
    "76a1e0a4dc6b0c9f1f859fe405a74cb398de5b8b",  # Recover fully missing automatic membership without replacing the logical owner or manual choices
    "e23927dcfa7d69b589048cb7a775992a3c20ddd1",  # Exercise parsed multi-source subscriptions, rollback, cleanup and backup through Room on Robolectric
    "88cb93759529a17d3fb5bf2e3ab207b9b5141260",  # Preserve distinct Xray groups and source-local tag identity through deduplication and refresh
    "c1fde227a2b4c959c8f1dfdaf00f4f216e75c4b4",  # Decouple guarded loopback cleanup from creation and resolve same-source users after refresh
    "2dcd4e578fbae7440f50bc473d718a210639b051",  # Display effective creation and cleanup preferences and preserve explicit refusals
    "819cacd3b6f34c8ca2a6c141b23266160ffc1828",  # Keep same-tag document identities when provider endpoints trade places
    "d9f148d6f6f5989b7f19bdf35e1fe64774aebdb8",  # Exercise three providers through ten Room refreshes and document subscription boundaries
    "290b6e9f4f246a96035d36f3f2082540ee0442d7",  # Classify provider admission failures without exposing configuration values
    "aa4d9f1da726c65b70945eff83212e5e717d9cc2",  # Inspect bounded subscription envelopes consistently and report actual response capabilities
    "357f593740eba80699be6b410a9e8192e07faafb",  # Verify wrapped subscription content and independent three five and one document sources in Room
    "b1376d39eff804de40a2b05f393eaf518bc2ef49",  # Cover ambiguous JSON errors, observer spelling and ordered cost rules
    "5d7465e847f076e07579350cd201ff561594abe2",  # Document subscription delivery contracts, compatibility boundaries and evidence for 7B.1
    "a9ec7639bda6c7e73b9fa91f1c492b416678377e",  # Type checked selection plans, normalize Observatory URLs and guard provider refresh identity
    "51fefcc7dfdb93347e7fe4981448b4152536de13",  # Exercise canonical observer round trips, atomic failures and 19 persisted definitions
    "ce74825dabf90f8908d79954ed89732bebefc60c",  # Verify mixed member rotations and document compatibility and future contracts
    "8568cbf5a5a3f4244252d98107ab344b39b0833d",  # Bind native weighted Auto Select definitions to original tags and verify both strategies across five modes
    "f203f7868ed42e36819385e416e3b2fb96f3f5ec",  # Admit single-endpoint VLESS XHTTP over HTTP/2 in validated selections and exercise managed fixtures
    "60facb505b10279d00560c03d6c59545f3ecbda3",  # Count incompatible XHTTP definitions and select mixed members from a consistent snapshot
    "cfc66b77009e59ba715e8bff416f271b7d10b4c7",  # Review independent Xray groups before initial import and keep refresh strict
    "e7f119f0f12d427267c265d38b700cc8d8a18e52",  # Exercise selective QR import, aggregate limits, content acquisition and Room rollback
    "5b08f4eaa056c4d0a202125bc232075c8c7b6820",  # Exercise content cancellation with a checked JVM log sink instead of Android JNI
    "d137f1371b11ba2df0c0a74959d75c4ea2d310ec",  # Replay exact reviewed ConfigurationFragment delta in Parcelable audit
    "9b111296490b8dd4ec964b28d6ca1a42fa155e81",  # Protect subscription diagnostics and advance stable upgrade metadata to 1.0.2 (1017)
    "8a542388c92cf6564301cb6c5879efd40f120d22",  # Replay exact import logging patch in fragment layout audit
    "dd70845d0d973f2829ad16381fe092ede3cb95b1",  # Check exact reviewed redactor and regression against relocation baseline
    "10bc9d726df82036844fa1a94854e9d365144e16",  # Exercise published Room 6 upgrade and legacy subscription backup restore
    "710939e0320c0573a3875d70348ae74197b7957f",  # Document 1.0.2 audit, upgrade checks, device acceptance and bilingual release notes
    "00db9671db497ece3d400f3cbab6241aaddc0e95",  # Pin exact Android Parcel upgrade fixture in Kryo helper audit
    "816fc5abd6dc3e48860969451e6cd1e4ec037c6b",  # Delete verified subscription-owned general selection with its source under one dependency fence
)


# Review narrowly: a commit may contain unrelated runtime changes. Only the
# listed, byte-exact paths are admitted; all other paths remain visible.
SCOPED_COMMITS = (
    ("2c3d4b02fc9f8e0b469ef86b87368d54f0bb1824", ("app/build.gradle.kts",)),
    ("2aadc3cb4e88b6d3a16c72e87ec9152825eddf58", ("app/build.gradle.kts",)),
    ("5a9f48fb6b1786e947eaeb5a1eb713e09e60b308", ("app/build.gradle.kts",)),
    ("35288b20b02cf73f692764418e20bea46bce46ad", ("app/build.gradle.kts",)),
    ("33d1223c472b65e785a0dc7d595bd9b208d9b31a", ("app/src/main/AndroidManifest.xml",)),
    ("e924766c3c37892636e89d007d1a091d5a40dbf3", ("app/build.gradle.kts",)),
    ("f74b1c9d77725018e4dcf90d95c0c203025690d1", ("app/src/main/java/com/niefigger/hub/bg/ProcessRuntimeState.kt", "app/src/main/java/com/niefigger/hub/bg/ServiceResourceCleanup.kt", "app/src/main/java/com/niefigger/hub/bg/ServiceSessionLifecycle.kt")),
    ("b7f27ba30015d3b23074b0d30e1c4e4aaa0d269f", ("app/src/main/java/com/niefigger/hub/bg/BaseService.kt", "app/src/main/java/com/niefigger/hub/bg/ServiceResourceCleanup.kt", "app/src/main/java/com/niefigger/hub/bg/ServiceSessionLifecycle.kt")),
    ("a0eb447be29ea6a516cb013c34db3bcb50299b16", ("app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java", "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt")),
    ("6fc0b5f5e0828043472ee937365f715397f00ae1", ("app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java", "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt")),
    ("ac1e2aa7654b04e3e81d9a741a36c702f82f22f2", ("app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java", "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt")),
    ("c7ae7dd2eea74b2d1420af9efcf098c2d44f2b84", ("app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java", "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt")),
    ("726ff8f7227813c5387aa484d5e2ac6f8873425b", ("app/src/main/java/com/niefigger/hub/database/ProxyEntity.kt",)),
    ("cb65e7561af4b4cad9e9fa1598b60e596601f9be", ("app/src/main/java/com/niefigger/hub/fmt/ManagedProtocolOptions.kt", "app/src/main/java/com/niefigger/hub/fmt/config/ConfigBean.java", "app/src/main/java/com/niefigger/hub/subscription/parse/SubscriptionFormatParser.kt", "app/src/main/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParser.kt")),
    ("2202d45588263a66aa8965ab0758900d7b79c985", ("app/src/main/java/com/niefigger/hub/fmt/ManagedProtocolOptions.kt", "app/src/main/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParser.kt")),
    ("fcde349566e0c34a715762ff397246cbcb011e7b", ("app/src/main/java/com/niefigger/hub/fmt/ManagedProtocolOptions.kt",)),
    ("a29c304aa23a538179a3b7a563fdf788fbe607e9", ("app/src/main/java/com/niefigger/hub/NativeInterface.kt",)),
    ("f74b1c9d77725018e4dcf90d95c0c203025690d1", ("app/src/main/java/com/niefigger/hub/NativeInterface.kt",)),
    ("b7f27ba30015d3b23074b0d30e1c4e4aaa0d269f", ("app/src/main/java/com/niefigger/hub/bg/proto/TestInstance.kt",)),
    ("a0eb447be29ea6a516cb013c34db3bcb50299b16", ("app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt", "app/src/main/java/com/niefigger/hub/fmt/v2ray/XrayJsonExport.kt")),
    ("9fde5cae9b9bc5dd6fde57db72f274a618c0a8bc", ("app/src/main/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParser.kt",)),
    ("6fc0b5f5e0828043472ee937365f715397f00ae1", ("app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt",)),
    ("ac1e2aa7654b04e3e81d9a741a36c702f82f22f2", ("app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt",)),
    ("c7ae7dd2eea74b2d1420af9efcf098c2d44f2b84", ("app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt",)),
    ("e79b01a98abfb4247f01dc1c9ec73a007a09b10f", ("app/src/main/java/com/niefigger/hub/config/wireguard/WarpConfExporter.kt",)),
    ("a1303f04ca26e07578352b9bc3f52b20694b3ffe", ("app/src/main/java/com/niefigger/hub/fmt/ConfigBuilder.kt", "app/src/main/java/com/niefigger/hub/fmt/ManagedProtocolOptions.kt", "app/src/main/java/com/niefigger/hub/fmt/config/ConfigBean.java", "app/src/main/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParser.kt", "app/src/main/java/com/niefigger/hub/ui/compose/CustomConfigProfileScreen.kt")),
    ("726ff8f7227813c5387aa484d5e2ac6f8873425b", ("app/src/main/java/com/niefigger/hub/fmt/internal/AutoSelectAdmission.kt",)),
    ("bea0b38acc25aabf74e61cfcecfe49bb0e470792", ("app/src/main/java/com/niefigger/hub/fmt/ConfigBuilder.kt",)),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/util/logging/Logs.kt",)),
    ("33d1223c472b65e785a0dc7d595bd9b208d9b31a", ("app/src/main/java/com/niefigger/hub/ui/GroupSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/RouteProfilesActivity.kt", "app/src/main/java/com/niefigger/hub/ui/RouteSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/ProfileSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/ThemedActivity.kt", "app/src/main/java/com/niefigger/hub/ui/compose/SettingsViewModel.kt")),
    ("306f1e863789e9c145f03fccebe0fd2f1a202306", (".github/workflows/nf-persistent-dns-app.yml",)),
    ("cb65e7561af4b4cad9e9fa1598b60e596601f9be", (".github/workflows/nf-core-migration.yml",)),
    ("f74b1c9d77725018e4dcf90d95c0c203025690d1", (".github/workflows/nf-core-migration.yml",)),
    ("9fde5cae9b9bc5dd6fde57db72f274a618c0a8bc", ("app/src/main/java/com/niefigger/hub/fmt/ProxyChainTransportDescription.kt", "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt", "app/src/main/res/values/strings.xml", "app/src/main/res/values-ru/strings.xml")),
    ("6fc0b5f5e0828043472ee937365f715397f00ae1", ("app/src/main/java/com/niefigger/hub/fmt/ProxyChainTransportDescription.kt", "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt", "app/src/main/res/values/strings.xml", "app/src/main/res/values-ru/strings.xml")),
    ("ac1e2aa7654b04e3e81d9a741a36c702f82f22f2", ("app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt", "app/src/main/res/values/strings.xml", "app/src/main/res/values-ru/strings.xml")),
    ("c7ae7dd2eea74b2d1420af9efcf098c2d44f2b84", ("app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt", "app/src/main/res/values/strings.xml", "app/src/main/res/values-ru/strings.xml")),
    ("e79b01a98abfb4247f01dc1c9ec73a007a09b10f", ("app/src/main/java/com/niefigger/hub/config/wireguard/WarpStructuredExporter.kt",)),
    ("a4887cfc4145451d2767876b801de006d87bf212", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpScreen.kt",)),
    ("1e8f398a574607415b7c45da6618ed9c055f2211", (".github/workflows/preview.yml",)),
    ("35288b20b02cf73f692764418e20bea46bce46ad", (".github/workflows/preview.yml",)),
    ("a1303f04ca26e07578352b9bc3f52b20694b3ffe", ("app/src/main/java/com/niefigger/hub/fmt/ProxyChainTransportDescription.kt",)),
    ("69339e7cd63198297abb1ef2f9b455a7de21618c", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpScreen.kt",)),
    ("f5aae9074a26ebb7e3f9f05e5a9d17ed652644d5", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpScreen.kt", "app/src/main/java/com/niefigger/hub/ui/NativeSettingsFragment.kt")),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpScreen.kt", "app/src/main/java/com/niefigger/hub/ui/NativeSettingsFragment.kt", "app/src/main/java/com/niefigger/hub/ui/MainActivity.kt", "app/src/main/java/com/niefigger/hub/ui/LogcatFragment.kt")),
    ("33d1223c472b65e785a0dc7d595bd9b208d9b31a", ("app/src/main/java/com/niefigger/hub/ui/NativeSettingsFragment.kt", "app/src/main/java/com/niefigger/hub/ui/MainActivity.kt", "app/src/main/java/com/niefigger/hub/ui/LogcatFragment.kt", "app/src/main/java/com/niefigger/hub/ui/profile/ConfigEditActivity.kt")),
    ("e79b01a98abfb4247f01dc1c9ec73a007a09b10f", ("app/src/main/java/com/niefigger/hub/generator/warp/WarpGenerator.kt",)),
    ("a5281a29cb178260c15c85d856255f6459c38579", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt",)),
    ("8d06651040022f6a0b3952bfec752537744ae0e1", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt",)),
    ("a4887cfc4145451d2767876b801de006d87bf212", ("app/src/main/java/com/niefigger/hub/ui/NativeWarpFragment.kt",)),
    ("eedf5217e3dd0abd3be845d935bd6d23faeefddb", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt",)),
    ("3691406ee70d56613c838c62497d03b87e6b8bf7", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt",)),
    ("1df175c54f12fe9b15dda043290f6e40909731d1", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt",)),
    ("726ff8f7227813c5387aa484d5e2ac6f8873425b", ("app/src/main/java/com/niefigger/hub/fmt/PortableChainBundle.kt",)),
    ("f5aae9074a26ebb7e3f9f05e5a9d17ed652644d5", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt", "app/src/main/java/com/niefigger/hub/ui/NativeWarpFragment.kt")),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt", "app/src/main/java/com/niefigger/hub/ui/NativeWarpFragment.kt")),
    ("33d1223c472b65e785a0dc7d595bd9b208d9b31a", ("app/src/main/java/com/niefigger/hub/ui/DnsRulesActivity.kt",)),
    ("a29c304aa23a538179a3b7a563fdf788fbe607e9", ("libcore/platform_box.go",)),
    ("f74b1c9d77725018e4dcf90d95c0c203025690d1", ("libcore/box.go", "libcore/platform_box.go")),
    ("ef1d0acd18e8c7d34d15997d6663863efff2b76a", ("libcore/box.go",)),
    ("cb65e7561af4b4cad9e9fa1598b60e596601f9be", ("buildScript/lib/core/get_source_env.sh",)),
    ("53ddacf738e4d8e5e28d03ef8a59d1991c4f5681", ("buildScript/lib/core/get_source_env.sh",)),
    ("2202d45588263a66aa8965ab0758900d7b79c985", ("buildScript/lib/core/get_source_env.sh",)),
    ("442303b155b394b42f67d4c03a3e31fdd01745c4", ("buildScript/lib/core/get_source_env.sh",)),
    ("556b39751ab22489623b2a00efee41779b4cb737", ("buildScript/lib/core/get_source_env.sh",)),
    ("b9dabef3e8654d264d8cc365143881de53369a99", ("buildScript/lib/core/get_source_env.sh",)),
    ("c2d82fd79e009a48917fef9de548354384171ac7", ("buildScript/lib/core/get_source_env.sh",)),
    ("a29c304aa23a538179a3b7a563fdf788fbe607e9", ("buildScript/lib/core/get_source_env.sh",)),
    ("49e9aa0fb7f60fcbb538142c6d60340d592ee5c8", ("buildScript/lib/core/get_source_env.sh",)),
    ("3a8c8af01e86331284b03fc76c42dfe9f7e4338d", ("buildScript/lib/core/get_source_env.sh",)),
    ("8a3bcb634b6c595ad8a9cc0beca2bdcaba5c5ac2", ("buildScript/lib/core/get_source_env.sh",)),
    ("40c220637d3df455ffcf3560a8be0c2eed758d5a", ("buildScript/lib/core/get_source_env.sh",)),
    ("c20e6a31080deafc6e8e927a180bfe5adc734a61", ("buildScript/lib/core/get_source_env.sh",)),
    ("ac2893cadb4e26bf32b0a70adb87e758c7a7c19f", ("buildScript/lib/core/get_source_env.sh",)),
    ("5f7ea4e202c1a9e90cbaf6d495c9c2b1e04a881f", ("buildScript/lib/core/get_source_env.sh",)),
    ("faabd8de39b00e617a7aa97cb8e2497559bfa5d1", ("buildScript/lib/core/get_source_env.sh",)),
    ("b92e8215127429372ed4466e0b64c58392fd2f52", ("buildScript/lib/core/get_source_env.sh",)),
    ("19db8a49ca619e3a4b243de2f22048dacb248377", ("buildScript/lib/core/get_source_env.sh",)),
    ("6fc0b5f5e0828043472ee937365f715397f00ae1", ("buildScript/lib/core/get_source_env.sh",)),
    ("b51653c2dc87750489e9c5ca6e065c3e04e97b4f", ("buildScript/lib/core/get_source_env.sh",)),
    ("ac1e2aa7654b04e3e81d9a741a36c702f82f22f2", ("buildScript/lib/core/get_source_env.sh",)),
    ("c7ae7dd2eea74b2d1420af9efcf098c2d44f2b84", ("buildScript/lib/core/get_source_env.sh",)),
    ("309047a7136055cf4700c0ff977cadc0b723ed16", ("buildScript/lib/core/get_source_env.sh",)),
    ("4768d8f56a64a45fe87b8e4dcaa914b39a109f70", ("buildScript/lib/core/get_source_env.sh",)),
    ("a4a02f40c1c9602db1956664138b3678ea7e5533", ("buildScript/lib/core/get_source_env.sh",)),
    ("ac5591faa295487dd2fb009a0ca5305198058dd9", ("buildScript/lib/core/get_source_env.sh",)),
    ("d324768b643ab992ce6de6d1dd0a37df1a321d20", ("buildScript/lib/core/get_source_env.sh",)),
    ("ef1d0acd18e8c7d34d15997d6663863efff2b76a", ("buildScript/lib/core/get_source_env.sh",)),
    ("a5281a29cb178260c15c85d856255f6459c38579", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("8d06651040022f6a0b3952bfec752537744ae0e1", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("30b71de8cbc8f22d23ab949d675ecc3ff3909e4d", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("eedf5217e3dd0abd3be845d935bd6d23faeefddb", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("3691406ee70d56613c838c62497d03b87e6b8bf7", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("1df175c54f12fe9b15dda043290f6e40909731d1", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("78f903406cde61443777f064a77d45a7d3bdad9b", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("340478c0c8fc78979462d0b8f480c9e612ebfc40", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("cc162e75cd67c9c54d029433af5f73fe4170f59f", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("a1303f04ca26e07578352b9bc3f52b20694b3ffe", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("ee347cdf71b18c85f1cf9a9f8c923dacb47ab253", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("f5aae9074a26ebb7e3f9f05e5a9d17ed652644d5", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt",)),
    ("33d1223c472b65e785a0dc7d595bd9b208d9b31a", ("app/src/main/java/com/niefigger/hub/ui/SettingsFragment.kt",)),
    ("f74b1c9d77725018e4dcf90d95c0c203025690d1", ("libcore/hub.go",)),
    ("cb65e7561af4b4cad9e9fa1598b60e596601f9be", ("libcore/build.sh",)),
    ("0d5816b13682d01c69ee8017b18de11b2df0362f", (".github/workflows/native-build.yml",)),
    ("d36d50d1f9365a921333b7ce84a90e4565c522b7", ("buildScript/test/audit_architecture.py",)),
    ("a5281a29cb178260c15c85d856255f6459c38579", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("9e7641ae4858ec646e3d6f8da66e55c36a867404", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("30b71de8cbc8f22d23ab949d675ecc3ff3909e4d", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("eedf5217e3dd0abd3be845d935bd6d23faeefddb", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("3691406ee70d56613c838c62497d03b87e6b8bf7", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("1df175c54f12fe9b15dda043290f6e40909731d1", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("78f903406cde61443777f064a77d45a7d3bdad9b", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("340478c0c8fc78979462d0b8f480c9e612ebfc40", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("cc162e75cd67c9c54d029433af5f73fe4170f59f", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("ee347cdf71b18c85f1cf9a9f8c923dacb47ab253", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("f5aae9074a26ebb7e3f9f05e5a9d17ed652644d5", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("e79b01a98abfb4247f01dc1c9ec73a007a09b10f", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt",)),
    ("69339e7cd63198297abb1ef2f9b455a7de21618c", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt",)),
    ("f5aae9074a26ebb7e3f9f05e5a9d17ed652644d5", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt",)),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt",)),
    ("6bdda37fead70dc8c91c82ae1a2e1094ac4bd6ea", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt",)),
    ("e79b01a98abfb4247f01dc1c9ec73a007a09b10f", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/AndroidWarpViewModel.kt",)),
    ("f5aae9074a26ebb7e3f9f05e5a9d17ed652644d5", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/AndroidWarpViewModel.kt",)),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/AndroidWarpViewModel.kt",)),
    ("6bdda37fead70dc8c91c82ae1a2e1094ac4bd6ea", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/AndroidWarpViewModel.kt",)),
    ("d7311c17ea2542ac25db40d61fc13d6937fe59bf", ("app/src/test/java/com/niefigger/hub/generator/proton/ProtonScreenStateTest.kt",)),
    ("9e7641ae4858ec646e3d6f8da66e55c36a867404", ("app/src/test/java/com/niefigger/hub/generator/proton/ProtonScreenStateTest.kt",)),
    ("30b71de8cbc8f22d23ab949d675ecc3ff3909e4d", ("app/src/test/java/com/niefigger/hub/generator/proton/ProtonScreenStateTest.kt",)),
    ("cc162e75cd67c9c54d029433af5f73fe4170f59f", ("app/src/test/java/com/niefigger/hub/generator/proton/ProtonScreenStateTest.kt",)),
    ("e3b98bb6ebfa27036299916558b5058811eee25a", ("app/src/test/java/com/niefigger/hub/generator/proton/ProtonScreenStateTest.kt",)),
    ("03df5f15fcbaa797f7f9f7952fd84bf61564ef59", ("app/src/test/java/com/niefigger/hub/generator/warp/WarpViewModelTest.kt",)),
    ("d4284ff768c337f20f4ce9a780777c378046bd3b", ("app/src/test/java/com/niefigger/hub/generator/warp/WarpViewModelTest.kt",)),
    ("69339e7cd63198297abb1ef2f9b455a7de21618c", ("app/src/test/java/com/niefigger/hub/generator/warp/WarpViewModelTest.kt",)),
    ("30b71de8cbc8f22d23ab949d675ecc3ff3909e4d", ("app/src/main/java/com/niefigger/hub/config/wireguard/ProtonStructuredExporter.kt",)),
    ("a5281a29cb178260c15c85d856255f6459c38579", ("app/src/main/java/com/niefigger/hub/config/wireguard/proton/ProtonImport.kt",)),
    ("8d06651040022f6a0b3952bfec752537744ae0e1", ("app/src/main/java/com/niefigger/hub/data/profile/GeneratedWireGuardImport.kt",)),
    ("a4887cfc4145451d2767876b801de006d87bf212", ("app/src/main/java/com/niefigger/hub/data/profile/GeneratedWireGuardImport.kt",)),
    ("a1303f04ca26e07578352b9bc3f52b20694b3ffe", ("app/src/main/java/com/niefigger/hub/data/profile/GeneratedWireGuardImport.kt",)),
    ("2aadc3cb4e88b6d3a16c72e87ec9152825eddf58", ("app/src/main/java/com/niefigger/hub/generator/warp/WarpRegistration.kt",)),
    ("2aadc3cb4e88b6d3a16c72e87ec9152825eddf58", ("app/src/main/java/com/niefigger/hub/generator/warp/WarpApi.kt",)),
    ("5a9f48fb6b1786e947eaeb5a1eb713e09e60b308", ("app/src/main/java/com/niefigger/hub/generator/warp/WarpApi.kt",)),
    ("5c7214f01ec2044d6804c7c98bbc98d7c2165f48", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("a0eb447be29ea6a516cb013c34db3bcb50299b16", ("app/src/main/java/com/niefigger/hub/SingBoxOptions.java", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardFmt.kt")),
    ("6fc0b5f5e0828043472ee937365f715397f00ae1", ("app/src/main/java/com/niefigger/hub/SingBoxOptions.java", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardFmt.kt")),
    ("ac1e2aa7654b04e3e81d9a741a36c702f82f22f2", ("app/src/main/java/com/niefigger/hub/SingBoxOptions.java", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardFmt.kt")),
    ("c7ae7dd2eea74b2d1420af9efcf098c2d44f2b84", ("app/src/main/java/com/niefigger/hub/SingBoxOptions.java", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardFmt.kt")),
    ("cb65e7561af4b4cad9e9fa1598b60e596601f9be", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt",)),
    ("2202d45588263a66aa8965ab0758900d7b79c985", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt",)),
    ("442303b155b394b42f67d4c03a3e31fdd01745c4", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt",)),
    ("a1303f04ca26e07578352b9bc3f52b20694b3ffe", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt",)),
    ("726ff8f7227813c5387aa484d5e2ac6f8873425b", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt",)),
    # S11 stable promotion, S14 compatibility cleanup and S16 notification permission.
    ("da675e04e4626c871f935688d07baacea948ff85", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt", "buildScript/lib/core/get_source_env.sh")),
    ("4df45b136e9cad910807e47b0779a61e13ee2ed7", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt", "app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt")),
    ("79fe8e55ecec3c5220b37e4db84620400ed7cc59", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt", "app/src/main/java/com/niefigger/hub/generator/warp/WarpPresets.kt")),
    ("a4974e17f6779f3db3369d017aea47d3b724c212", ("app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt",)),
    ("1afa823e23efaa072f80c69a51692a6449f5238d", ("app/src/main/java/com/niefigger/hub/SingBoxOptions.java", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardFmt.kt", "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt")),
    ("73569064279a119255a6828951093d4666a25a49", (".github/workflows/preview.yml", "app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt")),
    ("80ebbe4e31b7e24ec6fd4a122700c4dfa0579a3f", ("app/src/main/java/com/niefigger/hub/config/wireguard/WarpConfExporter.kt", "app/src/main/java/com/niefigger/hub/generator/warp/WarpGenerator.kt", "app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpScreen.kt", "app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt", "app/src/test/java/com/niefigger/hub/generator/warp/WarpExportTest.kt")),
    ("ac98590046f04cfd8c334229675d0e52c0630e00", ("app/src/test/java/com/niefigger/hub/generator/warp/WarpExportTest.kt",)),
    ("791eeed57caf8bb2870638a2451267e459b4db03", ("app/src/test/java/com/niefigger/hub/generator/warp/WarpExportTest.kt",)),
    ("0a4d64af71aa35b283caae3b311cfc01d9a2a62f", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpViewModel.kt",)),
    ("da610235d2df67d42d1a2a2b469368398470e342", ("app/src/main/java/com/niefigger/hub/ui/generator/warp/WarpScreen.kt",)),
    ("5183f81a459b43ca5c94b4298d675c7c32dfcb87", ("app/src/test/java/com/niefigger/hub/generator/warp/WarpViewModelTest.kt",)),
    ("cbf5bfaadbc84110c6716a316f21c1660b7195ec", ("buildScript/lib/core/get_source_env.sh",)),
    ("fa7ea87851f3dbb99e8f6b4f0b15dba997d30abc", ("buildScript/lib/core/get_source_env.sh",)),
    ("7d3adc581a36416c36f1e1f3705ed9da57e04679", (".github/workflows/preview.yml", "app/src/main/AndroidManifest.xml", "app/src/main/java/com/niefigger/hub/proxy/anytls/AnyTLSSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/proxy/config/ConfigSettingActivity.kt", "app/src/main/java/com/niefigger/hub/proxy/shadowtls/ShadowTLSSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt", "app/src/main/java/com/niefigger/hub/ui/NativeWarpFragment.kt", "app/src/main/java/com/niefigger/hub/ui/compose/SimpleProxyScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/VlessProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/generator/common/GeneratorComponents.kt", "app/src/main/java/com/niefigger/hub/ui/profile/ChainSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/ConfigEditActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/HysteriaSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/MieruSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/NaiveSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/ProfileSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/SSHSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/ShadowsocksSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/SocksSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/StandardV2RaySettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/TrojanGoSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/TuicSettingsActivity.kt", "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/main/res/layout/layout_config_settings.xml")),
    ("67ae0705ffcccbbbb610e2e351bc5931a4509da2", ("app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt", "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java", "app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreen.kt", "app/src/main/java/com/niefigger/hub/ui/generator/proton/ProtonScreenState.kt", "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardSettingsActivity.kt", "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt", "app/src/test/java/com/niefigger/hub/generator/proton/ProtonScreenStateTest.kt")),
    ("4b2bedc5401f004d13346d537fbc6a6fd2236e87", ("app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionJsonParserTest.kt",)),
    ("fc71e9981b948de28ddf0684920409ee6405ba3a", ("app/src/main/java/com/niefigger/hub/bg/ServiceNotification.kt",)),
    ("10f8087674c1c9b671492f6dba6840eb854a90ea", ("app/src/main/java/com/niefigger/hub/bg/SubscriptionUpdater.kt", "app/src/main/AndroidManifest.xml", "app/src/main/java/com/niefigger/hub/ui/ConfigurationFragment.kt")),
    ("ab4e49a33c2feb53c7f21ecff9d97d34f8bf51d0", ("buildScript/test/audit_architecture.py",)),
    ("3878e94568efb98f2ea1d2cf6e4f67183dee1d6a", ("app/src/main/java/com/niefigger/hub/database/preference/PreferenceStoreObservers.kt", "app/src/main/java/com/niefigger/hub/ui/ServiceControlActivity.kt", "app/src/main/java/com/niefigger/hub/ui/compose/GroupCard.kt", "app/src/main/java/com/niefigger/hub/ui/compose/GroupEditor.kt", "app/src/main/java/com/niefigger/hub/ui/compose/MieruProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/NaiveProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/ProfileHeader.kt", "app/src/main/java/com/niefigger/hub/ui/compose/QuicProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/SimpleProxyScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/SshProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/TlsProxyScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/TrojanGoProfileScreen.kt", "app/src/main/java/com/niefigger/hub/ui/compose/VlessProfileScreen.kt", "app/src/main/res/values-ru/strings.xml", "app/src/main/res/values/strings.xml")),
    ("35f8d6b0fe8b4a9e4ad20bbe3d422219e3b79290", ("app/build.gradle.kts", "buildScript/test/transport-jvm/build.gradle.kts", "buildScript/test/audit_parent_layout.py")),
    ("7a6ad2993e42a7f4194277de20744e7e71e5c955", ("app/src/main/java/com/niefigger/hub/SingBoxOptions.java",)),
    ("0c9c4d217f1fe0b18157e8fbc5e25c8eacfc007f", ("app/build.gradle.kts", "app/src/main/java/com/niefigger/hub/fmt/internal/AutoSelectValidator.kt", ".github/workflows/native-build.yml", "app/src/test/java/com/niefigger/hub/subscription/parse/AutoSelectValidationTest.kt", "app/src/test/java/com/niefigger/hub/subscription/parse/SubscriptionClashParserTest.kt")),
    # S16D removes only unsupported Android paths and aligns Hub build inputs.
    ("95a3f937d2690a65eafbd53b24d6cf64a1c733a8", (
        ".github/workflows/native-build.yml",
        ".github/workflows/s14-s15-cleanup.yml",
        ".github/workflows/technical-debt-lint.yml",
        "app/build.gradle.kts",
        "app/src/main/java/com/niefigger/hub/BootReceiver.kt",
        "app/src/main/java/com/niefigger/hub/NativeInterface.kt",
        "app/src/main/java/com/niefigger/hub/NieFiggerHub.kt",
        "app/src/main/java/com/niefigger/hub/QuickToggleShortcut.kt",
        "app/src/main/java/com/niefigger/hub/bg/BaseService.kt",
        "app/src/main/java/com/niefigger/hub/bg/GuardedProcessPool.kt",
        "app/src/main/java/com/niefigger/hub/bg/ServiceEvents.kt",
        "app/src/main/java/com/niefigger/hub/bg/ServiceNetworkMonitor.kt",
        "app/src/main/java/com/niefigger/hub/bg/ServiceNotification.kt",
        "app/src/main/java/com/niefigger/hub/bg/TileService.kt",
        "app/src/main/java/com/niefigger/hub/bg/VpnDnsCacheNetwork.kt",
        "app/src/main/java/com/niefigger/hub/bg/VpnService.kt",
        "app/src/main/java/com/niefigger/hub/bg/proto/RootProxyInstance.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootLogReader.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootProcess.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootSystemDnsPolicy.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootUnderlayObserver.kt",
        "app/src/main/java/com/niefigger/hub/fmt/SrsCoreValidation.kt",
        "app/src/main/java/com/niefigger/hub/net/DefaultNetworkListener.kt",
        "app/src/main/java/com/niefigger/hub/net/LocalResolverImpl.kt",
        "app/src/main/java/com/niefigger/hub/plugin/Plugins.kt",
        "app/src/main/java/com/niefigger/hub/subscription/keys/HappLocalKeys.kt",
        "app/src/main/java/com/niefigger/hub/ui/AboutFragment.kt",
        "app/src/main/java/com/niefigger/hub/ui/HappKeysActivity.kt",
        "app/src/main/java/com/niefigger/hub/ui/NativeSettingsFragment.kt",
        "app/src/main/java/com/niefigger/hub/ui/QuickDisableShortcut.kt",
        "app/src/main/java/com/niefigger/hub/ui/QuickEnableShortcut.kt",
        "app/src/main/java/com/niefigger/hub/ui/ScannerActivity.kt",
        "app/src/main/java/com/niefigger/hub/ui/SettingsPreferenceFragment.kt",
        "app/src/main/java/com/niefigger/hub/ui/ThemedActivity.kt",
        "app/src/main/java/com/niefigger/hub/ui/generator/common/GeneratorTextActions.kt",
        "app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorMenuPolicy.kt",
        "app/src/main/java/com/niefigger/hub/ui/profile/ProfileSettingsActivity.kt",
        "app/src/main/java/com/niefigger/hub/util/JavaUtil.java",
        "app/src/main/java/com/niefigger/hub/util/android/ParcelableCompat.kt",
        "app/src/main/java/com/niefigger/hub/util/android/WebViewUtil.kt",
        "app/src/main/java/com/niefigger/hub/util/network/NetworkParsing.kt",
        "app/src/main/java/io/nekohasekai/sagernet/bg/TileService.kt",
        "app/src/main/res/values-ru/strings.xml",
        "app/src/main/res/values/strings.xml",
        "app/src/main/res/xml/backup_descriptor.xml",
        "app/src/test/java/com/niefigger/hub/bg/root/RootSystemDnsPolicyTest.kt",
        "app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorMenuPolicyTest.kt",
        "buildScript/init/env.sh",
        "buildScript/init/env_ndk.sh",
        "buildScript/lib/core/build_asteriskd.sh",
        "buildScript/lib/core/build_root_helpers.sh",
        "buildSrc/src/main/kotlin/Helpers.kt",
        "hub.properties",
        "libcore/build.sh",
        "libcore/hub.go",
        "libcore/platform_box.go",
        "libcore/platform_java.go",
    )),
    ("add7dd3e5832a06a2c0494345057f168d72ade16", ("buildScript/test/audit_architecture.py",)),  # S16D exact inventory checks
    ("73865704b22bb186388472bb28f4ee57937291ba", (".github/workflows/s14-s15-cleanup.yml",)),  # Pinned aapt2 field name
    ("1a3ef27122eb3f47d6b046b4465f02f61aab15b4", (
        ".github/workflows/s14-s15-cleanup.yml",
        "buildScript/lib/core/build_asteriskd.sh",
        "buildScript/lib/core/build_root_helpers.sh",
    )),  # 16 KiB ROOT links and APK inspection
    ("a9d1ae595fe3bbf23b6f439f4442088037358ef7", (".github/workflows/s14-s15-cleanup.yml",)),  # S16D and historical CI concurrency
    ("d53adf5e95499c308f3078cb60764406c96449e5", (
        ".github/workflows/s14-s15-cleanup.yml",
        "app/build.gradle.kts",
        "app/src/main/AndroidManifest.xml",
        "app/src/main/res/layout/layout_stun.xml",
    )),  # API 29 Lint and Preview fixes
    ("ada873577ad180b48ff35b499441aa3c5cc03966", ("app/build.gradle.kts",)),  # Stable coroutines update
    ("708eaaa4982607dbe72239f7f93a97b4e1eb272f", (".github/workflows/native-build.yml", ".github/workflows/s14-s15-cleanup.yml", "app/build.gradle.kts")),  # S16E release verification
    ("a5ac33fc933c7d65a24645b6f041dd79986a8748", (
        ".github/workflows/s14-s15-cleanup.yml",
        "app/build.gradle.kts",
        "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootSupervisorConfig.kt",
        "app/src/main/java/com/niefigger/hub/util/diagnostics/CrashHandler.kt",
    )),  # S16E diagnostic minimization and audit evidence
    ("b51950f217b42ca65bc5d0aca1c012a4c714572f", ("app/src/main/java/com/niefigger/hub/bg/SubscriptionUpdater.kt", "app/src/main/java/com/niefigger/hub/ui/ConfigurationFragment.kt")),  # Subscription log labels
    ("65fba142546f16df9d57476a8653e18cd51d7eda", ("buildScript/test/audit_architecture.py",)),  # Exact Parcelable caller replay
    ("c94ab18237ae9828ead2588f95f6eb006ddd71e4", (
        ".github/workflows/native-build.yml",
        ".github/workflows/nf-core-migration.yml",
        ".github/workflows/nf-persistent-dns-app.yml",
        ".github/workflows/preview.yml",
        ".github/workflows/s14-s15-cleanup.yml",
        "buildScript/lib/core/get_source_env.sh",
    )),  # Exact S17E pin and CI inputs
    ("96f418baa62b86a962ba72ef08c4b9784af26652", ("buildScript/lib/core/get_source_env.sh",)),  # Exact S17G core pin
    ("68f09bb007f683c2e9279457380af9ba107f0cd8", (
        "buildScript/lib/core/get_source_env.sh",
        "libcore/sync_gomod.sh",
        "libcore/verify_utls.sh",
    )),  # S18C.3 exact pin and wrapper resolution
    ("f9729546d344ed8e80e8877838a7adfa02461c46", ("buildScript/lib/core/get_source_env.sh",)),  # Exact S18C.6 core pin
    ("7c9b467df42d3043f9f985f89c13091a8ebd2f48", ("buildScript/lib/core/get_source_env.sh",)),  # Exact S19C experimental integration pin
    ("98081614408a8a3d26e0c290e75316cabea0ca09", (
        ".github/workflows/native-build.yml",
        ".github/workflows/preview.yml",
        ".github/workflows/release.yml",
        "buildScript/lib/core/get_source_env.sh",
    )),  # S21 Lite compiler pin and packaged SRS verification
    ("781316020344dd307b40d9dbcf738e554063606b", ("libcore/build.sh",)),  # Use pinned GoBind regardless of PATH order
    ("8050df16fcbf186fa60b6f9f94f11ef147245202", ("buildScript/lib/core/get_source_env.sh",)),  # Exact S22 experimental core pin
    ("bd07e7c665f222415600ac18da0363b3331fead2", (".github/workflows/release.yml", "hub.properties")),  # Hub 1.1 identity and SRS release input
)


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args], text=True)


@cache
def changes():
    revisions = {}
    for commit, scope in (*((commit, None) for commit in COMMITS), *SCOPED_COMMITS):
        if len(commit) != 40 or any(c not in '0123456789abcdef' for c in commit):
            raise SystemExit(f"Invalid reviewed commit SHA: {commit}")
        modified = git("diff-tree", "--no-commit-id", "--name-only", "--diff-filter=M", "-r", commit).splitlines()
        if scope is not None:
            if not scope or len(set(scope)) != len(scope) or not set(scope).issubset(modified):
                raise SystemExit(f"Invalid reviewed path scope: {commit}")
            paths = scope
        else:
            paths = modified
        for path in paths:
            before = git("show", f"{commit}^:{path}")
            after = git("show", f"{commit}:{path}")
            revisions.setdefault(path, []).append((before, after))
    return revisions


def historical_working_source(path, current):
    """Reverse only byte-for-byte reviewed outputs. All other changes remain visible."""
    for before, after in reversed(changes().get(str(path), ())):
        if current != after:
            break
        current = before
    return current


if __name__ == "__main__":
    paths = changes()
    failures = []
    for path, revisions in sorted(paths.items()):
        source = ROOT / path
        if not source.is_file():
            failures.append(f"Reviewed debt path missing: {path}")
            continue
        current = source.read_text(encoding="utf-8")
        if current != revisions[-1][1]:
            failures.append(f"Reviewed debt change differs: {path}")
            continue
        before = revisions[0][0]
        if historical_working_source(path, current) != before:
            failures.append(f"Reviewed debt chain is discontinuous: {path}")
        if historical_working_source(path, current + "\n// unreviewed\n") == before:
            failures.append(f"Unreviewed debt change was accepted: {path}")
    if failures:
        for failure in failures:
            print(failure)
        raise SystemExit(f"Reviewed debt verification failed: {len(failures)} findings")
    print(f"Reviewed maintenance edits verified at {len(paths)} exact paths")

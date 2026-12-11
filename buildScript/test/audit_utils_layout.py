#!/usr/bin/env python3
"""Exact code and import checkpoints for the split of the legacy Android helpers."""

import re
import subprocess
from architecture_check_runner import source_matches
from reviewed_debt_changes import historical_working_source

from audit_package_structure import PREFIX, ROOT
from audit_parent_layout import apply_parent_moves, current_path

SOURCE = "app/src/main/java/com/niefigger/hub/"
ORIGINAL = SOURCE + "ktx/Utils.kt"
BASELINE = "456ffb04587b1c86b8da3883be6922344f471f21"
WILDCARD = "import " + PREFIX + ".ktx.*\n"
LINT = '@file:SuppressLint("SoonBlockedPrivateApi")\n\n'
TEXT_SUFFIXES = (".kt", ".kts", ".java", ".xml", ".aidl", ".pro", ".gradle", ".properties",
                 ".go", ".c", ".h", ".cpp", ".sh", ".json", ".txt", ".yml", ".yaml")

# The start of each contiguous region in the reviewed Utils.kt.
REGIONS = {
    "blank": "fun String?.blankAsNull()",
    "iterable": "inline fun <T> Iterable<T>.forEachTry",
    "message": "val Throwable.readableMessage",
    "descriptors": "/**\n * https://android.googlesource.com/",
    "http": "suspend fun <T> HttpURLConnection.useCancellable",
    "port": "fun parsePort(",
    "receivers": "fun broadcastReceiver(",
    "theme": "/**\n * Based on: https://stackoverflow.com/",
    "preference": "fun Preference.remove()",
    "address": "/**\n * A slightly more performant variant of parseNumericAddress.",
    "dialog": "@JvmOverloads\nfun DialogFragment.showAllowingStateLoss",
    "url": "fun String.pathSafe()",
    "scroll": "fun RecyclerView.scrollTo(",
    "app": "val app get()",
    "animation": "val shortAnimTime by lazy",
    "snackbars": "fun Fragment.snackbar(",
    "pickers": "fun ThemedActivity.startFilesForResult(",
    "restart": "fun Fragment.needReload()",
    "colours": "fun Context.getColour(",
    "variants": "val isExpert: Boolean",
    "continuations": "fun <T> Continuation<T>.tryResume(",
    "delegates": "operator fun <F> KProperty0<F>.getValue(",
}
# Each entry specifies the exact regions, imports and externally visible declarations.
PHASES = (
    {
        "util/text/StringValues.kt": (("blank",), (), ("blankAsNull",)),
        "util/collections/IterableExtensions.kt": (("iterable",), (), ("forEachTry",)),
        "util/logging/ReadableMessage.kt": (("message",), (), ("readableMessage",)),
        "util/network/SocketDescriptors.kt": (("descriptors",), (
            "android.annotation.SuppressLint", "java.io.FileDescriptor", "java.net.Socket",
        ), ("fileDescriptor", "int")),
        "util/network/HttpConnections.kt": (("http",), (
            "com.niefigger.hub.util.coroutines.processCoroutineScope",
            "kotlinx.coroutines.CoroutineScope", "kotlinx.coroutines.Dispatchers",
            "kotlinx.coroutines.launch", "kotlinx.coroutines.suspendCancellableCoroutine",
            "java.net.HttpURLConnection", "kotlin.coroutines.resume",
            "kotlin.coroutines.resumeWithException",
        ), ("useCancellable",)),
        "util/network/NetworkParsing.kt": (("port", "address"), (
            "android.annotation.SuppressLint", "android.os.Build", "android.system.Os",
            "android.system.OsConstants", "java.net.InetAddress",
        ), ("parsePort", "parseNumericAddress")),
        "util/encoding/UrlEncoding.kt": (("url",), (
            "com.niefigger.hub.utils.V2RayNgCompat", "java.net.URLEncoder",
        ), ("pathSafe", "urlSafe", "unUrlSafe")),
        "util/coroutines/ContinuationExtensions.kt": (("continuations",), (
            "kotlin.coroutines.Continuation",
        ), ("tryResume", "tryResumeWithException")),
        "util/delegates/PropertyDelegates.kt": (("delegates",), (
            "java.util.concurrent.atomic.AtomicBoolean", "java.util.concurrent.atomic.AtomicInteger",
            "java.util.concurrent.atomic.AtomicLong", "java.util.concurrent.atomic.AtomicReference",
            "kotlin.reflect.KMutableProperty0", "kotlin.reflect.KProperty", "kotlin.reflect.KProperty0",
        ), ("getValue", "setValue")),
    },
    {
        "util/android/BroadcastReceivers.kt": (("receivers",), (
            "android.content.BroadcastReceiver", "android.content.Context", "android.content.Intent",
            "android.content.IntentFilter",
        ), ("broadcastReceiver", "listenForPackageChanges")),
        "util/android/AppEnvironment.kt": (("app", "variants"), (
            "com.niefigger.hub.BuildConfig", "com.niefigger.hub.NieFiggerHub", "com.niefigger.hub.database.DataStore",
        ), ("app", "isExpert", "isOss", "isPlay", "isPreview")),
    },
    {
        "util/display/ThemeResources.kt": (("theme", "colours"), (
            "android.content.Context", "android.content.res.Resources", "android.util.TypedValue",
            "androidx.annotation.AttrRes", "androidx.annotation.ColorRes", "androidx.core.content.ContextCompat",
        ), ("resolveResourceId", "getColour", "getColorAttr")),
        "ui/preferences/PreferenceExtensions.kt": (("preference",), (
            "androidx.preference.Preference",
        ), ("remove",)),
        "extensions/DialogPresentation.kt": (("dialog",), (
            "androidx.fragment.app.DialogFragment", "androidx.fragment.app.FragmentManager",
        ), ("showAllowingStateLoss",)),
        "ui/layout/RecyclerScrolling.kt": (("scroll",), (
            "androidx.recyclerview.widget.LinearSmoothScroller", "androidx.recyclerview.widget.RecyclerView",
        ), ("scrollTo",)),
        "ui/layout/ViewAnimations.kt": (("animation",), (
            "android.animation.Animator", "android.animation.AnimatorListenerAdapter", "android.view.View",
            "androidx.core.view.isGone", "androidx.core.view.isVisible", "com.niefigger.hub.util.android.app",
        ), ("crossFadeFrom", "shortAnimTime")),
        "ui/feedback/FragmentFeedback.kt": (("snackbars",), (
            "androidx.fragment.app.Fragment", "com.niefigger.hub.ui.MainActivity",
        ), ("snackbar",)),
        "ui/documents/DocumentLaunchers.kt": (("pickers",), (
            "android.content.ActivityNotFoundException", "androidx.activity.result.ActivityResultLauncher",
            "androidx.fragment.app.Fragment", "com.niefigger.hub.R", "com.niefigger.hub.ui.ThemedActivity",
        ), ("startFilesForResult",)),
        "ui/connection/ServiceRestart.kt": (("restart",), (
            "android.content.Context", "android.content.Intent", "androidx.fragment.app.Fragment",
            "com.jakewharton.processphoenix.ProcessPhoenix", "com.niefigger.hub.NieFiggerHub",
            "com.niefigger.hub.R", "com.niefigger.hub.aidl.IHubService", "com.niefigger.hub.bg.BaseService",
            "com.niefigger.hub.bg.HubConnection", "com.niefigger.hub.bg.ProcessRuntimeState",
            "com.niefigger.hub.ui.MainActivity", "com.niefigger.hub.ui.feedback.snackbar",
            "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher", "kotlinx.coroutines.delay",
        ), ("needReload", "needRestart", "triggerFullRestart")),
    },
)
WILDCARDS = {
    "bg/BaseService.kt": ("broadcastReceiver", "readableMessage"),
    "bg/ServiceEvents.kt": (),
    "bg/ServiceProfileSelection.kt": (),
    "bg/ServiceSelectorQueries.kt": (),
    "bg/ServiceSessionLifecycle.kt": ("readableMessage",),
    "bg/VpnService.kt": (),
    "bg/proto/BoxInstance.kt": (),
    "fmt/hysteria/HysteriaFmt.kt": ("urlSafe",),
    "fmt/naive/NaiveFmt.kt": ("urlSafe",),
    "fmt/shadowsocks/ShadowsocksFmt.kt": ("unUrlSafe", "urlSafe"),
    "fmt/trojan_go/TrojanGoFmt.kt": ("urlSafe",),
    "fmt/v2ray/V2RayFmt.kt": ("readableMessage", "urlSafe"),
    "group/GroupUpdater.kt": ("app", "getValue", "readableMessage", "setValue"),
    "group/RawUpdater.kt": (),
    "group/SubscriptionAcquisition.kt": ("app",),
    "group/SubscriptionClashParser.kt": ("app",),
    "group/SubscriptionFormatParser.kt": (),
    "group/SubscriptionJsonParser.kt": (),
    "ui/AboutFragment.kt": ("app", "isPreview", "readableMessage"),
    "ui/AssetsActivity.kt": ("app", "getColorAttr", "readableMessage", "startFilesForResult"),
    "ui/BackupFragment.kt": ("app", "readableMessage", "snackbar", "startFilesForResult", "triggerFullRestart"),
    "ui/GroupFragment.kt": ("app", "readableMessage", "showAllowingStateLoss", "snackbar", "startFilesForResult"),
    "ui/LogcatFragment.kt": ("readableMessage", "snackbar"),
    "ui/NativeSettingsFragment.kt": ("needReload", "needRestart"),
    "ui/RouteFragment.kt": (),
    "ui/ScannerActivity.kt": ("startFilesForResult",),
    "ui/SettingsPreferenceFragment.kt": ("needReload", "needRestart", "remove"),
    "ui/profile/ChainSettingsActivity.kt": (),
    "ui/profile/ProfileSettingsActivity.kt": (),
    "widget/StatsBar.kt": ("app", "readableMessage"),
}

OWNERS = {owner: region for phase in PHASES for owner, region in phase.items()}
MOVED_IMPORTS = {
    name: PREFIX + "." + owner.rsplit("/", 1)[0].replace("/", ".") + "." + name
    for owner, (_, _, names) in OWNERS.items() for name in names
}
EXPLICIT_IMPORT = re.compile(r"(?m)^import " + re.escape(PREFIX)
                             + r"\.ktx\.(\w+)((?: as \w+)?)\n")


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args], text=True)


def apply_utils_caller(value, path):
    """Apply the reviewed Utils imports and subsequent parent-package moves."""
    relative = path.removeprefix(SOURCE)

    def replace_import(match):
        name, alias = match.groups()
        if name not in MOVED_IMPORTS:
            return match.group(0)
        return "import " + MOVED_IMPORTS[name] + alias + "\n"

    value = EXPLICIT_IMPORT.sub(replace_import, value)
    if relative not in WILDCARDS:
        return apply_parent_moves(value, path)
    names = WILDCARDS[relative]
    new_imports = "".join("import " + MOVED_IMPORTS[name] + "\n" for name in names)
    if value.count(WILDCARD) != 1:
        raise SystemExit("Missing reviewed Utils wildcard import: " + path)
    return apply_parent_moves(value.replace(WILDCARD, new_imports, 1), path)


def expected_utils_sources(original):
    """Build each exact owner and account for every declaration in Utils.kt."""
    position = {region: original.index(anchor) for region, anchor in REGIONS.items()}
    ordered = sorted(position, key=position.__getitem__)
    offsets = [position[name] for name in ordered] + [len(original)]
    parts = {region: original[start:end] for region, start, end in zip(ordered, offsets, offsets[1:])}
    extracted = [region for regions, _, _ in OWNERS.values() for region in regions]
    if sorted(extracted) != sorted(parts):
        raise SystemExit("Utils partition does not account for every original region exactly once")
    expected = {}
    for relative, (regions, imports, _) in OWNERS.items():
        package = PREFIX + "." + relative.rsplit("/", 1)[0].replace("/", ".")
        prefix = LINT if "android.annotation.SuppressLint" in imports else ""
        import_block = "".join("import " + target + "\n" for target in imports)
        if import_block:
            import_block += "\n"
        body = "\n\n".join(parts[region].rstrip() for region in regions)
        expected[SOURCE + relative] = prefix + "package " + package + "\n\n" + import_block + body + "\n"
    return expected


def verify_utils_partition(original, sources, workflow):
    expected = expected_utils_sources(original)
    for path, value in expected.items():
        if sources.get(current_path(path)) != apply_parent_moves(value, path) or "- " + current_path(path) not in workflow:
            raise SystemExit("Utils declaration owner or trigger differs: " + path)
    if ORIGINAL in sources or (ROOT / ORIGINAL).exists() or "- " + ORIGINAL in workflow:
        raise SystemExit("Retired Utils source or trigger remains")
    return expected


def verify_utils_layout(sources):
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    original = git("show", BASELINE + ":" + ORIGINAL)
    expected = verify_utils_partition(original, sources, workflow)
    callers = 0
    paths = git("grep", "-l", "-F", "import " + PREFIX + ".ktx.", BASELINE, "--", "app/src").splitlines()
    baseline_wildcards = set()
    for entry in paths:
        _, path = entry.split(":", 1)
        original = git("show", BASELINE + ":" + path)
        if WILDCARD in original:
            baseline_wildcards.add(path.removeprefix(SOURCE))
        migrated = apply_utils_caller(original, path)
        if migrated != original:
            callers += 1
            destination = current_path(path)
            actual = historical_working_source(destination, (ROOT / destination).read_text(encoding="utf-8"))
            from audit_architecture import apply_reviewed_localized_messages, apply_reviewed_ui_changes
            relative = destination.removeprefix(SOURCE)
            migrated = apply_reviewed_ui_changes(apply_reviewed_localized_messages(migrated, relative), relative)
            if relative == "database/ProxyGroup.kt":
                from verify_namespace_contract import apply_reviewed_group_locale
                migrated = apply_reviewed_group_locale(migrated)
            elif relative == "database/RuleEntity.kt":
                from verify_namespace_contract import apply_reviewed_entity_changes
                migrated = apply_reviewed_entity_changes(migrated, relative,
                                                         rule_app_import="com.niefigger.hub.util.android.app")
            if not source_matches(actual, migrated, destination) or "- " + destination not in workflow:
                raise SystemExit("Utils caller or regression trigger differs: " + path)
    if baseline_wildcards != WILDCARDS.keys():
        raise SystemExit("Utils wildcard inventory differs from reviewed callers")

    legacy_package = r"\b(?:L)?com[./]niefigger[./]hub[./]ktx\b"
    stale = re.compile(legacy_package + r"|\bUtilsKt\b|ktx/(?:Formats|Utils)\.kt")
    for path in git("ls-files").splitlines():
        if stale.search(path) or (path.endswith(TEXT_SUFFIXES) and stale.search((ROOT / path).read_text(encoding="utf-8"))):
            raise SystemExit("Unexpected legacy ktx reference: " + path)
    print("Utils layout verified:", len(expected), "owners,", callers, "caller files")

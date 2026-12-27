#!/usr/bin/env python3
"""Static namespace contracts; no Android build, no source changes."""
import collections
import pathlib
import re
import subprocess
import xml.etree.ElementTree as ET
from architecture_check_runner import source_matches
from reviewed_debt_changes import historical_working_source
from audit_parent_layout import apply_parent_moves, current_path
from rename_application import rename_application
from protocol_layout_rebrand import MOVES, PROTOCOLS, ACTIVITIES, relocate_protocol_formats


THEME_RENAMES = (('Theme.SagerNet', 'Theme.NieFiggerHub'), ('Theme_SagerNet', 'Theme_NieFiggerHub'), ('ThemeOverlay.MaterialComponents.MaterialAlertDialog.SagerNet', 'ThemeOverlay.MaterialComponents.MaterialAlertDialog.NieFiggerHub'), ('ThemeOverlay_MaterialComponents_MaterialAlertDialog_SagerNet', 'ThemeOverlay_MaterialComponents_MaterialAlertDialog_NieFiggerHub'), ('Widget.MaterialComponents.Chip.Choice.SagerNet', 'Widget.MaterialComponents.Chip.Choice.NieFiggerHub'), ('Widget_MaterialComponents_Chip_Choice_SagerNet', 'Widget_MaterialComponents_Chip_Choice_NieFiggerHub'))


NATIVE_RENAMES = {'NB4AInterface': 'HubPlatformInterface', 'intfNB4A': 'intfHub', 'NekoLogPrintln': 'HubLogPrintln', 'NekoLogClear': 'HubLogClear', 'nekoLogPrintln': 'hubLogPrintln', 'nekoLogClear': 'hubLogClear'}


def rename_native_bridge(content):
    for old, new in NATIVE_RENAMES.items():
        content = re.sub(r"\b" + old + r"\b", new, content)
    return content.replace("nb4a.go", "hub.go").replace("// nb4a interface", "// Hub platform interface")


def rename_themes(content):
    for old, new in THEME_RENAMES:
        content = content.replace(old, new)
    return content


def rename_top_bar(content):
    return re.sub(r"\bVladTopAppBar\b", "HubTopAppBar", content)


def rename_utilities(content):
    content = re.sub(r"\bNGUtil\b", "V2RayNgCompat", content)
    content = re.sub(r"\bgetNekoLog\b", "getHubLog", content)
    content = content.replace("// Copy form v2rayNG to parse their stupid format",
                           "// Compatibility helpers adapted from v2rayNG; preserve its input formats.")
    return content.replace("import com.niefigger.hub.utils.PackageCache\nimport com.niefigger.hub.*\n", "import com.niefigger.hub.utils.PackageCache\n").replace(
        "    // const val SWITCH_WAKE_LOCK = \"io.nekohasekai.sagernet.SWITCH_WAKELOCK\"\n", "")


def rename_legacy_bean(content):
    content = re.sub(r"\bNekoBean\b", "LegacyPluginBean", content)
    content = content.replace("com.niefigger.hub.proxy.neko.*",
                           "com.niefigger.hub.proxy.legacy.LegacyPluginBean").replace(
        "com.niefigger.hub.proxy.neko", "com.niefigger.hub.proxy.legacy").replace(
        "proxy/neko/", "proxy/legacy/")
    return rename_utilities(relocate_protocol_formats(content))


def rename_binder(content):
    return re.sub(r"\bISagerNetService(Callback)?\b", lambda match: "IHubService" + (match.group(1) or ""), content)


def rename_database(content):
    return re.sub(r"\bSagerDatabase(?=\b|_)", "HubDatabase", content)


def rename_connection(content):
    return re.sub(r"\bSagerConnection\b", "HubConnection", content)

ROOT = pathlib.Path(__file__).resolve().parents[2]
PREFIX = "com.niefigger.hub"
BASELINE = "5a5c0ecdd2234698b1d12f23e1c6693ffbe5ea54"
OLD = ("io.nekohasekai.sagernet", "moe.matsuri.nb4a")
ANDROID = "{http://schemas.android.com/apk/res/android}"


def read(path):
    return historical_working_source(path, (ROOT / path).read_text(encoding="utf-8"))


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode("utf-8")


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def verify_jni():
    kt = read("app/src/main/java/com/niefigger/hub/generator/warp/NativeByeDpi.kt")
    c = read("app/src/main/cpp/warp_dpi/byedpi_jni.c")
    methods = re.findall(r"@JvmStatic\s+private\s+external\s+fun\s+(\w+)\s*\(([^)]*)\)\s*(?::\s*([^\n]+))?", kt)
    types = {"Array<String>": "jobjectArray", "String?": "jstring", "Long": "jlong",
             "Int": "jint", "Boolean": "jboolean", "": "void", "Unit": "void"}
    expected = {}
    for name, params, result in methods:
        args = [types[p.split(":", 1)[1].strip()] for p in params.split(",") if p.strip()]
        expected[name] = (types[result.strip()], ["JNIEnv *", "jclass"] + args)
    exports = re.findall(r"JNIEXPORT\s+(\w+)\s+JNICALL\s+Java_com_niefigger_hub_generator_warp_NativeByeDpi_(\w+)\s*\(([^)]*)\)", c)
    actual = {}
    for result, name, params in exports:
        args = [re.sub(r"\s*\w+$", "", p.strip()).strip() for p in params.split(",")]
        actual[name] = (result, args)
    require(len(methods) == len(exports) == 5 and expected == actual,
            f"NativeByeDpi JNI mismatch: Kotlin {expected}, C {actual}")
    require(not re.search(r"Java_(?:io_nekohasekai_sagernet|moe_matsuri_nb4a)_", c),
            "Unexpected old NativeByeDpi JNI symbol")
    r8 = read("app/proguard-rules.pro")
    require("-keep class com.niefigger.hub.** { *;}" in r8 and
            re.search(r"-keepclasseswithmembernames class com\.niefigger\.hub\.generator\.warp\.NativeByeDpi\s*\{\s*native <methods>;\s*\}", r8),
            "NativeByeDpi R8 keep rules missing")
    print("NativeByeDpi: five static JNI declarations, parameter/return types and keep rules match")


def verify_sources():
    paths = git("ls-files", "-z", "app/src").split("\0")
    counts = collections.Counter()
    for path in paths:
        if not re.match(r"app/src/(main|test)/(java|aidl)/", path) or not path.endswith((".kt", ".java", ".aidl")):
            continue
        relative = re.sub(r"^app/src/(main|test)/(java|aidl)/", "", path)
        if not relative.startswith(PREFIX.replace(".", "/") + "/"):
            # Legacy compatibility wrappers, if added later, require explicit review.
            print("REVIEW source outside implementation namespace:", path)
            continue
        expected = relative.rsplit("/", 1)[0].replace("/", ".")
        match = re.search(r"(?m)^\s*package\s+([\w.]+)\s*;?", read(path))
        require(match and match.group(1) == expected, f"Package/path mismatch: {path}")
        counts[path.split("/")[2] + "/" + path.split("/")[3]] += 1
    require(counts["main/java"] and counts["test/java"] and counts["main/aidl"], "Missing implementation source group")
    require('namespace = "com.niefigger.hub"' in read("app/build.gradle.kts"), "Unexpected Android namespace")
    require("PACKAGE_NAME=com.niefigger.hub" in read("hub.properties").splitlines(), "Unexpected application ID")
    print("Verified package/path declarations:", dict(counts))


def inventory_components():
    path = "app/src/main/AndroidManifest.xml"
    tags = {"application", "activity", "activity-alias", "service", "receiver", "provider"}

    def components(xml, namespace):
        result = {}
        for node in ET.fromstring(xml).iter():
            if node.tag not in tags:
                continue
            name = node.get(ANDROID + "name", "")
            if not name:
                continue
            if name.startswith("."):
                name = namespace + name
            elif "." not in name:
                name = namespace + "." + name
            result[(node.tag, name)] = node.get(ANDROID + "exported", "(default)")
        return result

    before = components(git("show", BASELINE + ":" + path), OLD[0])
    after = components(read(path), PREFIX)
    print("\nComponent identity differences (review, not automatic approval):")
    for key in sorted(before.keys() - after.keys()):
        print("REMOVED", *key, "exported=" + before[key])
    for key in sorted(after.keys() - before.keys()):
        print("ADDED", *key, "exported=" + after[key])
    for key in sorted(before.keys() & after.keys()):
        if before[key] != after[key]:
            print("CHANGED exported", *key, before[key], "->", after[key])



def verify_upgrade_bridges():
    manifest = ET.fromstring(read("app/src/main/AndroidManifest.xml"))
    baseline = ET.fromstring(git("show", BASELINE + ":app/src/main/AndroidManifest.xml"))
    for tag, old_name, new_name in (
        ("receiver", OLD[0] + ".BootReceiver", PREFIX + ".BootReceiver"),
        ("service", OLD[0] + ".bg.TileService", PREFIX + ".bg.TileService"),
        ("service", OLD[0] + ".bg.VpnService", PREFIX + ".bg.VpnService"),
        ("service", OLD[0] + ".bg.RootService", PREFIX + ".bg.RootService"),
        ("service", OLD[0] + ".bg.ProxyService", PREFIX + ".bg.ProxyService"),
    ):
        before = [n for n in baseline.iter(tag) if n.get(ANDROID + "name") in
                  (old_name, "." + old_name[len(OLD[0]) + 1:])]
        after = [n for n in manifest.iter(tag) if n.get(ANDROID + "name") == old_name]
        require(len(before) == len(after) == 1, "Missing/duplicate stable component: " + old_name)
        require(not any(n.get(ANDROID + "name") == new_name for n in manifest.iter(tag)),
                "Duplicate implementation component: " + new_name)
        def normalized(node):
            attrs = {key: rename_themes(value) for key, value in node.attrib.items()}
            if node.tag == tag:
                attrs[ANDROID + "name"] = old_name
            return node.tag, attrs, [normalized(child) for child in node]
        require(normalized(before[0]) == normalized(after[0]),
                "Changed stable component contract: " + old_name)
        bridge = read("app/src/main/java/" + old_name.replace(".", "/") + ".kt")
        require(" : " + new_name + "()" in bridge, "Wrong bridge target: " + old_name)
        require("-keep class " + old_name + " { *; }" in read("app/proguard-rules.pro"),
                "Missing bridge keep rule: " + old_name)
    require("ComponentName(app, io.nekohasekai.sagernet.BootReceiver::class.java)" in
            read("app/src/main/java/com/niefigger/hub/BootReceiver.kt"), "Boot enabled state uses wrong component")
    require(".setWorkerFactory(com.niefigger.hub.bg.SubscriptionWorkerFactory)" in
            read("app/src/main/java/com/niefigger/hub/NieFiggerHub.kt"), "Legacy worker factory not registered")
    factory = read("app/src/main/java/com/niefigger/hub/bg/SubscriptionWorkerFactory.kt")
    require('io.nekohasekai.sagernet.bg.SubscriptionUpdater' + chr(92) + '$UpdateTask' in factory and
            "LEGACY_UPDATE_TASK -> SubscriptionUpdater.UpdateTask(appContext, workerParameters)" in factory and
            "else -> null" in factory, "Legacy subscription worker mapping changed")
    print("Stable boot/tile manifest identities and subscription worker mapping verified")



def verify_launcher_and_service_routes():
    path = "app/src/main/AndroidManifest.xml"
    before = ET.fromstring(git("show", BASELINE + ":" + path))
    after = ET.fromstring(read(path))
    names = ("ui.MainActivity", "QuickToggleShortcut", "ui.QuickEnableShortcut",
             "ui.QuickDisableShortcut", "ui.ScannerActivity")
    for name in names:
        old_name, new_name = OLD[0] + "." + name, PREFIX + "." + name
        original = [n for n in before.iter("activity") if n.get(ANDROID + "name") in (old_name, "." + name)]
        aliases = [n for n in after.iter("activity-alias") if n.get(ANDROID + "name") == old_name]
        targets = [n for n in after.iter("activity") if n.get(ANDROID + "name") == new_name]
        require(len(original) == len(aliases) == len(targets) == 1, "Missing/duplicate launcher compatibility target: " + name)
        alias, target = aliases[0], targets[0]
        require(alias.get(ANDROID + "targetActivity") == new_name, "Wrong alias target: " + name)
        original_exported = original[0].get(ANDROID + "exported",
            "true" if original[0].find("intent-filter") is not None else "false")
        require(alias.get(ANDROID + "exported") == original_exported, "Changed alias exposure: " + name)
        def semantic(node):
            return (node.tag, dict(node.attrib), [semantic(child) for child in node])
        require([semantic(n) for n in original[0].findall("intent-filter")] ==
                [semantic(n) for n in alias.findall("intent-filter")], "Changed legacy filters: " + name)
        require(not target.findall("intent-filter"), "Duplicate launcher/shortcut filters: " + name)
    shortcuts = "app/src/main/res/xml/shortcuts.xml"
    require(read(shortcuts) == git("show", BASELINE + ":" + shortcuts), "Historical shortcut XML changed")
    main = ROOT / "app/src/main/java/com/niefigger/hub"
    forbidden = re.compile(r"(?<![\w.])(?:com\.niefigger\.hub\.bg\.)?(?:VpnService|RootService|ProxyService)::class")
    for file in main.rglob("*.kt"):
        if forbidden.search(file.read_text(encoding="utf-8")):
            raise SystemExit("Service launch/comparison must use stable registered class: " + str(file.relative_to(ROOT)))
    for name in ("VpnService", "RootService", "ProxyService"):
        require(OLD[0] + ".bg." + name + "::class" in read("app/src/main/java/com/niefigger/hub/bg/HubConnection.kt"),
                "Missing stable service routing: " + name)
    print("Historical launcher aliases, shortcut XML and registered service class routes verified")



def verify_private_binder_contract():
    # Compare the original declarations, including method order, one-way flags,
    # imports, parcel field order and defaults. Only reviewed namespace and interface names may differ.
    old_path = OLD[0].replace(".", "/") + "/aidl/"
    new_path = PREFIX.replace(".", "/") + "/aidl/"
    for group, names in (
        ("aidl", ("ISagerNetService.aidl", "ISagerNetServiceCallback.aidl",
                  "SpeedDisplayData.aidl", "TrafficData.aidl")),
        ("java", ("SpeedDisplayData.kt", "TrafficData.kt")),
    ):
        directory = "app/src/main/" + group + "/"
        for name in names:
            old = git("show", BASELINE + ":" + directory + old_path + name)
            current = read(directory + new_path + rename_binder(name))
            require(rename_binder(old.replace(OLD[0], PREFIX)) == current,
                    "Unexpected Binder/parcel contract change: " + name)
            require(not (ROOT / (directory + old_path + name)).exists(),
                    "Duplicate historical Binder declaration: " + name)

    manifest = ET.fromstring(read("app/src/main/AndroidManifest.xml"))
    for name in ("VpnService", "RootService", "ProxyService"):
        components = [n for n in manifest.iter("service") if
                      n.get(ANDROID + "name") == OLD[0] + ".bg." + name]
        require(len(components) == 1 and
                components[0].get(ANDROID + "exported") == "false" and
                components[0].get(ANDROID + "process") == ":bg",
                "Private Binder service exposure/process changed: " + name)
    source = "app/src/main/java/" + PREFIX.replace(".", "/") + "/"
    constants = read(source + "Constants.kt")
    require('const val SERVICE = "' + OLD[0] + '.SERVICE"' in constants,
            "Historical service action changed")
    server = read(source + "bg/BaseService.kt")
    client = read(source + "bg/HubConnection.kt")
    for code in (server, client):
        for interface in ("IHubService", "IHubServiceCallback"):
            require("import " + PREFIX + ".aidl." + interface in code,
                    "Client/server Binder import mismatch: " + interface)
    require("IHubService.Stub()" in server and
            "if (intent.action == Action.SERVICE) data.binder else null" in server,
            "Private Binder entry point changed")
    require("IHubService.Stub.asInterface(binder)" in client and
            "IHubServiceCallback.Stub()" in client and
            "Intent(context, serviceClass).setAction(Action.SERVICE)" in client,
            "Private Binder client/callback routing changed")
    print("Private Binder contract: 4 AIDL declarations and 2 parcel layouts unchanged except reviewed names")



def normalize_persistent_storage_source(content):
    for namespace in OLD:
        content = content.replace(namespace, PREFIX)
    return rename_native_bridge(rename_themes(rename_top_bar(rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application(content))))))))


def apply_reviewed_storage_codec_changes(content, relative):
    """Exact previously reviewed codec and logging changes, not new snapshots."""
    changes = {
        "database/preference/KeyValuePair.kt": ("            intBuffer.rewind()\n            stream.write(intBuffer.putInt(v.length).array())\n            stream.write(v.toByteArray())", "            val bytes = v.toByteArray()\n            intBuffer.rewind()\n            stream.write(intBuffer.putInt(bytes.size).array())\n            stream.write(bytes)"),
        "database/RouteProfiles.kt": ("com.niefigger.hub.ktx.Logs.i(\"Recovered interrupted routing profile switch\")", "com.niefigger.hub.util.logging.Logs.i(\"Recovered interrupted routing profile switch\")"),
    }
    if relative in changes:
        old, new = changes[relative]
        require(content.count(old) == 1, "Historical storage anchor mismatch: " + relative)
        content = content.replace(old, new, 1)
    return content


def apply_reviewed_group_locale(content):
    """Display-only change from ef4045e8; preserve all storage and codec code."""
    for old, new in (
        ("import androidx.room.*\n", "import androidx.core.content.ContextCompat\nimport androidx.room.*\n"),
        ("?: app.getString(R.string.group_default)", "?: ContextCompat.getString(app, R.string.group_default)"),
    ):
        require(content.count(old) == 1, "Historical group locale anchor mismatch")
        content = content.replace(old, new, 1)
    require(not content.endswith("\n"), "Historical group locale EOF changed")
    return content + "\n"


def apply_reviewed_entity_changes(content, relative, rule_app_import="com.niefigger.hub.ktx.app"):
    """Replay only reviewed post-rebrand entity changes on historical source.

    Both persistent-storage and serialization checks use this same exact fence.
    All fields, codecs and unreviewed SQL remain subject to full comparison.
    """
    def replace_once(old, new):
        nonlocal content
        require(content.count(old) == 1,
                "Historical entity change anchor mismatch: " + relative)
        content = content.replace(old, new, 1)

    if relative == "database/ProxyEntity.kt":
        replace_once("    fun settingIntent(ctx: Context, isSubscription: Boolean): Intent {\n        return Intent(\n            ctx, when (type) {\n                TYPE_SOCKS -> SocksSettingsActivity::class.java\n                TYPE_HTTP -> HttpSettingsActivity::class.java\n                TYPE_SS -> ShadowsocksSettingsActivity::class.java\n                TYPE_VMESS -> VMessSettingsActivity::class.java\n                TYPE_TROJAN -> TrojanSettingsActivity::class.java\n                TYPE_TROJAN_GO -> TrojanGoSettingsActivity::class.java\n                TYPE_MIERU -> MieruSettingsActivity::class.java\n                TYPE_NAIVE -> NaiveSettingsActivity::class.java\n                TYPE_HYSTERIA -> HysteriaSettingsActivity::class.java\n                TYPE_SSH -> SSHSettingsActivity::class.java\n                TYPE_WG -> WireGuardSettingsActivity::class.java\n                TYPE_TUIC -> TuicSettingsActivity::class.java\n                TYPE_SHADOWTLS -> ShadowTLSSettingsActivity::class.java\n                TYPE_ANYTLS -> AnyTLSSettingsActivity::class.java\n                TYPE_CHAIN -> ChainSettingsActivity::class.java\n                TYPE_CONFIG -> ConfigSettingActivity::class.java\n                else -> throw IllegalArgumentException()\n            }\n        ).apply {\n            putExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, id)\n            putExtra(ProfileSettingsActivity.EXTRA_IS_SUBSCRIPTION, isSubscription)\n        }\n    }\n\n", "")
        replace_once("import android.content.Context\n", "")
        replace_once("import android.content.Intent\n", "")
        replace_once("import com.niefigger.hub.ui.profile.*\n", "")
        replace_once("import com.niefigger.hub.proxy.anytls.AnyTLSSettingsActivity\n", "")
        replace_once("import com.niefigger.hub.proxy.config.ConfigSettingActivity\n", "")
        replace_once("import com.niefigger.hub.proxy.shadowtls.ShadowTLSSettingsActivity\n", "")
        replace_once("import com.niefigger.hub.ktx.app\n", "import com.niefigger.hub.util.android.app\n")
        replace_once("        @Update\n        fun updateProxy(proxy: ProxyEntity): Int", "        @Query(\"UPDATE proxy_entities SET userOrder = :order WHERE id = :id AND groupId = :groupId\")\n        fun updateUserOrder(id: Long, groupId: Long, order: Long): Int\n\n        @Update\n        fun updateProxy(proxy: ProxyEntity): Int")
    elif relative == "database/ProxyGroup.kt":
        replace_once("import com.niefigger.hub.ktx.app\n", "import com.niefigger.hub.util.android.app\n")
        replace_once("import com.niefigger.hub.ktx.applyDefaultValues\n", "import com.niefigger.hub.util.serialization.applyDefaultValues\n")
        replace_once("        @Update\n        fun updateGroup(group: ProxyGroup)", "        @Query(\"UPDATE proxy_groups SET userOrder = :order WHERE id = :id\")\n        fun updateUserOrder(id: Long, order: Long): Int\n\n        @Update\n        fun updateGroup(group: ProxyGroup)")
        content = apply_reviewed_group_locale(content)
    elif relative == "database/RuleEntity.kt":
        replace_once("import android.os.Parcelable\n", "import android.content.Context\nimport android.os.Parcelable\n")
        replace_once("import " + rule_app_import + "\n", "")
        replace_once("    fun displayName(): String {\n        return name.takeIf { it.isNotBlank() } ?: \"Rule $id\"\n    }\n", "    fun displayName(): String = name.ifBlank { \"Rule $id\" }\n\n    fun displayName(context: Context): String {\n        return name.takeIf { it.isNotBlank() } ?: context.getString(R.string.routing_unnamed_rule, id)\n    }\n")
        replace_once("    fun mkSummary(): String {\n        var summary = \"\"\n        val dnsTarget = com.niefigger.hub.fmt.RouteDnsChoice\n        val target = runCatching { dnsTarget.validatedTarget(config) }\n        if (target.isFailure || target.getOrNull().orEmpty().isNotEmpty())\n            summary += \"DNS: ${dnsTarget.label(config)}\\n\"\n        if (runCatching { dnsTarget.clean(config) }.getOrDefault(config).isNotBlank()) summary += \"[config]\\n\"\n        if (domains.isNotBlank()) summary += \"$domains\\n\"\n        if (ip.isNotBlank()) summary += \"$ip\\n\"\n        if (source.isNotBlank()) summary += \"src ip: $source\\n\"\n        if (sourcePort.isNotBlank()) summary += \"src port: $sourcePort\\n\"\n        if (port.isNotBlank()) summary += \"dst port: $port\\n\"\n        if (network.isNotBlank()) summary += \"network: $network\\n\"\n        if (protocol.isNotBlank()) summary += \"protocol: $protocol\\n\"\n        if (packages.isNotEmpty()) summary += app.getString(\n            R.string.apps_message, packages.size\n        ) + \"\\n\"\n        val lines = summary.trim().split(\"\\n\")\n        return if (lines.size > 3) {\n            lines.subList(0, 3).joinToString(\"\\n\", postfix = \"\\n...\")\n        } else {\n            summary.trim()\n        }\n    }\n\n", "")
        replace_once("fun displayOutbound(): String", "fun displayOutbound(context: Context): String")
        replace_once("app.getString(R.string.route_proxy)", "context.getString(R.string.route_proxy)")
        replace_once("app.getString(R.string.route_bypass)", "context.getString(R.string.route_bypass)")
        replace_once("app.getString(R.string.route_block)", "context.getString(R.string.route_block)")
        replace_once("app.getString(R.string.error_title)", "context.getString(R.string.error_title)")
        require(not content.endswith("\n"), "Historical entity EOF changed: " + relative)
        content += "\n"
    return content


def verify_persistent_database_builders():
    source = "app/src/main/java/"
    old = source + OLD[0].replace(".", "/") + "/"
    new = source + PREFIX.replace(".", "/") + "/"

    # Version, entities, converters and supported auto-migrations must not
    # change during a package move.
    for name in ("database/SagerDatabase.kt", "database/preference/PublicDatabase.kt"):
        baseline = normalize_persistent_storage_source(git("show", BASELINE + ":" + old + name))
        expected = baseline.replace("                .fallbackToDestructiveMigration()\n",
            "                // Never erase persisted user data when a migration path is unavailable.\n")
        if name == "database/preference/PublicDatabase.kt":
            legacy_import = "import " + PREFIX + ".ktx.processCoroutineScope\n"
            require(expected.count(legacy_import) == 1, "Missing historical PublicDatabase coroutine import")
            expected = expected.replace(legacy_import, "import " + PREFIX + ".util.coroutines.processCoroutineScope\n", 1)
        actual = read(new + rename_database(name))
        require(actual == expected, "Persistent database builder contract changed: " + name)
        require(not re.search(r"\.fallbackToDestructiveMigration\w*\s*\(", actual),
                "Destructive migration enabled: " + name)
    print("Persistent Room database builders verified against the historical sources")


def verify_persistent_storage_contract():
    source = "app/src/main/java/"
    old = source + OLD[0].replace(".", "/") + "/"
    new = source + PREFIX.replace(".", "/") + "/"
    normalize = normalize_persistent_storage_source

    verify_persistent_database_builders()

    # Temporary profile editor storage is in-memory only.
    temporary = "TempDatabase.kt"
    expected_temporary = normalize(git("show", BASELINE + ":" +
            source + OLD[1].replace(".", "/") + "/" + temporary))
    # Reviewed coroutine package move; preserve the entire builder and DAO.
    legacy_import = "import " + PREFIX + ".ktx.processCoroutineScope\n"
    require(expected_temporary.count(legacy_import) == 1,
            "Missing historical TempDatabase coroutine import")
    expected_temporary = expected_temporary.replace(
        legacy_import, "import " + PREFIX + ".util.coroutines.processCoroutineScope\n", 1)
    require(read(new + temporary) == expected_temporary,
            "In-memory database contract changed")

    # Reuse the original exact extraction checks against the namespace
    # baseline, rather than accepting a newer whole-file snapshot.
    # Import lazily: audit_architecture imports the Binder fence here.
    from audit_architecture import (
        read_sources, reconstruct_persistent_datastore,
        reconstruct_preference_observers,
    )
    sources = read_sources()

    for name in ("database/ProxyEntity.kt", "database/ProxyGroup.kt",
                 "database/RuleEntity.kt", "database/preference/KeyValuePair.kt",
                 "database/SubscriptionBean.java", "database/DataStore.kt",
                 "database/preference/RoomPreferenceDataStore.kt",
                 "database/RouteProfiles.kt", "bg/root/RootRuntimeLayout.kt"):
        expected = normalize(git("show", BASELINE + ":" + old + name))
        expected = apply_reviewed_entity_changes(expected, name)
        expected = apply_reviewed_storage_codec_changes(expected, name)
        if name == "database/DataStore.kt":
            expected = reconstruct_persistent_datastore(expected, sources)
        elif name == "database/preference/RoomPreferenceDataStore.kt":
            expected = reconstruct_preference_observers(expected, sources)
        require(read(new + name) == expected,
                "Stored data contract changed: " + name)

    constants = "Constants.kt"
    def key_block(content):
        match = re.search(r"(?ms)^object Key\s*\{.*?^\}", content)
        require(match is not None, "Missing persistent Key definitions")
        return match.group(0)
    require(key_block(read(new + constants)) == key_block(git("show", BASELINE + ":" + old + constants)),
            "Persistent preference keys or database filenames changed")
    for name in ("backup_descriptor.xml", "backup_rules.xml", "global_preferences.xml"):
        path = "app/src/main/res/xml/" + name
        expected = normalize(git("show", BASELINE + ":" + path))
        if name == "global_preferences.xml":
            # Nonpersistent language selector and display-only label arrays.
            category = "    <PreferenceCategory app:title=\"@string/cat_general\">\n"
            language = "        <com.niefigger.hub.ui.SimpleMenuPreference app:key=\"appLanguage\" app:title=\"@string/app_language\" app:persistent=\"false\" app:entries=\"@array/app_language_entries\" app:entryValues=\"@array/app_language_values\" app:defaultValue=\"\" app:useSimpleSummaryProvider=\"true\" />\n"
            require(expected.count(category) == 1, "Historical preference category mismatch")
            expected = expected.replace(category, category + language, 1)
            for old, new, count in (
                ('app:entries="@array/dns_network_select"', 'app:entries="@array/dns_network_labels"', 2),
                ('app:entries="@array/log_level"', 'app:entries="@array/log_level_labels"', 1),
            ):
                require(expected.count(old) == count, "Historical display array mismatch: " + old)
                expected = expected.replace(old, new, count)
        require(normalize(read(path)) == expected,
                "Preference/backup XML contract changed: " + name)

    # Compare exact historical schema paths (after mapping) and Git blob IDs.
    subprocess.check_call(["python3", str(ROOT / "buildScript/test/verify_room_schema_baseline.py")],
                          cwd=ROOT)
    print("Persistent Room builders, entities, preference defaults/keys, backup rules and runtime paths verified")



def verify_serialization_contract():
    root = "app/src/main/java/"
    fixed = {
        "fmt/Serializable.kt", "fmt/KryoConverters.java", "fmt/ProfileJsonNames.kt",
        "fmt/gson/GsonConverters.java", "ktx/Kryos.kt", "ktx/ParcelableCompat.kt",
        "database/ProxyEntity.kt", "database/ProxyGroup.kt", "database/RuleEntity.kt",
        "database/ParcelizeBridge.java", "database/SubscriptionBean.java",
    }
    expected = set()
    for path in git("ls-tree", "-r", "--name-only", BASELINE, "--", root).splitlines():
        for ns in OLD:
            old_root = root + ns.replace(".", "/") + "/"
            if not path.startswith(old_root):
                continue
            relative = path[len(old_root):]
            if relative not in fixed and not (relative.startswith(("fmt/", "proxy/")) and relative.endswith("Bean.java")):
                continue
            relocated_helpers = {
                "ktx/Kryos.kt": "util/serialization/Kryos.kt",
                "ktx/ParcelableCompat.kt": "util/android/ParcelableCompat.kt",
            }
            destination = root + PREFIX.replace(".", "/") + "/" + relocated_helpers.get(relative, rename_legacy_bean(relative))
            require(destination not in expected, "Serialization path collision: " + destination)
            expected.add(destination)
            previous = git("show", BASELINE + ":" + path)
            for namespace in OLD:
                previous = previous.replace(namespace, PREFIX)
            actual = read(destination)
            expected_source = normalize_persistent_storage_source(previous)
            expected_source = apply_reviewed_entity_changes(expected_source, relative)
            if relative in relocated_helpers:
                old_package = "package " + PREFIX + ".ktx\n"
                new_package = "package " + PREFIX + "." + relocated_helpers[relative].rsplit("/", 1)[0].replace("/", ".") + "\n"
                require(expected_source.count(old_package) == 1, "Historical helper package anchor mismatch: " + relative)
                expected_source = expected_source.replace(old_package, new_package, 1)
                require(not (ROOT / (root + PREFIX.replace(".", "/") + "/" + relative)).exists(),
                        "Retired serialization helper remains: " + relative)
            # These exact Java imports were relocated during utility ownership work.
            # No fields, methods, codecs or other occurrences are normalized.
            for old_import, new_import in (
                ("import com.niefigger.hub.ktx.NetsKt;", "import com.niefigger.hub.util.network.NetsKt;"),
                ("import com.niefigger.hub.ktx.KryosKt;", "import com.niefigger.hub.util.serialization.KryosKt;"),
                ("import com.niefigger.hub.ktx.Logs;", "import com.niefigger.hub.util.logging.Logs;"),
                ("import com.niefigger.hub.utils.JavaUtil;", "import com.niefigger.hub.util.JavaUtil;"),
            ):
                if old_import in expected_source:
                    require(expected_source.count(old_import) == 1,
                            "Duplicate historical serialization import: " + relative)
                    expected_source = expected_source.replace(old_import, new_import, 1)
            require(source_matches(actual, expected_source, destination),
                    "Serialization source changed: " + destination)
            require(not re.search(r"\b(?:writeClassAndObject|readClassAndObject|writeClass|readClass|ObjectOutputStream|ObjectInputStream)\b", actual),
                    "Review class-name-dependent serialization: " + destination)
    require(len(expected) >= 30, "Incomplete serialization baseline inventory")
    print(f"Serialization contract: {len(expected)} source files unchanged apart from namespace")
    main = read(root + PREFIX.replace(".", "/") + "/ui/MainActivity.kt")
    for fragment in ('it.getInt("hub_ui_state_schema", 0) == 1',
                     "val restoredState = compatibleUiState(savedInstanceState)",
                     "super.onCreate(restoredState)",
                     'val restoredFragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment\n        if (restoredFragment == null) {\n            displayFragmentWithId(R.id.nav_configuration)\n        } else {\n            publishNavigation(restoredFragment)\n        }',
                     'outState.putInt("hub_ui_state_schema", 1)',
                     "compatibleUiState(savedInstanceState)?.let { super.onRestoreInstanceState(it) }",
                     'outState.putInt("hub_drawer_selection", destinationId(displayed) ?: drawerSelection.value)',
                     "(supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment)?.let(::publishNavigation)"):
        require(fragment in main, "Missing transient launcher state fence: " + fragment)
    print("Launcher transient saved-state fence verified")



def verify_backup_contract():
    # Backup version 1 stores typed raw Parcel payloads, not writeParcelable
    # class metadata. Keep the existing envelope, graph validation, typed
    # decoders and rollback implementation unchanged during the rebrand.
    selected = {
        "database/BackupAssets.kt", "database/BackupBoundedWriter.kt",
        "database/BackupImportPlan.kt", "database/BackupProfileGraph.kt",
        "database/BackupRestore.kt", "database/BackupRoutePolicy.kt",
        "database/BackupRuntimePolicy.kt", "database/RouteProfiles.kt",
        "database/ParcelizeBridge.java", "database/preference/KeyValuePair.kt",
        "ui/BackupFragment.kt", "ui/RouteProfilesActivity.kt", "ktx/ExportDocuments.kt",
    }
    tests = {
        "database/BackupAssetsTest.kt", "database/BackupBoundedWriterTest.kt",
        "database/BackupImportPlanTest.kt", "database/BackupProfileGraphTest.kt",
        "database/BackupRoutePolicyTest.kt", "database/BackupRuntimePolicyTest.kt",
        "database/RouteProfilesBackupTest.kt", "ktx/ExportDocumentsTest.kt",
    }
    def normalized(code):
        for ns in OLD:
            code = code.replace(ns, PREFIX)
        return rename_native_bridge(rename_themes(rename_top_bar(rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application(code))))))))
    old = OLD[0].replace(".", "/")
    new = PREFIX.replace(".", "/")
    # Report every mismatched source in this inventory, without accepting any
    # mismatches or skipping the subsequent backup envelope checks.
    from audit_architecture import (
        read_sources, reconstruct_backup_preference_merge, reconstruct_backup_ui_layout,
        apply_logging_final_d5, apply_reviewed_ui_changes, apply_reviewed_localized_messages,
        apply_small_ui_helper_imports, apply_dialog_extension_imports, apply_coroutine_ui_imports,
        apply_logging_ui_d1, apply_logging_wildcard_d4, apply_network_explicit_d2,
        apply_format_defaults_caller, apply_format_profile_caller, apply_utils_caller,
    )
    from audit_parent_layout import replay_reviewed_commit
    sources = read_sources()
    mismatches = []
    for source_set, paths in (("main", selected), ("test", tests)):
        root = "app/src/" + source_set + "/java/"
        for path in sorted(paths):
            before = git("show", BASELINE + ":" + root + old + "/" + path)
            expected = normalized(before)
            destination = root + new + "/" + path
            if source_set == "main":
                expected = apply_reviewed_storage_codec_changes(expected, path)
                if path == "database/BackupAssets.kt":
                    expected = apply_logging_final_d5(expected, path)
                elif path == "database/BackupRestore.kt":
                    expected = reconstruct_backup_preference_merge(expected, sources)
                elif path == "database/BackupRuntimePolicy.kt":
                    expected = apply_parent_moves(expected, destination)
                elif path == "ui/BackupFragment.kt":
                    expected = reconstruct_backup_ui_layout(expected, sources)
                    expected = apply_small_ui_helper_imports(expected, path)
                    expected = apply_dialog_extension_imports(expected, path)
                    expected = apply_coroutine_ui_imports(expected, path)
                    expected = apply_logging_ui_d1(expected, path)
                    expected = apply_logging_wildcard_d4(expected, path)
                    expected = apply_logging_final_d5(expected, path)
                    expected = apply_network_explicit_d2(expected, path)
                    expected = apply_format_defaults_caller(expected, path)
                    expected = apply_format_profile_caller(expected, path)
                    expected = apply_reviewed_localized_messages(apply_utils_caller(expected, destination), path)
                    expected = apply_reviewed_ui_changes(expected, path)
                elif path == "ui/RouteProfilesActivity.kt":
                    for commit in ("4c270bb0201dba30932cc2715c0c8ebfac095a0d", "1e9f7cb57526c1ed6895f6a4a67edf307438b764"):
                        expected = replay_reviewed_commit(expected, destination, commit)
            if path in ("ktx/ExportDocuments.kt", "ktx/ExportDocumentsTest.kt"):
                original = destination
                destination = root + new + "/" + path.replace("ktx/", "util/documents/", 1)
                require(not (ROOT / original).exists(), "Retired export document source remains: " + original)
                old_package = "package " + PREFIX + ".ktx\n"
                require(expected.count(old_package) == 1, "Historical export document package anchor mismatch: " + path)
                expected = expected.replace(old_package, "package " + PREFIX + ".util.documents\n", 1)
                if source_set == "main":
                    expected = apply_reviewed_ui_changes(expected, "util/documents/ExportDocuments.kt")
            if not (ROOT / destination).is_file():
                mismatches.append("Missing source: " + destination)
            elif not source_matches(read(destination), expected, destination):
                mismatches.append(path)
    require(not mismatches, "Backup implementation/test changed: " + ", ".join(mismatches))

    root = "app/src/main/java/" + new + "/"
    export = read(root + "ui/BackupFragment.kt")
    importer = read(root + "database/BackupImportPlan.kt")
    for marker in ('writer.name("version").value(1L)', "writeToParcel(parcel, 0)",
                   "parcel.marshall()", 'writer.name("profiles")', 'writer.name("groups")',
                   'writer.name("rules")', 'writer.name("settings")',
                   'writer.name("routingProfilesV1")', 'writer.name("dnsRulesV1")',
                   'writer.name("assetsV1")'):
        require(marker in export, "Backup V1 export marker missing: " + marker)
    for marker in ("version.toDouble() == 1.0", "parcel.unmarshall(bytes, 0, bytes.size)",
                   "parcel.dataAvail() == 0", "KryoConverters.deserializeBackup(ProxyEntity()",
                   "KryoConverters.deserializeBackup(ProxyGroup()", "ParcelizeBridge.createRule(it)",
                   "KeyValuePair.CREATOR.createFromParcel(it)", "BackupProfileGraph.validate",
                   "RouteProfiles.decodeBackup", "BackupRuntimePolicy.validate",
                   "BackupAssets.decode"):
        require(marker in importer, "Backup V1 import marker missing: " + marker)
    require(not re.search(r"\b(?:writeParcelable|readParcelable|writeClassAndObject|readClassAndObject|Class\.forName)\s*\(",
                          export + importer),
            "Review class-name-dependent backup encoding")
    for filename in ("backup_descriptor.xml", "backup_rules.xml"):
        path = "app/src/main/res/xml/" + filename
        require(read(path) == git("show", BASELINE + ":" + path),
                "Android backup rules changed: " + filename)
    print(f"Backup V1 contract: {len(selected)} implementation files, {len(tests)} test files and 2 XML rules verified")



def verify_external_plugin_contract():
    root = "app/src/main/java/"
    new = PREFIX.replace(".", "/") + "/"
    # Normalize source namespaces, but explicitly retain public plugin literals.
    preserved = (
        "io.nekohasekai.sagernet.plugin.",
        "io.nekohasekai.sagernet.plugin.ACTION_NATIVE_PLUGIN",
        "io.nekohasekai.sagernet.plugin.id",
        "io.nekohasekai.sagernet.plugin.executable_path",
        "io.nekohasekai.sagernet.plugin.trojan_go",
        "io.nekohasekai.sagernet",
    )
    files = {
        "plugin/Plugins.kt": OLD[1],
        "plugin/PluginManager.kt": OLD[0],
        "fmt/PluginEntry.kt": OLD[0],
        "utils/PackageCache.kt": OLD[0],
        "bg/GuardedProcessPool.kt": OLD[0],
        "bg/proto/BoxInstance.kt": OLD[0],
        "bg/proto/ProxyInstance.kt": OLD[0],
        "bg/proto/RootProxyInstance.kt": OLD[0],
        "bg/proto/TestInstance.kt": OLD[0],
        "fmt/ConfigBuilder.kt": OLD[0],
        "fmt/hysteria/HysteriaFmt.kt": OLD[0],
        "fmt/trojan_go/TrojanGoNativeFmt.kt": OLD[0],
        "proxy/neko/NekoBean.java": OLD[1],
        "proxy/config/ConfigBean.java": OLD[1],
    }
    from audit_architecture import (
        apply_logging_service_c1, apply_logging_service_c2, apply_logging_infra_c3,
        apply_logging_wildcard_d2, apply_logging_java_import,
        apply_coroutine_caller_imports, apply_coroutine_lifecycle_imports,
        apply_network_explicit_d1, apply_network_explicit_d2, apply_network_wildcard_e1,
        apply_network_wildcard_e2, apply_format_defaults_caller, apply_format_json_caller,
        apply_format_profile_caller, apply_utils_caller,
        read_sources, reconstruct_root_proxy_recovery, verify_config_builder_entry,
    )
    sources = read_sources()
    mismatches = []
    for name, namespace in files.items():
        old = git("show", BASELINE + ":" + root + namespace.replace(".", "/") + "/" + name)
        expected = old
        for ns in OLD:
            expected = expected.replace(ns, PREFIX)
        if name in ("plugin/Plugins.kt", "fmt/PluginEntry.kt"):
            for literal in preserved:
                if '"' + literal + '"' in old:
                    expected = expected.replace('"' + literal.replace(OLD[0], PREFIX) + '"', '"' + literal + '"')
        path = root + new + rename_legacy_bean(name)
        expected = rename_native_bridge(rename_themes(rename_top_bar(rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application(expected))))))))
        destination = current_path(path)
        relative = rename_legacy_bean(name)
        try:
            # Reuse the exact, path-scoped relocation rules from the architecture audit.
            if relative == "fmt/ConfigBuilder.kt":
                verify_config_builder_entry(sources, historical=expected)
                continue
            if relative == "bg/proto/RootProxyInstance.kt":
                expected = reconstruct_root_proxy_recovery(expected, sources)
            if relative == "bg/GuardedProcessPool.kt":
                old_import = "import " + PREFIX + ".ktx.LogRedactor\n"
                require(expected.count(old_import) == 1, "Historical plugin redactor import mismatch")
                expected = expected.replace(old_import, "import " + PREFIX + ".util.logging.LogRedactor\n", 1)
            for migration in (
                apply_coroutine_caller_imports, apply_coroutine_lifecycle_imports,
                apply_logging_service_c1, apply_logging_service_c2, apply_logging_infra_c3,
                apply_logging_wildcard_d2, apply_network_explicit_d1, apply_network_explicit_d2,
                apply_network_wildcard_e1, apply_network_wildcard_e2,
                apply_format_defaults_caller, apply_format_json_caller, apply_format_profile_caller,
            ):
                expected = migration(expected, relative)
            expected = apply_logging_java_import(expected, path)
            expected = apply_utils_caller(expected, path)
            if not source_matches(read(destination), expected, destination):
                mismatches.append(name)
        except (SystemExit, FileNotFoundError) as exc:
            print("External plugin source mismatch:", name, exc)
            mismatches.append(name)
    require(not mismatches, "External plugin contract changed: " + ", ".join(mismatches))

    manifest_path = "app/src/main/AndroidManifest.xml"
    previous = ET.fromstring(git("show", BASELINE + ":" + manifest_path))
    current = ET.fromstring(read(manifest_path))
    def query_contract(node):
        queries = node.find("queries")
        require(queries is not None, "Missing package visibility queries")
        return ET.tostring(queries)
    require(query_contract(previous) == query_contract(current), "Plugin package visibility queries changed")
    def permission_contract(node):
        return sorted(ET.tostring(n) for n in node.findall("uses-permission"))
    require(permission_contract(previous) == permission_contract(current), "Manifest permission contract changed")
    print(f"External plugin contract: {len(files)} source files, package visibility and permissions verified")



def verify_application_identity():
    path = "app/src/main/java/com/niefigger/hub/"
    require(not (ROOT / (path + "SagerNet.kt")).exists(), "Old Application file remains")
    actual = read(path + "NieFiggerHub.kt")
    previous = git("show", "ddf9a1fe908913c3281f9459446c808b0a09d408:" + path + "SagerNet.kt")
    from audit_architecture import (apply_coroutine_caller_imports, apply_logging_service_c1,
                                    apply_logging_hub_qualified_followup, apply_utils_caller)
    expected = rename_native_bridge(rename_themes(rename_top_bar(rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application(previous))))))))
    expected = apply_coroutine_caller_imports(expected, "NieFiggerHub.kt")
    expected = apply_logging_service_c1(expected, "NieFiggerHub.kt")
    expected = apply_logging_hub_qualified_followup(expected, "NieFiggerHub.kt")
    state_anchor = "package " + PREFIX + "\n\n"
    require(expected.count(state_anchor) == 1 and expected.count("DataStore.serviceState") == 3,
            "Historical application runtime-state anchors changed")
    expected = expected.replace(state_anchor, state_anchor + "import " + PREFIX + ".bg.ProcessRuntimeState\n", 1)
    expected = expected.replace("DataStore.serviceState", "ProcessRuntimeState.serviceState")
    expected = apply_utils_caller(expected, path + "NieFiggerHub.kt")
    require(source_matches(actual, expected, path + "NieFiggerHub.kt"), "Application behavior changed")
    manifest = ET.fromstring(read("app/src/main/AndroidManifest.xml"))
    require(manifest.find("application").get(ANDROID + "name") == PREFIX + ".NieFiggerHub",
            "Manifest Application identity mismatch")
    require("class NieFiggerHub : Application()" in actual, "Missing renamed Application")
    # Independently check every retained token against exact lines from the
    # pre-rebrand source. Do not rely on the transformation's idempotence.
    allowed = {
        path + "fmt/SrsSourcePolicy.kt",
        path + "plugin/Plugins.kt",
        path + "ui/AssetsActivity.kt",
        path + "ui/assets/OnlineSrsPicker.kt",
        "app/src/test/java/com/niefigger/hub/fmt/SrsMetadataTest.kt",
        "app/src/test/java/com/niefigger/hub/fmt/SrsSourcePolicyTest.kt",
    }
    previous_ref = "ddf9a1fe908913c3281f9459446c808b0a09d408"
    retained_count = 0

    for source in git("ls-files", "-z", "app/src", "buildScript/experiments",
                      "buildScript/test/transport-jvm", "buildSrc").split("\0"):
        if not source.endswith((".kt", ".java", ".kts")) or not (ROOT / source).is_file():
            continue
        content = read(source)
        require(rename_application(content) == content, "Unmigrated Application reference: " + source)
        residual = [line for line in content.splitlines() if re.search(r"\bSagerNet\b", line)]
        if residual:
            require(source in allowed, "Unexpected retained Application token: " + source)
            historical_source = path + "ui/OnlineSrsPicker.kt" if source == path + "ui/assets/OnlineSrsPicker.kt" else source
            original_lines = git("show", previous_ref + ":" + historical_source).splitlines()
            if source == path + "ui/AssetsActivity.kt":
                old_label = '                            .setTitle("Select SRS for " + if (provider == 0) "SagerNet" else "RunetFreedom")'
                new_label = '                            .setTitle(getString(R.string.srs_select_for_provider, if (provider == 0) "SagerNet" else "RunetFreedom"))'
                require(original_lines.count(old_label) == 1, "Historical provider label anchor missing")
                original_lines[original_lines.index(old_label)] = new_label
            expected_lines = [line for line in original_lines if re.search(r"\bSagerNet\b", line)
                              and line in residual]
            require(residual == expected_lines, "Reviewed external label changed: " + source)
            retained_count += len(residual)
        require(not re.search(r"(?m)^\s*import\s+com\.niefigger\.hub\.SagerNet(?:\s|$)", content),
                "Old Application import: " + source)
    require(retained_count == 15, f"Unexpected retained external brand inventory: {retained_count}")
    print(f"Application identity and implementation references verified; {retained_count} reviewed external-label lines retained")



def verify_connection_identity():
    path = "app/src/main/java/com/niefigger/hub/bg/"
    require(not (ROOT / (path + "SagerConnection.kt")).exists(), "Old connection source remains")
    previous = git("show", "01e8fe2faf820c3ea9c5f52f8cd061c6670cbfcd:" + path + "SagerConnection.kt")
    from audit_architecture import apply_coroutine_caller_imports, apply_utils_caller
    expected = apply_coroutine_caller_imports(rename_binder(rename_connection(previous)), "bg/HubConnection.kt")
    require(expected.count("DataStore.serviceState = s") == 1, "Historical connection state assignment changed")
    expected = expected.replace("DataStore.serviceState = s", "ProcessRuntimeState.serviceState = s", 1)
    expected = apply_utils_caller(expected, path + "HubConnection.kt")
    require(source_matches(read(path + "HubConnection.kt"), expected, path + "HubConnection.kt"),
            "Connection class behavior changed beyond identifier rename")
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bSagerConnection\b", read(source)),
                "Unmigrated connection identifier: " + source)
    print("HubConnection: exact original implementation and zero old runtime identifiers verified")



def verify_database_identity():
    root = "app/src/main/java/com/niefigger/hub/database/"
    previous = git("show", "a512b37366eef7d324125a1c63d7deef7024058e:" + root + "SagerDatabase.kt")
    require(read(root + "HubDatabase.kt") == rename_database(previous),
            "Room builder changed beyond class rename")
    require(not (ROOT / (root + "SagerDatabase.kt")).exists(), "Old database class remains")
    require(not (ROOT / "app/schemas/com.niefigger.hub.database.SagerDatabase").exists(),
            "Old Room schema directory remains")
    require('const val DB_PROFILE = "sager_net.db"' in read("app/src/main/java/com/niefigger/hub/Constants.kt"),
            "Profile database filename changed")
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bSagerDatabase(?=\b|_)", read(source)),
                "Unmigrated database identifier: " + source)
    print("HubDatabase: exact builder, unchanged database filename and historical schema mapping verified")



def verify_reviewed_base_service(historical):
    """Preserve the full legacy source through the reviewed service extraction chain."""
    path = "app/src/main/java/com/niefigger/hub/bg/BaseService.kt"
    historical = rename_utilities(relocate_protocol_formats(rename_native_bridge(rename_binder(historical))))
    for old, new, count in (
        ("com.niefigger.hub.bg.core.resetCoreConnections()", "resetCoreConnections()", 3),
        ("DataStore.serviceState", "ProcessRuntimeState.serviceState", 1),
        ("DataStore.baseService", "ProcessRuntimeState.baseService", 5),
        ("DataStore.vpnService", "ProcessRuntimeState.vpnService", 4),
    ):
        require(historical.count(old) == count, "Historical BaseService anchor mismatch: " + old)
        historical = historical.replace(old, new)
    checkpoint = "649f31d6e92db2b17374af3b8c0fc97f1c3c34cd"
    require(source_matches(historical, git("show", checkpoint + ":" + path), path + " (pre-extraction checkpoint)"),
            "Historical BaseService differs from pre-extraction checkpoint")
    expected = replay_reviewed_path_changes(historical, path, (
        "488f3a1e0d4ad9964ed29dd9e7f70fd30be70b61",
        "ca5deb256922b553f0cbdafab150bc9fcf898f1a",
        "50262f8fd095c3c4213019982408a56704386767",
        "0bca9ecfe074009f9634a4bf4a831a4de668e7af",
        "b2591af997037a582f80663481f9a95cbe704934",
        "49446ebaf5708ff2a743ab01c9819adb956df774",
        "d94fb5981999aa420e61df6f94bc1a518d31f133",
        "82930a70c0b5114061d6d1332ad979b8b2e9789c",
    ))
    from audit_architecture import (
        apply_utils_caller, read_sources, verify_service_state_abi,
        verify_dashboard_query_boundary, verify_selector_boundary,
        verify_binder_callback_boundary, verify_receiver_boundary,
        verify_network_observation_boundary, verify_resource_cleanup_boundary,
        verify_session_lifecycle_boundary, verify_base_service_owner_contract,
        verify_core_boundary, verify_migrated_runtime_consumers,
    )
    require(source_matches(read(path), apply_utils_caller(expected, path), path),
            "BaseService facade changed beyond reviewed extraction and utility moves")
    sources = read_sources()
    for check in (verify_service_state_abi, verify_dashboard_query_boundary,
                  verify_selector_boundary, verify_binder_callback_boundary,
                  verify_receiver_boundary, verify_network_observation_boundary,
                  verify_resource_cleanup_boundary, verify_session_lifecycle_boundary,
                  verify_base_service_owner_contract, verify_core_boundary,
                  verify_migrated_runtime_consumers):
        check(sources)


def verify_binder_identity():
    previous_ref = "f34fb8cd7d25bb5cce0ced2ce3517efdd25b5862"
    root = "app/src/main/aidl/com/niefigger/hub/aidl/"
    for old in ("ISagerNetService.aidl", "ISagerNetServiceCallback.aidl",
                "SpeedDisplayData.aidl", "TrafficData.aidl"):
        before = git("show", previous_ref + ":" + root + old)
        require(read(root + rename_binder(old)) == rename_binder(before),
                "AIDL method/parcel declaration changed: " + old)
        if rename_binder(old) != old:
            require(not (ROOT / (root + old)).exists(), "Duplicate old AIDL: " + old)
    java = "app/src/main/java/com/niefigger/hub/"
    for name in ("bg/BaseService.kt", "bg/HubConnection.kt", "aidl/SpeedDisplayData.kt", "aidl/TrafficData.kt"):
        historical = git("show", previous_ref + ":" + java + name)
        if name == "bg/BaseService.kt":
            verify_reviewed_base_service(historical)
        else:
            expected = rename_utilities(relocate_protocol_formats(rename_native_bridge(rename_binder(historical))))
            if name == "bg/HubConnection.kt":
                from audit_architecture import apply_coroutine_caller_imports, apply_utils_caller
                expected = apply_coroutine_caller_imports(expected, name)
                require(expected.count("DataStore.serviceState = s") == 1, "Historical Binder state publication changed")
                expected = expected.replace("DataStore.serviceState = s", "ProcessRuntimeState.serviceState = s", 1)
                expected = apply_utils_caller(expected, java + name)
            require(source_matches(read(java + name), expected, java + name),
                    "Binder endpoint behavior or parcel format changed: " + name)
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bISagerNetService(Callback)?\b", read(source)),
                "Unmigrated Binder interface: " + source)
    print("IHubService and IHubServiceCallback: exact declarations, endpoints and parcel layouts verified")



def verify_reviewed_config_builder(historical):
    """Connect the older namespace fixture to the exact pre-extraction source.

    The architecture guard compares the complete current generator and the
    extracted policies; it also requires the normalized historical input to
    match its pinned pre-extraction checkpoint. No current snapshot is accepted.
    """
    from audit_architecture import read_sources, verify_config_builder_entry
    verify_config_builder_entry(read_sources(), historical=historical)


def verify_reviewed_configuration_fragment(historical):
    """Connect the legacy caller to the exact UI-entry extraction checkpoint."""
    path = "app/src/main/java/com/niefigger/hub/ui/ConfigurationFragment.kt"
    for old, new, count in (
        ("import com.niefigger.hub.ktx.parcelableCompat\n", "import com.niefigger.hub.bg.ProcessRuntimeState\nimport com.niefigger.hub.ktx.parcelableCompat\n", 1),
        ("import com.niefigger.hub.ui.profile.ChainSettingsActivity\n", "import com.niefigger.hub.ui.profile.ChainSettingsActivity\nimport com.niefigger.hub.ui.profile.settingIntent\n", 1),
        ("DataStore.runningTest", "ProcessRuntimeState.runningTest", 9),
        ("DataStore.serviceState", "ProcessRuntimeState.serviceState", 5),
    ):
        require(historical.count(old) == count, "Historical ConfigurationFragment anchor mismatch: " + old)
        historical = historical.replace(old, new)
    require(source_matches(historical, git("show", "031ea4ddfdfc3a7c3de7cb3edb167e8099d8900a:" + path), path + " (pre-extraction checkpoint)"),
            "Historical ConfigurationFragment differs from UI entry checkpoint")
    from audit_architecture import read_sources, verify_ui_entry_checkpoint
    verify_ui_entry_checkpoint(read_sources())


def verify_legacy_plugin_identity():
    previous_ref = "8c5f9bd5e74772f1b2f1328643e03a25a058a026"
    root = "app/src/main/java/com/niefigger/hub/"
    for old in ("proxy/neko/NekoBean.java", "database/ProxyEntity.kt", "fmt/KryoConverters.java",
                "fmt/ConfigBuilder.kt", "ui/ConfigurationFragment.kt", "database/BackupProfileGraph.kt"):
        from audit_architecture import apply_logging_java_import, apply_utils_caller
        destination = root + rename_legacy_bean(old)
        expected = rename_native_bridge(rename_themes(rename_top_bar(rename_legacy_bean(git("show", previous_ref + ":" + root + old)))))
        if old == "proxy/neko/NekoBean.java":
            expected = apply_utils_caller(apply_logging_java_import(expected, destination), destination)
        elif old == "database/ProxyEntity.kt":
            expected = apply_reviewed_entity_changes(expected, old)
        elif old == "fmt/KryoConverters.java":
            anchor = "import " + PREFIX + ".ktx.KryosKt;"
            require(expected.count(anchor) == 1, "Historical Kryo converter import missing")
            expected = expected.replace(anchor, "import " + PREFIX + ".util.serialization.KryosKt;", 1)
            expected = apply_utils_caller(apply_logging_java_import(expected, destination), destination)
        if old == "fmt/ConfigBuilder.kt":
            verify_reviewed_config_builder(expected)
        elif old == "ui/ConfigurationFragment.kt":
            verify_reviewed_configuration_fragment(expected)
        else:
            require(source_matches(read(destination), expected, destination), "Legacy plugin compatibility changed: " + old)
    require(not (ROOT / (root + "proxy/neko/NekoBean.java")).exists(), "Old decoder class remains")
    entity = read(root + "database/ProxyEntity.kt")
    require("const val TYPE_NEKO = 999" in entity and "var nekoBean: LegacyPluginBean? = null" in entity,
            "Legacy plugin numeric type or Room column changed")
    bean = read(root + "proxy/legacy/LegacyPluginBean.java")
    require('"moe.matsuri.plugin.donotexist"' in bean and 'return "invalid";' in bean,
            "Legacy plugin sentinel or unsupported classification changed")
    config = read(root + "fmt/ConfigBuilder.kt")
    require("require(proxy.type != ProxyEntity.TYPE_NEKO)" in config and
            "validateBuildChain(profileList)" in config and
            "profileList.none { it.type == ProxyEntity.TYPE_NEKO }" in read(root + "fmt/ProxyChainTransportDescription.kt") and
            "hops.any { hop -> hop.type == ProxyEntity.TYPE_NEKO }" in config,
            "Non-runnable legacy plugin rejection changed")
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bNekoBean\b", read(source)),
                "Unmigrated legacy plugin class: " + source)
    print("LegacyPluginBean: original decoder, type 999, Room column and runtime rejection verified")



def verify_reviewed_about_fragment(historical):
    from audit_architecture import (apply_small_ui_helper_imports, apply_coroutine_ui_imports,
                                    apply_logging_wildcard_d4, apply_utils_caller, apply_reviewed_ui_changes)
    relative = "ui/AboutFragment.kt"
    path = "app/src/main/java/com/niefigger/hub/" + relative
    expected = apply_small_ui_helper_imports(historical, relative)
    expected = apply_coroutine_ui_imports(expected, relative)
    expected = apply_logging_wildcard_d4(expected, relative)
    expected = apply_utils_caller(expected, path)
    expected = apply_reviewed_ui_changes(expected, relative)
    require(source_matches(read(path), expected, path), "About UI changed beyond reviewed imports and simplification")


def verify_reviewed_main_activity(historical):
    from audit_architecture import read_sources, verify_ui_entry_checkpoint
    path = "app/src/main/java/com/niefigger/hub/ui/MainActivity.kt"
    for old, new, count in (
        ("package " + PREFIX + ".ui\n\n", "package " + PREFIX + ".ui\n\nimport " + PREFIX + ".bg.ProcessRuntimeState\n", 1),
        ("import " + PREFIX + ".group.GroupInterfaceAdapter\n", "", 1),
        ("DataStore.serviceState", "ProcessRuntimeState.serviceState", 10),
    ):
        require(historical.count(old) == count, "Historical MainActivity anchor mismatch: " + old)
        historical = historical.replace(old, new)
    checkpoint = "031ea4ddfdfc3a7c3de7cb3edb167e8099d8900a"
    require(source_matches(historical, git("show", checkpoint + ":" + path), path + " (pre-extraction checkpoint)"),
            "Historical MainActivity differs from UI entry baseline")
    verify_ui_entry_checkpoint(read_sources())


def verify_top_bar_identity():
    previous_ref = "7dde98906d4375369e3993cc9168a195c608117f"
    root = "app/src/main/java/com/niefigger/hub/"
    old = root + "ui/compose/VladTopAppBar.kt"
    require(not (ROOT / old).exists(), "Old Compose top bar file remains")
    # Verify every historical caller as well as the component definition.
    output = git("grep", "-l", "-w", "VladTopAppBar", previous_ref, "--", "app/src")
    for entry in output.splitlines():
        path = entry.split(":", 1)[1]
        destination = rename_top_bar(path)
        expected = rename_utilities(relocate_protocol_formats(rename_native_bridge(rename_themes(rename_top_bar(git("show", previous_ref + ":" + path))))))
        if destination == root + "ui/AboutFragment.kt":
            verify_reviewed_about_fragment(expected)
        elif destination == root + "ui/LogcatFragment.kt":
            verify_reviewed_logcat_fragment(expected)
        elif destination in (root + "ui/NativeProtonFragment.kt", root + "ui/NativeWarpFragment.kt"):
            from audit_architecture import read_sources, verify_export_document_layout
            checkpoint = "2b7647c78f28b382263dd9d8b687f04e0af78049"
            require(source_matches(expected, git("show", checkpoint + ":" + destination), destination + " (pre-extraction checkpoint)"),
                    "Historical generator top bar caller differs from document baseline: " + destination)
            verify_export_document_layout(read_sources())
        elif destination in (root + "ui/AssetsActivity.kt", root + "ui/BackupFragment.kt", root + "ui/RouteFragment.kt"):
            from audit_architecture import read_sources, verify_ui_entry_checkpoint
            checkpoint = "031ea4ddfdfc3a7c3de7cb3edb167e8099d8900a"
            require(source_matches(expected, git("show", checkpoint + ":" + destination), destination + " (pre-extraction checkpoint)"),
                    "Historical UI caller differs from UI entry baseline: " + destination)
            verify_ui_entry_checkpoint(read_sources())
        else:
            if destination == root + "ui/SettingsFragment.kt":
                expected = apply_parent_moves(expected, destination)
            elif destination.startswith(root + "ui/compose/") and destination.rsplit("/", 1)[-1] in (
                "ChainProfileScreen.kt", "CustomConfigProfileScreen.kt", "WireGuardProfileScreen.kt",
                "VlessProfileScreen.kt", "TlsProxyScreen.kt", "MieruProfileScreen.kt",
                "NaiveProfileScreen.kt", "QuicProfileScreen.kt", "SshProfileScreen.kt", "TrojanGoProfileScreen.kt", "SimpleProxyScreen.kt",
            ):
                # Replay only reviewed editor ownership and localization changes;
                # the complete historical caller remains the input to each step.
                name = destination.rsplit("/", 1)[-1]
                commits = {
                    "CustomConfigProfileScreen.kt": ("3e0fe97ba6e6474dee432e5a775bb4c469b37e9a",),
                    "WireGuardProfileScreen.kt": ("2aa3e0a5b2620d05728801ec62b281845083d25a",),
                }.get(name, ())
                if name in ("ChainProfileScreen.kt", "CustomConfigProfileScreen.kt", "WireGuardProfileScreen.kt", "VlessProfileScreen.kt"):
                    commits += ("7f6367770c19e2e21416d1a60c1e780cbea8a374",)
                commits += ("1e9f7cb57526c1ed6895f6a4a67edf307438b764",)
                if name == "VlessProfileScreen.kt":
                    commits += ("ef4045e845a7ca0f984744f111e8125606372f4d",)
                expected = replay_reviewed_path_changes(expected, destination, commits)
            elif destination == root + "ui/compose/HubTopAppBar.kt":
                # Accessibility labels now use the selected application locale.
                for old, new in (
                    ("package " + PREFIX + ".ui.compose\n\n", "package " + PREFIX + ".ui.compose\n\nimport androidx.compose.ui.res.stringResource\n"),
                    ('if (onBack != null) "Back" else "Open navigation menu"', "if (onBack != null) stringResource(R.string.sc_ui_back) else stringResource(R.string.ui_open_navigation_menu)"),
                    ('painterResource(R.drawable.ic_baseline_more_vert_24), "More options"', "painterResource(R.drawable.ic_baseline_more_vert_24), stringResource(R.string.ui_more_options)"),
                ):
                    require(expected.count(old) == 1, "Historical top bar accessibility anchor mismatch: " + old)
                    expected = expected.replace(old, new, 1)
            require(source_matches(read(destination), expected, destination), "Compose top bar or caller changed beyond rename: " + path)
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bVladTopAppBar\b", read(source)),
                "Unmigrated Compose top bar identifier: " + source)
    print("HubTopAppBar: exact original implementation and all historical callers verified")



def verify_build_metadata_identity():
    previous = "65a40130b1769df2dfa40629d0f4b7b0e953763f"
    require(not (ROOT / "nb4a.properties").exists(), "Old build metadata file remains")
    from audit_parent_layout import replay_reviewed_commit
    metadata = git("show", previous + ":nb4a.properties")
    for commit in ("4857f990593564b5e12de5eab826ce884ca4d76a", "97504655ecfa73ab744029a43e280982124659b4"):
        metadata = replay_reviewed_commit(metadata, "hub.properties", commit)
    require(source_matches(read("hub.properties"), metadata, "hub.properties"),
            "Build metadata values changed during filename rename")
    require(read("settings.gradle.kts") == git("show", previous + ":settings.gradle.kts").replace(
            'rootProject.name = "NB4A"', 'rootProject.name = "NieFiggerHub"'),
            "Gradle project settings changed beyond name")
    for path in ("buildSrc/src/main/kotlin/Helpers.kt", "app/build.gradle.kts"):
        expected = git("show", previous + ":" + path).replace("nb4a.properties", "hub.properties")
        commits = ("97504655ecfa73ab744029a43e280982124659b4",) if path.endswith("Helpers.kt") else (
            "b2eda4b3d3314c7f6b6762a9b42535f382393d4b", "14a5a7c63a2773344ff5e8061b3d3cf51a0f52ff",
            "764f414735971d2a597c4e6d3bf0047c1fa5b241", "4687b40f2f0b82a88a6e9a9854eaa6b67221cb5e")
        expected = replay_reviewed_path_changes(expected, path, commits)
        require(source_matches(read(path), expected, path), "Build/version/signing configuration changed: " + path)
    for path in git("ls-files", "-z", "app", "buildSrc", ".github/workflows", "buildScript").split("\0"):
        if not path.endswith((".kt", ".kts", ".gradle", ".yml", ".yaml", ".sh", ".py", ".xml", ".properties")):
            continue
        if path == "buildScript/test/verify_namespace_contract.py":
            continue
        require("nb4a.properties" not in read(path), "Stale metadata filename: " + path)
    print("Build metadata: identical values, signing setup and version policy; renamed project and file verified")



def apply_reviewed_manifest_locale(expected):
    """Retain all component declarations, admitting only the reviewed locale configuration."""
    anchor = '        android:label="@string/app_name"\n        android:largeHeap="true"'
    activity = '        <activity\n            android:name="com.niefigger.hub.ui.BlankActivity"'
    require(expected.count(anchor) == 1 and expected.count(activity) == 1,
            "Historical locale manifest anchors changed")
    expected = expected.replace(anchor, '        android:label="@string/app_name"\n        android:localeConfig="@xml/app_locales"\n        android:largeHeap="true"', 1)
    expected = expected.replace(activity,
        '        <service\n            android:name="androidx.appcompat.app.AppLocalesMetadataHolderService"\n            android:enabled="false"\n            android:exported="false">\n            <meta-data android:name="autoStoreLocales" android:value="true" />\n        </service>\n\n' + activity, 1)
    return expected


def verify_theme_identity():
    previous_ref = "97b04e2b122572fdddeed97bb97adb3e408c2903"
    # Enumerate every previously referenced internal style, including XML and
    # generated Kotlin R.style names; compare complete sources, not just counts.
    count = 0
    for path in git("ls-tree", "-r", "--name-only", previous_ref, "--", "app/src").splitlines():
        if not path.endswith((".xml", ".kt", ".java")):
            continue
        before = git("show", previous_ref + ":" + path)
        after = rename_themes(before)
        if before != after:
            expected = rename_utilities(relocate_protocol_formats(rename_native_bridge(after)))
            if path == "app/src/main/AndroidManifest.xml":
                expected = apply_reviewed_manifest_locale(expected)
            if path == "app/src/main/java/com/niefigger/hub/ui/MainActivity.kt":
                verify_reviewed_main_activity(expected)
            elif path == "app/src/main/java/com/niefigger/hub/utils/Theme.kt":
                from audit_architecture import apply_utils_caller
                require(source_matches(read(current_path(path)), apply_utils_caller(expected, path), current_path(path)),
                        "Theme mapping changed beyond reviewed utility and package moves")
            else:
                require(source_matches(read(current_path(path)), apply_parent_moves(expected, path), current_path(path)),
                        "Theme consumer changed beyond resource rename and reviewed move: " + path)
            count += 1
    for path in ("app/src/main/java/com/niefigger/hub/ui/ThemedActivity.kt",
                 "app/src/main/java/com/niefigger/hub/ui/compose/HubTheme.kt",
                 "app/src/main/java/com/niefigger/hub/database/DataStore.kt",
                 "app/src/main/java/com/niefigger/hub/Constants.kt"):
        expected = rename_utilities(relocate_protocol_formats(rename_themes(git("show", previous_ref + ":" + path))))
        if path.endswith("/database/DataStore.kt"):
            from audit_architecture import read_sources, reconstruct_persistent_datastore
            expected = reconstruct_persistent_datastore(expected, read_sources())
        else:
            expected = apply_parent_moves(expected, path)
        require(source_matches(read(current_path(path)), expected, current_path(path)),
                "Theme application or persisted settings changed: " + path)
    themes = ET.fromstring(read("app/src/main/res/values/themes.xml"))
    names = {style.get("name") for style in themes.findall("style")}
    require(len([name for name in names if name.startswith("Theme.NieFiggerHub")]) == 42,
            "Activity/dialog color palette count changed")
    require("ThemeOverlay.MaterialComponents.MaterialAlertDialog.NieFiggerHub" in names and
            "Widget.MaterialComponents.Chip.Choice.NieFiggerHub" in names,
            "Missing renamed Material overlay/widget")
    theme = read(current_path("app/src/main/java/com/niefigger/hub/utils/Theme.kt"))
    require(len(re.findall(r"R\.style\.Theme_NieFiggerHub\b|R\.style\.Theme_NieFiggerHub_", theme)) == 42,
            "Theme resource mapping count changed")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    ".github/workflows").split("\0"):
        if not path.endswith((".xml", ".kt", ".java", ".kts", ".pro", ".yml", ".yaml", ".sh")):
            continue
        require(rename_themes(read(path)) == read(path), "Stale theme resource identifier: " + path)
    print(f"Theme resource identity: {count} source files, 42 activity/dialog palettes and 2 overlays/widgets verified")



def replay_reviewed_path_changes(expected, path, commits):
    """Only pinned reviewed commits; compare the entire input before each changed blob."""
    from audit_parent_layout import replay_reviewed_commit
    for commit in commits:
        before = git("show", commit + "^:" + path)
        after = git("show", commit + ":" + path)
        if before != after:
            expected = replay_reviewed_commit(expected, path, commit)
    return expected


REVIEWED_LOCALE_COMMITS = (
    "764f414735971d2a597c4e6d3bf0047c1fa5b241",
    "d8817d7b60cbe4f7eccf2d98cf05983d6221f861",
    "a92ae94708c4cc200a145d0c8d2321c3a8119a2e",
    "c7ee307f97cf2280f16ea4df1649c6d54d707dcc",
    "7f6367770c19e2e21416d1a60c1e780cbea8a374",
    "e6fa10b247e99c53e84a31dcc63043d8255268fb",
    "4687b40f2f0b82a88a6e9a9854eaa6b67221cb5e",
    "833fecc518120c502f6c2d76e8e532b27b5b8abf",
    "36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015",
    "b42659a5f064461a10ad9ee902b1e2e643f9b523",
    "4c270bb0201dba30932cc2715c0c8ebfac095a0d",
    "1e9f7cb57526c1ed6895f6a4a67edf307438b764",
    "975533e02a2700d9d08431966a10c386dd791f4d",
    "2dd35936f50ff9feccce828ef5777088405e35b4",
    "8de13afac099e75071e9814f31e6c35171d413b0",
    "ef4045e845a7ca0f984744f111e8125606372f4d",
    "69891f720179e93c58d2f1bc080902e1f2e6869b",
    "a0c4b92b678dc6d8eda03c8167a6d322556e393c",
)


def verify_string_branding():
    previous = "464fa994aa0c6789f250370c604df115d9563d88"
    edits = {
        "values": ("Show bottom bar like SagerNet", "Show bottom bar"),
        "values-ru": ("Показать нижнюю панель, как в SagerNet", "Показывать нижнюю панель"),
        "values-uk": ("Показувати нижню панель, як у SagerNet", "Показувати нижню панель"),
        "values-fa": ("نمایش نوار پایین مانند SagerNet", "نمایش نوار پایین"),
    }
    count = 0
    for path in git("ls-files", "-z", "app/src/main/res").split("\0"):
        if not re.fullmatch(r"app/src/main/res/values[^/]*/strings\.xml", path):
            continue
        before = git("show", previous + ":" + path)
        current = read(path)
        locale = path.split("/")[-2]
        expected = before
        if locale in edits:
            old, new = edits[locale]
            anchor = '<string name="show_bottom_bar">' + old + '</string>'
            require(before.count(anchor) == 1, "Missing historical string: " + path)
            expected = before.replace(anchor, '<string name="show_bottom_bar">' + new + '</string>')
        require(locale in ("values", "values-ru"), "Unsupported retained locale: " + path)
        expected = replay_reviewed_path_changes(expected, path, REVIEWED_LOCALE_COMMITS)
        require(source_matches(current, expected, path), "Unexpected translation/resource change: " + path)
        parsed = ET.fromstring(current)
        for entry in parsed.findall("string"):
            if entry.get("name") in ("app_name", "app_name_long"):
                require(entry.text == "NieFigger Hub", "Unexpected application display name: " + path)
        require(not re.search(r"\b(?:VladBox|SagerNet|NekoBox|NB4A|Matsuri)\b", current, re.I),
                "Unexpected historical brand in string resources: " + path)
        count += 1
    require(count == 2, "Unexpected locale inventory")
    removed = git("ls-tree", "-r", "--name-only", previous, "--", "app/src/main/res").splitlines()
    for path in removed:
        if re.fullmatch(r"app/src/main/res/values[^/]*/strings\.xml", path) and path.split("/")[-2] not in ("values", "values-ru"):
            require(not (ROOT / path).exists(), "Retired locale remains: " + path)
    for path in ("app/src/main/res/values/arrays.xml",
                 "app/src/main/res/values/legacy_preference_aliases.xml",
                 "LICENSE", "app/src/main/assets/LICENSE"):
        expected = git("show", previous + ":" + path)
        if path.startswith("app/src/main/res/"):
            expected = replay_reviewed_path_changes(expected, path, REVIEWED_LOCALE_COMMITS)
        require(source_matches(read(path), expected, path), "Provider labels, resource alias or attribution changed: " + path)
    print(f"String branding: {count} locale files verified; four reviewed labels changed; providers and licenses preserved")



def verify_native_bridge_identity():
    previous = "f90c534cdbacf770c544f5fd133099da5e3aec3a"
    require(not (ROOT / "libcore/nb4a.go").exists(), "Old native source file remains")
    count = 0
    for path in git("ls-tree", "-r", "--name-only", previous, "--", "app/src", "libcore", "buildScript", "buildSrc").splitlines():
        if not path.endswith((".go", ".kt", ".java", ".kts", ".xml", ".sh", ".pro")) or path == "buildScript/test/NfCoreApiContract.java":
            continue
        before = git("show", previous + ":" + path)
        after = rename_native_bridge(before)
        if before != after or path == "libcore/nb4a.go":
            from audit_architecture import apply_logging_service_c1, apply_utils_caller
            destination = rename_native_bridge(path)
            expected = rename_utilities(relocate_protocol_formats(after))
            if destination == "app/src/main/java/com/niefigger/hub/NativeInterface.kt":
                anchor = "package " + PREFIX + "\n\n"
                require(expected.count(anchor) == 1 and expected.count("DataStore.vpnService") == 5,
                        "Historical native VPN runtime references changed")
                expected = expected.replace(anchor, anchor + "import " + PREFIX + ".bg.ProcessRuntimeState\n", 1)
                expected = expected.replace("DataStore.vpnService", "ProcessRuntimeState.vpnService")
                expected = apply_utils_caller(apply_logging_service_c1(expected, "NativeInterface.kt"), destination)
            if destination == "app/src/main/java/com/niefigger/hub/bg/BaseService.kt":
                verify_reviewed_base_service(expected)
            elif destination == "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt":
                verify_reviewed_root_daemon(expected)
            elif destination == "app/src/main/java/com/niefigger/hub/ui/LogcatFragment.kt":
                verify_reviewed_logcat_fragment(expected)
            elif destination == "app/src/main/java/com/niefigger/hub/ktx/Logs.kt":
                from audit_architecture import read_sources, verify_logging_owner_layout
                anchor = "package " + PREFIX + ".ktx\n\n"
                require(expected.count(anchor) == 1, "Historical logging owner package mismatch")
                expected = expected.replace(anchor, anchor + "import " + PREFIX + ".util.logging.LogRedactor\n", 1)
                checkpoint = "d1e23f296da1b6a1c90957ae1102a949554f0581"
                require(source_matches(expected, git("show", checkpoint + ":" + destination), destination + " (pre-move checkpoint)"),
                        "Historical native logger differs from reviewed relocation baseline")
                verify_logging_owner_layout(read_sources())
            else:
                if destination == "app/src/main/java/com/niefigger/hub/bg/GuardedProcessPool.kt":
                    expected = apply_logging_service_c1(expected, "bg/GuardedProcessPool.kt")
                    anchor = "import " + PREFIX + ".ktx.LogRedactor\n"
                    require(expected.count(anchor) == 1, "Historical native process redactor import mismatch")
                    expected = expected.replace(anchor, "import " + PREFIX + ".util.logging.LogRedactor\n", 1)
                require(source_matches(read(destination), expected, destination), "Native bridge implementation/caller changed beyond reviewed names: " + path)
            count += 1
    require(count >= 4, "Incomplete native bridge inventory")
    for path in git("ls-files", "-z", "app/src", "libcore", "buildSrc", "buildScript/experiments",
                    ".github/workflows").split("\0"):
        if not path.endswith((".go", ".kt", ".java", ".xml", ".kts", ".sh", ".pro", ".yml", ".yaml")):
            continue
        require(rename_native_bridge(read(path)) == read(path), "Stale native bridge identifier: " + path)
    for path in ("libcore/go.mod", "libcore/go.sum", "libcore/build.sh",
                 "buildScript/lib/core/get_source.sh", "buildScript/lib/core/get_source_env.sh",
                 ".github/workflows/native-build.yml"):
        if (ROOT / path).is_file():
            require(read(path) == git("show", previous + ":" + path),
                    "Native dependency, build or source policy changed: " + path)
    api = read("buildScript/test/NfCoreApiContract.java")
    for marker in ("import libcore.HubPlatformInterface;", "Libcore.initCore(",
                   "hub.useOfficialAssets();", "Libcore.hubLogPrintln(", "Libcore.hubLogClear();"):
        require(marker in api, "Missing generated Java bridge ABI contract: " + marker)
    require("hashFiles('libcore/**'" in read(".github/workflows/native-build.yml"),
            "Native cache key must cover bridge sources")
    print(f"Native host bridge: {count} implementation/caller files verified; AAR Java contract extended (compile pending)")



def verify_build_branding():
    previous = "f8d57656ce4dcb30ab8f3cd072d38cbf88ed3880"
    path = "buildScript/lib/assets.sh"
    expected = git("show", previous + ":" + path).replace(
        "# Compile VladBox's mandatory Russian TLD rule set",
        "# Compile NieFigger Hub's mandatory Russian TLD rule set")
    expected = replay_reviewed_path_changes(expected, path, ("98081614408a8a3d26e0c290e75316cabea0ca09", "bd07e7c665f222415600ac18da0363b3331fead2"))
    require(read(path) == expected, "Unreviewed asset build behavior changed")
    # This is the alias in the existing signing keystore, not app branding.
    for path, count in ((".github/workflows/preview.yml", 1),
                        (".github/workflows/release.yml", 2)):
        expected = git("show", previous + ":" + path)
        if path.endswith("/release.yml"):
            expected = replay_reviewed_path_changes(expected, path, (
                "90b400be2925f8a1d7e5fc156770bf8974760be2", "2db5f795054e8cf1f64114d81b53773752e5ecfb",
                "4687b40f2f0b82a88a6e9a9854eaa6b67221cb5e",
                "4857f990593564b5e12de5eab826ce884ca4d76a", "896ab84717b152a1550cf7f14a0880a45dc96332",
                "833fecc518120c502f6c2d76e8e532b27b5b8abf",
                "36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015"))
        require(source_matches(read(path), expected, path), "Preview/release signing or build behavior changed: " + path)
        require(len(re.findall(r"(?m)^\s*ALIAS_NAME: vladbox\s*$", read(path))) == count,
                "Historical signing alias changed: " + path)
    root = "app/src/main/java/com/niefigger/hub/bg/root/"
    require('private const val SCRIPT = "/data/adb/service.d/niefigger-hub.sh"' in read(root + "RootBoot.kt") and
            'private val BIN get() = "' + chr(36) + '{RootCore.BASE}/bin"' in read(root + "RootBoot.kt") and
            "val BASE get() = RootRuntimeLayout.base.absolutePath" in read(root + "RootCore.kt") and
            'File(app.filesDir.canonicalFile, "niefiggerhub")' in read(root + "RootRuntimeLayout.kt"),
            "Documented boot/runtime path changed")
    # ad3218b5 intentionally converted the README to a feature overview.
    # Keep the executable path assertions above, and reject obsolete path
    # documentation if detailed ROOT staging instructions are reintroduced.
    readme = read("README.md")
    require("/data/adb/nekobox/bin" not in readme and
            ("files/" not in readme or "files/niefiggerhub/bin" in readme),
            "README contains obsolete or inconsistent private ROOT staging paths")
    print("Build branding: existing keystore alias and workflows preserved; reviewed asset build and ROOT documentation verified")



def verify_private_native_registry_names():
    previous = "bed5fbf9d42790f55dbc976a6c0026689cb0eb01"
    for path in ("libcore/box.go", "libcore/box_include.go"):
        before = git("show", previous + ":" + path)
        require(read(path) == re.sub(r"\bnekoboxAndroid(?=[A-Z])", "hubAndroid", before),
                "Native registry implementation changed beyond identifier rename: " + path)
    require(len(re.findall(r"(?m)^func hubAndroid\w+\(", read("libcore/box_include.go"))) == 8,
            "Native registry helper inventory changed")
    for path in git("ls-files", "-z", "libcore").split("\0"):
        if path.endswith(".go"):
            require(not re.search(r"\bnekoboxAndroid\w+", read(path)), "Old registry helper: " + path)
    script = "buildScript/init/action/gradle.sh"
    original = git("show", previous + ":" + script)
    expected = original.split('\n#### Download "external" from Internet', 1)[0].rstrip() + "\n"
    require(read(script) == expected, "Gradle initialization changed beyond dead comment removal")
    print("Private native registry names: eight helpers and their callers renamed; dead Gradle download comments removed")



def verify_legacy_package_identity():
    previous = "c9bcba8b578e50449eed30b2b6a0d250f2833657"
    root = "app/src/main/java/com/niefigger/hub/"
    for relative in ("proxy/neko/LegacyPluginBean.java", "database/ProxyEntity.kt",
                     "fmt/KryoConverters.java", "fmt/UniversalFmt.kt"):
        from audit_architecture import apply_logging_java_import, apply_utils_caller
        destination = root + rename_legacy_bean(relative)
        expected = rename_legacy_bean(git("show", previous + ":" + root + relative))
        if relative == "proxy/neko/LegacyPluginBean.java":
            expected = apply_utils_caller(apply_logging_java_import(expected, destination), destination)
        elif relative == "database/ProxyEntity.kt":
            expected = apply_reviewed_entity_changes(expected, relative)
        elif relative == "fmt/KryoConverters.java":
            anchor = "import " + PREFIX + ".ktx.KryosKt;"
            require(expected.count(anchor) == 1, "Historical Kryo converter import missing")
            expected = expected.replace(anchor, "import " + PREFIX + ".util.serialization.KryosKt;", 1)
            expected = apply_utils_caller(apply_logging_java_import(expected, destination), destination)
        require(source_matches(read(destination), expected, destination), "Legacy decoder move changed implementation or consumer: " + relative)
    require(not (ROOT / (root + "proxy/neko")).exists(),
            "Old internal plugin package remains")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro", ".yml", ".yaml", ".sh")):
            require("com.niefigger.hub.proxy.neko" not in read(path) and
                    "com/niefigger/hub/proxy/neko/" not in read(path),
                    "Stale legacy package reference: " + path)
    print("Legacy plugin package: exact decoder and three consumers verified; no old internal package references")



def verify_protocol_format_layout():
    previous = "8e73665c64bc11b2666ae66c41ca70cebacb0311"
    root = "app/src/main/java/com/niefigger/hub/"
    count = 0
    for path in git("ls-tree", "-r", "--name-only", previous, "--", "app/src", "buildScript", "buildSrc", ".github/workflows").splitlines():
        if path == "buildScript/test/verify_namespace_contract.py" or not path.endswith(
                (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle")):
            continue
        before = git("show", previous + ":" + path)
        after = relocate_protocol_formats(before)
        destination = relocate_protocol_formats(path)
        if before != after or destination != path:
            from audit_architecture import apply_utils_caller
            if destination in (root + "fmt/ConfigBuilder.kt", root + "fmt/ProxyChainTransportDescription.kt"):
                historical = rename_utilities(after)
                if destination.endswith("/ProxyChainTransportDescription.kt"):
                    checkpoint = "2612d068d15231db42d8996ceeb087f5293ac78b"
                    require(source_matches(historical, git("show", checkpoint + ":" + destination), destination + " (pre-extraction checkpoint)"),
                            "Historical chain transport description differs from reviewed extraction input")
                    from audit_architecture import read_sources, verify_config_builder_entry
                    verify_config_builder_entry(read_sources())
                else:
                    verify_reviewed_config_builder(historical)
                count += 1
                continue
            if destination == root + "ktx/Formats.kt":
                from audit_architecture import (read_sources, apply_logging_final_d5,
                                                verify_format_base64_layout, verify_format_defaults_layout,
                                                verify_format_json_layout, verify_format_profile_layout)
                historical = apply_logging_final_d5(rename_utilities(after), "ktx/Formats.kt")
                checkpoint = "eccb45c8a44ce15ede52be704b97b1dac244f2f2"
                require(source_matches(historical, git("show", checkpoint + ":" + destination), destination + " (pre-extraction checkpoint)"),
                        "Historical Formats differs from helper extraction baseline")
                sources = read_sources()
                for check in (verify_format_base64_layout, verify_format_defaults_layout,
                              verify_format_json_layout, verify_format_profile_layout):
                    check(sources)
                count += 1
                continue
            if destination == root + "group/RawUpdater.kt":
                from audit_architecture import read_sources, verify_subscription_storage_entry
                historical = rename_utilities(after)
                for old, new in (
                    ("package " + PREFIX + ".group\n\n", "package " + PREFIX + ".group\n\nimport " + PREFIX + ".bg.ProcessRuntimeState\n"),
                    ("DataStore.serviceState", "ProcessRuntimeState.serviceState"),
                ):
                    require(historical.count(old) == 1, "Historical RawUpdater anchor mismatch: " + old)
                    historical = historical.replace(old, new, 1)
                checkpoint = "0e0afe281743dca8c74ee35e2450123c1c3f8f29"
                require(source_matches(historical, git("show", checkpoint + ":" + destination), destination + " (pre-extraction checkpoint)"),
                        "Historical RawUpdater differs from subscription storage baseline")
                verify_subscription_storage_entry(read_sources())
                count += 1
                continue
            if destination == root + "database/ProxyEntity.kt":
                expected = apply_reviewed_entity_changes(rename_utilities(after), "database/ProxyEntity.kt")
            elif destination == root + "proxy/config/ConfigSettingActivity.kt":
                from audit_architecture import read_sources, verify_profile_editor_inventory
                checkpoint = "923b68eaec66c6b85d4613c2b35cfefe542a633a"
                require(source_matches(rename_utilities(after), git("show", checkpoint + ":" + destination), destination + " (pre-extraction checkpoint)"),
                        "Historical config editor differs from profile editor baseline")
                verify_profile_editor_inventory(read_sources(), read(".github/workflows/transport-handover.yml"))
                count += 1
                continue
            elif destination in (root + "proxy/anytls/AnyTLSSettingsActivity.kt", root + "proxy/shadowtls/ShadowTLSSettingsActivity.kt"):
                from audit_architecture import apply_coroutine_editor_imports, apply_format_defaults_caller
                relative = destination.removeprefix(root)
                expected = apply_coroutine_editor_imports(rename_utilities(after), relative)
                expected = apply_utils_caller(apply_format_defaults_caller(expected, relative), destination)
            elif destination == root + "fmt/anytls/AnyTLSFmt.kt":
                from audit_architecture import apply_network_explicit_d1
                expected = apply_utils_caller(apply_network_explicit_d1(rename_utilities(after), "fmt/anytls/AnyTLSFmt.kt"), destination)
            elif destination == root + "fmt/KryoConverters.java":
                from audit_architecture import apply_logging_java_import
                expected = rename_utilities(after)
                anchor = "import " + PREFIX + ".ktx.KryosKt;"
                require(expected.count(anchor) == 1, "Historical Kryo converter import missing")
                expected = expected.replace(anchor, "import " + PREFIX + ".util.serialization.KryosKt;", 1)
                expected = apply_utils_caller(apply_logging_java_import(expected, destination), destination)
            else:
                expected = apply_utils_caller(rename_utilities(after), destination)
            require(source_matches(read(current_path(destination)), expected, current_path(destination)), "Protocol model/format consumer changed beyond relocation: " + path)
            count += 1
    for old, new in MOVES.items():
        require(not (ROOT / (root + old)).exists() and (ROOT / (root + new)).is_file(),
                "Missing or duplicated relocated protocol format: " + old)
    for name, (activity, bean) in ACTIVITIES.items():
        path = root + "proxy/" + name + "/" + activity + ".kt"
        require(read(path).startswith("package com.niefigger.hub.proxy." + name + "\n"),
                "Android Activity identity changed: " + path)
        require("import com.niefigger.hub.fmt." + name + "." + bean in read(path),
                "Activity model import missing: " + path)
    manifest = "app/src/main/AndroidManifest.xml"
    require(source_matches(read(manifest), apply_reviewed_manifest_locale(git("show", previous + ":" + manifest)), manifest), "Activity manifest changed")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro", ".yml", ".yaml", ".sh")):
            continue
        content = read(path)
        require(relocate_protocol_formats(content) == content, "Stale protocol format reference: " + path)
    print(f"Protocol format layout: five source moves, {count} files verified; three Activity identities unchanged")



def verify_reviewed_root_daemon(historical):
    """Bridge the traffic-era daemon to the audited ownership decomposition."""
    path = "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt"
    baseline = "8366b3fdad2e22bdbe7e73852d12d9e433efde6a"
    require(source_matches(historical, git("show", baseline + ":" + path), path + " (pre-extraction checkpoint)"),
            "Historical ROOT daemon differs from architecture baseline")
    expected = replay_reviewed_path_changes(historical, path, (
        "9a0d4ecdb830ebec82d3d740cb4c78d53c942624",
        "6bceae1bb1e86dada35e308fc6792dd85c2c268f",
        "066ca8f82d8addb71a514c1bf11e2bc0250909ae",
        "db60694c2375453a3de03b1d83f1ad27fb493141",
        "6a4a675256658264161ed3da9d55a6faace1a557",
        "f51914580201d444ff43c47ca0116f78c3377a38",
        "f09e5c04ca02a502ed2951072e71498d71a95ea9",
        "ce34a2e5898602a869481ae4fc28feb1464c9f23",
        "784ad968c030cc3c21e17b27c5b2b3760319622a",
        "4106deacf76fce791f071935a0b297a44f944120",
        "99cf9dbce0cbdafde729af041fcb9699218bef45",
        "c293e735fe2af38dd2fb993ceb681f969f479a73",
        "9a1848a5996b70be65e19bbf0ac73b8b97312f37",
        "6529e1f4b1255529f6a90a8976fa6869a1b9e70d",
        "51ea9231f96562f3401020fcde1f30d9806182a9",
        "a999cbe6c9abc8989bdb6f10c5e7cb6344c0a70c",
        "c74a7b1e727a192299ca348398a4ddcfdb0d8414",
        "5709af31e801a17b18492864f28cc7cde211fbd7",
        "ccd7848434ef7a9fdbdd9212ff2db9a148cc6758",
        "f163c07356844f59a35015e6965b0922a3de5ec7",
        "a7c7239e07653ec7ba2ebd6f1624a8614dad6935",
        "af3e498a0ded54c80195244618ad3d787242c056",
        "a3cae8edb4be683c71a7dc406945fb378830398a",
        "726ef0d8b4b9cea8385d59fcbd6ad3144a4091a5",
    ))
    require(source_matches(expected, git("show", "99fe32600f0ea5c895e259b9b300c5b33d02d256:" + path), path + " (post-extraction checkpoint)"),
            "ROOT daemon extraction history is incomplete")
    for old, new in (("import " + PREFIX + ".ktx.Logs\n", "import " + PREFIX + ".util.logging.Logs\n"),
                     (PREFIX + ".ktx.LogRedactor.text(", PREFIX + ".util.logging.LogRedactor.text(")):
        require(expected.count(old) == 1, "Historical ROOT logging anchor mismatch: " + old)
        expected = expected.replace(old, new, 1)
    require(source_matches(read(path), expected, path), "ROOT daemon changed beyond reviewed lifecycle and logging moves")
    from audit_architecture import (
        read_sources, verify_root_daemon_contract, verify_root_interface_policy,
        verify_root_selection_inputs, verify_root_config_json, verify_root_config_transforms,
        verify_root_supervisor_config, verify_root_native_control, verify_root_native_queries,
        verify_root_diagnostic_workers, verify_root_diagnostics_checkpoint,
        verify_root_downstream_discovery, verify_root_tether_mailbox,
        verify_root_tether_reconciliation, verify_root_boot_read_boundary,
        verify_root_boot_lifecycle_checkpoint, verify_root_daemon_lifecycle_checkpoint,
        verify_root_lifecycle_call_ownership, verify_root_daemon_facade,
    )
    sources = read_sources()
    for check in (verify_root_daemon_contract, verify_root_interface_policy,
                  verify_root_selection_inputs, verify_root_config_json, verify_root_config_transforms,
                  verify_root_supervisor_config, verify_root_native_control, verify_root_native_queries,
                  verify_root_diagnostic_workers, verify_root_diagnostics_checkpoint,
                  verify_root_downstream_discovery, verify_root_tether_mailbox,
                  verify_root_tether_reconciliation, verify_root_boot_read_boundary,
                  verify_root_boot_lifecycle_checkpoint, verify_root_daemon_lifecycle_checkpoint,
                  verify_root_lifecycle_call_ownership, verify_root_daemon_facade):
        check(sources)


def verify_traffic_layout():
    previous = "7e0302c9bd95ccce3c24bb11ef2cd19fada203f6"
    names = ("TrafficLedger", "RootTrafficSamplingPolicy", "VpnTrafficScreenState")
    package = "com.niefigger.hub.bg.proto"
    new_package = "com.niefigger.hub.bg.traffic"
    current_package = "com.niefigger.hub.service.traffic"
    root = "app/src/"
    for source_set in ("main", "test"):
        for name in names:
            filename = name + ("Test" if source_set == "test" else "") + ".kt"
            old = root + source_set + "/java/" + package.replace(".", "/") + "/" + filename
            new = old.replace("/bg/proto/", "/bg/traffic/")
            before = git("show", previous + ":" + old)
            expected = before.replace("package " + package, "package " + new_package).replace(
                "import " + package + ".TrafficLedger.Bytes", "import " + new_package + ".TrafficLedger.Bytes")
            destination = current_path(new)
            require(source_matches(read(destination), apply_parent_moves(expected, new), destination)
                    and not (ROOT / old).exists() and not (ROOT / new).exists(),
                    "Traffic policy or tests changed beyond relocation: " + filename)
    for filename in ("TrafficLooper.kt", "RootTrafficLooper.kt"):
        path = root + "main/java/" + package.replace(".", "/") + "/" + filename
        before = git("show", previous + ":" + path)
        imports = [name for name in names if re.search(r"\b" + name + r"\b", before)]
        expected = before.replace("package " + package + "\n",
            "package " + package + "\n\n" + "\n".join("import " + new_package + "." + name for name in imports) + "\n", 1)
        from audit_architecture import apply_logging_service_c2, apply_utils_caller
        expected = apply_logging_service_c2(rename_utilities(expected), "bg/proto/" + filename)
        require(source_matches(read(path), apply_utils_caller(expected, path), path), "Traffic loop behavior changed: " + filename)
    for path in git("ls-files", "-z", "app/src", "buildScript/test/transport-jvm").split("\0"):
        if not path.endswith((".kt", ".java", ".kts")):
            continue
        code = read(path)
        for name in names:
            require(package + "." + name not in code and package.replace(".", "/") + "/" + name not in code,
                    "Stale traffic package reference: " + path)
            if path.endswith((".kt", ".java")) and re.search(r"\b" + name + r"\b", code):
                require("package " + current_package in code or "import " + current_package + "." + name in code or
                        current_package + "." + name in code,
                        "Missing traffic policy import: " + path)
    for path in ("app/src/main/AndroidManifest.xml",
                 "app/src/main/java/com/niefigger/hub/bg/BaseService.kt",
                 "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt",
                 "app/src/main/java/com/niefigger/hub/bg/root/ServiceControl.kt",
                 "app/src/main/java/com/niefigger/hub/bg/proto/RootProxyInstance.kt",
                 "app/src/main/java/com/niefigger/hub/bg/proto/ProxyInstance.kt"):
        expected = git("show", previous + ":" + path)
        if path == "app/src/main/AndroidManifest.xml":
            expected = apply_reviewed_manifest_locale(expected)
        if path == "app/src/main/java/com/niefigger/hub/bg/BaseService.kt":
            verify_reviewed_base_service(expected)
        elif path == "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt":
            verify_reviewed_root_daemon(expected)
        elif path == "app/src/main/java/com/niefigger/hub/bg/root/ServiceControl.kt":
            from audit_architecture import read_sources, verify_recovery_architecture_checkpoint, verify_service_control_ownership
            expected = replay_reviewed_path_changes(expected, path, ("287a74b0f03fb399c9dcfe559d6e1756ab8b7094",))
            anchor = "import " + PREFIX + ".ktx.Logs\n"
            require(expected.count(anchor) == 1, "Historical Service Control logging import mismatch")
            expected = expected.replace(anchor, "import " + PREFIX + ".util.logging.Logs\n", 1)
            require(source_matches(read(path), expected, path), "Service Control facade changed beyond reviewed extraction")
            sources = read_sources()
            verify_recovery_architecture_checkpoint(sources)
            verify_service_control_ownership(sources)
        elif path == "app/src/main/java/com/niefigger/hub/bg/proto/RootProxyInstance.kt":
            from audit_architecture import read_sources, reconstruct_root_proxy_recovery, apply_logging_service_c2, apply_utils_caller
            checkpoint = "99fe32600f0ea5c895e259b9b300c5b33d02d256"
            require(source_matches(expected, git("show", checkpoint + ":" + path), path + " (pre-extraction checkpoint)"),
                    "Historical ROOT proxy differs from recovery baseline")
            expected = reconstruct_root_proxy_recovery(expected, read_sources())
            expected = apply_logging_service_c2(expected, "bg/proto/RootProxyInstance.kt")
            require(source_matches(read(path), apply_utils_caller(expected, path), path),
                    "ROOT proxy lifecycle changed beyond reviewed recovery extraction")
        else:
            if path.endswith("/bg/proto/ProxyInstance.kt"):
                from audit_architecture import apply_logging_service_c2
                expected = apply_logging_service_c2(expected, "bg/proto/ProxyInstance.kt")
            require(source_matches(read(path), expected, path), "Service/ROOT lifecycle unexpectedly changed: " + path)
    host = read("buildScript/test/transport-jvm/build.gradle.kts")
    for name in ("RootTrafficSamplingPolicy", "VpnTrafficScreenState"):
        require("service/traffic/" + name + ".kt" in host and "service/traffic/" + name + "Test.kt" in host and
                current_package + "." + name + "Test" in host,
                "Missing host traffic regression: " + name)
    print("Traffic layout: three policies and their tests relocated; loops and service lifecycle unchanged; host regression includes two test classes")



def verify_reviewed_logcat_fragment(historical):
    from audit_architecture import read_sources, verify_export_document_layout
    path = "app/src/main/java/com/niefigger/hub/ui/LogcatFragment.kt"
    checkpoint = "2b7647c78f28b382263dd9d8b687f04e0af78049"
    require(source_matches(historical, git("show", checkpoint + ":" + path), path + " (pre-extraction checkpoint)"),
            "Historical log screen differs from export document baseline")
    verify_export_document_layout(read_sources())


def verify_utility_identity():
    previous = "2360dcb092ea3eb7ca6f4ba40dbf801982ceda70"
    root = "app/src/main/java/com/niefigger/hub/"
    count = 0
    for path in git("ls-tree", "-r", "--name-only", previous, "--", "app/src", "buildScript", "buildSrc", ".github/workflows").splitlines():
        if path == "buildScript/test/verify_namespace_contract.py" or not path.endswith(
                (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle")):
            continue
        before = git("show", previous + ":" + path)
        after = rename_utilities(before)
        destination = rename_utilities(path)
        if before != after or path != destination:
            if destination == root + "fmt/ConfigBuilder.kt":
                verify_reviewed_config_builder(after)
            elif destination == root + "ktx/Nets.kt":
                # The historical rename must match the exact network move input.
                from audit_architecture import read_sources, verify_network_helper_layout
                checkpoint = "dab6c9b0a28329d13dbb6840ba88a3f79fba6ef8"
                require(source_matches(after, git("show", checkpoint + ":" + destination), destination + " (pre-move checkpoint)"),
                        "Historical network helper differs from reviewed move")
                verify_network_helper_layout(read_sources())
            elif destination == root + "ui/LogcatFragment.kt":
                verify_reviewed_logcat_fragment(after)
            elif destination == root + "ktx/Utils.kt":
                from audit_architecture import apply_coroutine_editor_imports, read_sources
                from audit_utils_layout import BASELINE as utils_baseline, verify_utils_layout
                historical = after
                for old, new in (
                    ("package " + PREFIX + ".ktx\n\n", "package " + PREFIX + ".ktx\n\nimport " + PREFIX + ".bg.ProcessRuntimeState\n"),
                    ("DataStore.serviceState", "ProcessRuntimeState.serviceState"),
                ):
                    require(historical.count(old) == 1, "Historical Utils anchor mismatch: " + old)
                    historical = historical.replace(old, new, 1)
                historical = apply_coroutine_editor_imports(historical, "ktx/Utils.kt")
                require(source_matches(historical, git("show", utils_baseline + ":" + destination), destination + " (pre-partition checkpoint)"),
                        "Historical Utils differs from reviewed partition input")
                verify_utils_layout(read_sources())
            else:
                expected = apply_parent_moves(after, destination)
                if destination == root + "utils/SendLog.kt":
                    from audit_architecture import apply_logging_util_c4, apply_utils_caller
                    expected = apply_logging_util_c4(after, "utils/SendLog.kt")
                    anchor = "import " + PREFIX + ".ktx.LogRedactor\n"
                    require(expected.count(anchor) == 1, "Historical diagnostic redactor import mismatch")
                    expected = apply_utils_caller(expected.replace(anchor, "import " + PREFIX + ".util.logging.LogRedactor\n", 1), destination)
                if destination == root + "utils/V2RayNgCompat.kt":
                    from audit_architecture import apply_logging_util_c4
                    expected = apply_parent_moves(apply_logging_util_c4(after, "utils/V2RayNgCompat.kt"), destination)
                if destination == root + "fmt/socks/SOCKSFmt.kt":
                    from audit_architecture import apply_network_explicit_d1, apply_utils_caller
                    expected = apply_utils_caller(apply_network_explicit_d1(after, "fmt/socks/SOCKSFmt.kt"), destination)
                if destination == root + "fmt/v2ray/V2RayFmt.kt":
                    from audit_architecture import (apply_logging_wildcard_d3, apply_network_wildcard_e1,
                                                    apply_format_json_caller, apply_utils_caller)
                    relative = "fmt/v2ray/V2RayFmt.kt"
                    expected = apply_logging_wildcard_d3(after, relative)
                    expected = apply_network_wildcard_e1(expected, relative)
                    expected = apply_format_json_caller(expected, relative)
                    expected = apply_utils_caller(expected, destination)
                require(source_matches(read(current_path(destination)), expected, current_path(destination)),
                        "Utility implementation or caller changed beyond reviewed moves: " + path)
            count += 1
    require(not (ROOT / (root + "utils/NGUtil.kt")).exists(), "Old utility file remains")
    require("// Compatibility helpers adapted from v2rayNG" in read(current_path(root + "utils/V2RayNgCompat.kt")),
            "Compatibility helper provenance missing")
    for path in ("ktx/LogRedactor.kt", "utils/CrashHandler.kt", "utils/CrashRebirthPolicy.kt",
                 "ktx/Kryos.kt", "ktx/ParcelableCompat.kt"):
        source = root + path
        expected = rename_utilities(git("show", previous + ":" + source))
        # The three former ktx owners were moved by dedicated, exact layout audits.
        from audit_architecture import (read_sources, verify_diagnostic_redactor_layout,
                                        verify_kryo_helper_layout, verify_parcelable_extension_layout,
                                        apply_logging_util_c4, apply_utils_caller)
        moves = {
            "ktx/LogRedactor.kt": ("util/logging/LogRedactor.kt", "33668ee6ad3a645bf810e8431a22843c2e0f5550", verify_diagnostic_redactor_layout),
            "ktx/Kryos.kt": ("util/serialization/Kryos.kt", "cc492975886511d0437de6978618902d3b4266ad", verify_kryo_helper_layout),
            "ktx/ParcelableCompat.kt": ("util/android/ParcelableCompat.kt", "9177e048cf42397c9cb9a9cb33c4779371933542", verify_parcelable_extension_layout),
        }
        if path in moves:
            target, checkpoint, check = moves[path]
            require(source_matches(expected, git("show", checkpoint + ":" + source), source + " (pre-move checkpoint)"),
                    "Historical diagnostics/serialization owner differs from reviewed relocation input: " + path)
            package = PREFIX + "." + target.rsplit("/", 1)[0].replace("/", ".")
            require(expected.count("package " + PREFIX + ".ktx\n") == 1, "Historical helper package mismatch: " + path)
            expected = expected.replace("package " + PREFIX + ".ktx\n", "package " + package + "\n", 1)
            require(source_matches(read(root + target), expected, root + target),
                    "Relocated helper implementation changed: " + path)
            check(read_sources())
        else:
            if path == "utils/CrashHandler.kt":
                expected = apply_logging_util_c4(expected, path)
                anchor = "import " + PREFIX + ".ktx.LogRedactor\n"
                require(expected.count(anchor) == 1, "Historical crash redactor import mismatch")
                expected = expected.replace(anchor, "import " + PREFIX + ".util.logging.LogRedactor\n", 1)
            require(source_matches(read(current_path(source)), apply_utils_caller(expected, source), current_path(source)),
                    "Diagnostics or serialization policy changed: " + path)
    require('"niefigger.log"' in read(root + "util/diagnostics/SendLog.kt"), "Log file path changed")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro", ".yml", ".yaml", ".sh")):
            require(rename_utilities(read(path)) == read(path), "Stale utility identifier: " + path)
    print(f"Utility identities: {count} files checked; compatibility behavior, attribution, log path and redaction preserved")


if __name__ == "__main__":
    # The namespace fences are independent. Report all failures, while
    # preserving the nonzero exit status if any check fails.
    import traceback
    failures = []
    checks = (
        verify_jni,
        verify_sources,
        inventory_components,
        verify_upgrade_bridges,
        verify_launcher_and_service_routes,
        verify_private_binder_contract,
        verify_persistent_storage_contract,
        verify_serialization_contract,
        verify_backup_contract,
        verify_external_plugin_contract,
        verify_application_identity,
        verify_connection_identity,
        verify_database_identity,
        verify_binder_identity,
        verify_legacy_plugin_identity,
        verify_top_bar_identity,
        verify_build_metadata_identity,
        verify_theme_identity,
        verify_string_branding,
        verify_native_bridge_identity,
        verify_build_branding,
        verify_private_native_registry_names,
        verify_legacy_package_identity,
        verify_protocol_format_layout,
        verify_traffic_layout,
        verify_utility_identity,
    )
    for check in checks:
        try:
            check()
        except SystemExit as exc:
            print("NAMESPACE_FAIL", check.__name__ + ":", exc, flush=True)
            failures.append(check.__name__)
        except Exception:
            traceback.print_exc()
            print("NAMESPACE_ERROR", check.__name__, flush=True)
            failures.append(check.__name__)
    print("NAMESPACE_TOTAL", len(checks), "PASS", len(checks) - len(failures), "FAIL/ERROR", len(failures))
    require(not failures, "Namespace checks failed: " + ", ".join(failures))

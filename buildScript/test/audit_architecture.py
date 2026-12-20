#!/usr/bin/env python3
"""Architecture baseline inventory, intentionally lexical rather than semantic."""
import collections
import pathlib
import re
import subprocess

from architecture_check_runner import ArchitectureCheckRunner, source_matches
from reviewed_debt_changes import historical_working_source

from audit_package_structure import ROOT, PREFIX, PACKAGE, IMPORT, cycles
from verify_namespace_contract import verify_private_binder_contract, apply_reviewed_group_locale
from audit_parent_layout import (
    apply_parent_moves, current_path as layout_path, matches_reviewed_source, package_for, verify_parent_layout,
    replay_reviewed_commit,
)
from audit_utils_layout import ORIGINAL as LEGACY_UTILS, apply_utils_caller, verify_utils_layout, verify_utils_partition

GLOBALS = ("DataStore", "NieFiggerHub", "HubDatabase", "BaseService", "RootDaemon", "RootShell", "Libcore")
BASELINE = "e858a4f3a7edb567890f97e43ab68259ec99d8de"
SOURCE = "app/src/main/java/com/niefigger/hub/"
TOKEN = re.compile(r"\b(" + "|".join(GLOBALS) + r")\b")
LAYERS = ("bg", "database", "fmt", "group", "ui", "ktx", "utils", "net", "plugin", "proxy", "generator", "widget")

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode("utf-8")

def read_sources(ref=None, *, raw=False):
    if ref:
        paths = git("ls-tree", "-r", "--name-only", ref, "--", SOURCE).splitlines()
    else:
        paths = git("ls-files", "--", SOURCE).splitlines()
    sources = {p: git("show", ref + ":" + p) if ref else (ROOT / p).read_text(encoding="utf-8")
               for p in paths if p.endswith((".kt", ".java"))}
    if ref or raw:
        return sources
    return {path: historical_working_source(path, source) for path, source in sources.items()}

def measure(sources):
    packages = {PACKAGE.search(s).group(1) for s in sources.values() if PACKAGE.search(s)}
    graph = {p: set() for p in packages}
    files = []
    reversed_edges = []
    globals_by_layer = collections.Counter()
    for path, source in sorted(sources.items()):
        package = PACKAGE.search(source).group(1)
        layer = package[len(PREFIX)+1:].split(".")[0] if package != PREFIX else "(root)"
        refs = collections.Counter(TOKEN.findall(source))
        files.append((len(source.splitlines()), path, refs))
        for token, count in refs.items():
            globals_by_layer[layer, token] += count
        for target in IMPORT.findall(source):
            if not target.startswith(PREFIX + "."):
                continue
            candidate = target.removesuffix(".*")
            if not target.endswith(".*"):
                candidate = candidate.rsplit(".", 1)[0]
            while candidate not in packages and candidate.startswith(PREFIX + "."):
                candidate = candidate.rsplit(".", 1)[0]
            if candidate in packages and candidate != package:
                graph[package].add(candidate)
            if layer in ("bg", "database", "fmt", "group", "net") and target.startswith(PREFIX + ".ui."):
                reversed_edges.append((path, target))
    return files, graph, globals_by_layer, reversed_edges


def verify_traffic_boundary(sources):
    """Shared history is owned by traffic, never by the presentation layer."""
    old = PREFIX + ".ui.compose"
    names = ("DashboardTrafficHistory", "DashboardTrafficSample")
    history_path = layout_path(SOURCE + "bg/traffic/DashboardTrafficHistory.kt")
    owner = package_for(history_path)
    history = sources.get(history_path, "")
    if not history or PACKAGE.search(history).group(1) != owner:
        raise SystemExit("Missing shared traffic history owner")
    for target in IMPORT.findall(history):
        if not target.startswith(("kotlin.", "java.")):
            raise SystemExit("Non-platform-neutral traffic history import: " + target)
    for path, source in sources.items():
        for name in names:
            if old + "." + name in source:
                raise SystemExit("Stale UI traffic history reference: " + path)
            if re.search(r"\b" + name + r"\b", source):
                package = PACKAGE.search(source).group(1)
                if package != owner and owner + "." + name not in source and owner + ".*" not in IMPORT.findall(source):
                    raise SystemExit("Missing shared traffic history import: " + path + ": " + name)
    buffer = sources[SOURCE + "bg/proto/SessionTrafficBuffer.kt"]
    if any(t.startswith((PREFIX + ".ui.", "androidx.compose.")) for t in IMPORT.findall(buffer)):
        raise SystemExit("SessionTrafficBuffer must not depend on UI")
    print("Traffic boundary verified: shared history owned by", owner, "with no UI dependency in the service buffer")



def verify_core_boundary(sources):
    """Core adapters operate on an instance; active-service discovery belongs to bg."""
    old = PREFIX + ".bg.core.resetCoreConnections"
    owner = PREFIX + ".bg"
    adapter = SOURCE + "bg/core/"
    for path, source in sources.items():
        if path.startswith(adapter):
            if re.search(r"\b(?:DataStore|BaseService|resetCoreConnections)\b", source):
                raise SystemExit("Core adapter reaches into service ownership: " + path)
            if any(target.startswith(PREFIX + ".") and not target.startswith(PREFIX + ".bg.core.")
                   for target in IMPORT.findall(source)):
                raise SystemExit("Core adapter depends on app implementation: " + path)
        if old in source:
            raise SystemExit("Stale core reset reference: " + path)
        if re.search(r"\bresetCoreConnections\b", source):
            package = PACKAGE.search(source).group(1)
            if (package != owner and owner + ".resetCoreConnections" not in source
                    and owner + ".*" not in IMPORT.findall(source)):
                raise SystemExit("Missing service-layer core reset import: " + path)
    coordinator = sources.get(SOURCE + "bg/ActiveCoreConnections.kt", "")
    if not re.search(r"\bfun resetCoreConnections\(", coordinator):
        raise SystemExit("Missing active-core reset coordinator")
    print("Core boundary verified: active-service lookup is outside core adapters")



def reconstruct_order_only_dao(expected, path):
    """12.10e3b: approve only new order SQL signatures and their ROOT wrappers."""
    if path == SOURCE + "database/ProxyEntity.kt":
        mappings = (
            ("        @Update\n        fun updateProxy(proxy: ProxyEntity): Int", "        @Query(\"UPDATE proxy_entities SET userOrder = :order WHERE id = :id AND groupId = :groupId\")\n        fun updateUserOrder(id: Long, groupId: Long, order: Long): Int\n\n        @Update\n        fun updateProxy(proxy: ProxyEntity): Int"),
        )
    elif path == SOURCE + "database/ProxyGroup.kt":
        mappings = (
            ("        @Update\n        fun updateGroup(group: ProxyGroup)", "        @Query(\"UPDATE proxy_groups SET userOrder = :order WHERE id = :id\")\n        fun updateUserOrder(id: Long, order: Long): Int\n\n        @Update\n        fun updateGroup(group: ProxyGroup)"),
        )
    elif path == SOURCE + "bg/root/RootBootInputs.kt":
        mappings = (
            ("            override fun updateProxy(proxy: ProxyEntity): Int =", "            // Profile order participates in boot inputs; invalidate before any write.\n            override fun updateUserOrder(id: Long, groupId: Long, order: Long): Int =\n                change { delegate.updateUserOrder(id, groupId, order) }\n            override fun updateProxy(proxy: ProxyEntity): Int ="),
            ("            override fun updateGroup(group: ProxyGroup) {", "            // Group display order is not a boot input, but retain a pending lease.\n            override fun updateUserOrder(id: Long, order: Long): Int =\n                fenceTransaction { delegate.updateUserOrder(id, order) }\n            override fun updateGroup(group: ProxyGroup) {"),
        )
    else:
        return expected
    for old, new in mappings:
        if expected.count(old) != 1:
            raise SystemExit("Missing historical order-only DAO anchor: " + path)
        expected = expected.replace(old, new, 1)
    return expected


def verify_order_only_sql(sources):
    """Host SQLite fixture using actual annotated SQL; not a Room/device test."""
    import sqlite3
    cases = (
        ("database/ProxyEntity.kt", "UPDATE proxy_entities SET userOrder = :order WHERE id = :id AND groupId = :groupId"),
        ("database/ProxyGroup.kt", "UPDATE proxy_groups SET userOrder = :order WHERE id = :id"),
    )
    with sqlite3.connect(":memory:") as db:
        db.execute("CREATE TABLE proxy_entities(id INTEGER PRIMARY KEY, groupId INTEGER, userOrder INTEGER, rx INTEGER, tx INTEGER, status INTEGER, ping INTEGER, error TEXT, bean TEXT)")
        db.execute("CREATE TABLE proxy_groups(id INTEGER PRIMARY KEY, userOrder INTEGER, name TEXT, subscription TEXT, isSelector INTEGER)")
        db.execute("INSERT INTO proxy_entities VALUES (7, 2, 4, 999, 888, 1, 77, 'error', 'new bean')")
        db.execute("INSERT INTO proxy_groups VALUES (9, 8, 'new name', 'new subscription', 1)")
        for relative, expected in cases:
            source = sources[SOURCE + relative]
            queries = re.findall(r'@Query\("([^"\n]+)"\)\s+fun updateUserOrder\(', source)
            if queries != [expected]:
                raise SystemExit("Unexpected order-only SQL: " + relative)
            sql = queries[0]
            if relative.endswith("ProxyEntity.kt"):
                assert db.execute(sql, {"id": 7, "groupId": 3, "order": 100}).rowcount == 0
                assert db.execute(sql, {"id": 99, "groupId": 2, "order": 100}).rowcount == 0
                assert db.execute(sql, {"id": 7, "groupId": 2, "order": 10}).rowcount == 1
                assert db.execute("SELECT * FROM proxy_entities").fetchone() == (7, 2, 10, 999, 888, 1, 77, "error", "new bean")
            else:
                assert db.execute(sql, {"id": 99, "order": 100}).rowcount == 0
                assert db.execute(sql, {"id": 9, "order": 11}).rowcount == 1
                assert db.execute("SELECT * FROM proxy_groups").fetchone() == (9, 11, "new name", "new subscription", 1)
    print("Order-only SQL verified: stale group/missing rows ignored; profile metadata and group settings preserved")


def verify_profile_editor_boundary(sources):
    """Preserve the tested entity and editor mapping except for the UI extraction."""
    entity_path = SOURCE + "database/ProxyEntity.kt"
    editor_path = SOURCE + "ui/profile/ProfileEditorIntent.kt"
    before = git("show", BASELINE + ":" + entity_path)
    method = re.search(r"(?ms)^    fun settingIntent\(ctx: Context, isSubscription: Boolean\): Intent \{\n.*?^    }\n\n", before)
    if method is None:
        raise SystemExit("Missing baseline profile editor route")
    old_imports = (
        "android.content.Context", "android.content.Intent", PREFIX + ".ui.profile.*",
        PREFIX + ".proxy.anytls.AnyTLSSettingsActivity",
        PREFIX + ".proxy.config.ConfigSettingActivity",
        PREFIX + ".proxy.shadowtls.ShadowTLSSettingsActivity",
    )
    expected = before[:method.start()] + before[method.end():]
    for name in old_imports:
        line = "import " + name + "\n"
        if expected.count(line) != 1:
            raise SystemExit("Unexpected baseline editor import: " + name)
        expected = expected.replace(line, "")
    expected = reconstruct_order_only_dao(expected, entity_path)
    entity = sources[entity_path]
    if entity != apply_utils_caller(expected, SOURCE + "database/ProxyEntity.kt"):
        raise SystemExit("ProxyEntity changed beyond reviewed editor extraction")
    if any(target.startswith(PREFIX + ".ui.") or target.endswith("Activity")
           for target in IMPORT.findall(entity)):
        raise SystemExit("ProxyEntity must not depend on UI editors")
    editor = sources.get(editor_path, "")
    moved = "\n".join(line[4:] for line in method.group(0).rstrip().splitlines())
    moved = moved.replace("fun settingIntent(", "internal fun ProxyEntity.settingIntent(")
    moved = re.sub(r"\b(TYPE_[A-Z_]+)(?= ->)", r"ProxyEntity.\1", moved)
    if not editor.endswith(moved + "\n"):
        raise SystemExit("Profile editor Activity mapping or Intent extras changed")
    if len(re.findall(r"ProxyEntity\.TYPE_\w+ ->", moved)) != 16:
        raise SystemExit("Incomplete profile editor route inventory")
    owner = PREFIX + ".ui.profile"
    for path, source in sources.items():
        if path == editor_path or not re.search(r"\bsettingIntent\s*\(", source):
            continue
        if PACKAGE.search(source).group(1) != owner and not (
                owner + ".settingIntent" in IMPORT.findall(source) or owner + ".*" in IMPORT.findall(source)):
            raise SystemExit("Missing UI profile editor route import: " + path)
    # Component identities and extra keys are external contracts, not navigation implementation.
    manifest_path = "app/src/main/AndroidManifest.xml"
    # Approved application-language additions only. All other manifest
    # lines, including registered component identities, remain fenced.
    expected_manifest = git("show", BASELINE + ":" + manifest_path)
    locale_anchor = "\n        android:label=\"@string/app_name\"\n        android:largeHeap=\"true\""
    activity_anchor = "        <activity\n            android:name=\"com.niefigger.hub.ui.BlankActivity\""
    if expected_manifest.count(locale_anchor) != 1 or expected_manifest.count(activity_anchor) != 1:
        raise SystemExit("Historical locale manifest anchors changed")
    expected_manifest = expected_manifest.replace(locale_anchor, "\n        android:label=\"@string/app_name\"\n        android:localeConfig=\"@xml/app_locales\"\n        android:largeHeap=\"true\"", 1)
    expected_manifest = expected_manifest.replace(activity_anchor,
        "        <service\n            android:name=\"androidx.appcompat.app.AppLocalesMetadataHolderService\"\n            android:enabled=\"false\"\n            android:exported=\"false\">\n            <meta-data android:name=\"autoStoreLocales\" android:value=\"true\" />\n        </service>\n\n" + activity_anchor, 1)
    manifest = historical_working_source(manifest_path, (ROOT / manifest_path).read_text(encoding="utf-8"))
    if manifest != expected_manifest:
        raise SystemExit("Android component manifest changed outside reviewed maintenance")
    settings = sources[SOURCE + "ui/profile/ProfileSettingsActivity.kt"]
    for contract in ('const val EXTRA_PROFILE_ID = "id"', 'const val EXTRA_IS_SUBSCRIPTION = "sub"'):
        if contract not in settings:
            raise SystemExit("Profile editor extra key changed: " + contract)
    print("Profile editor boundary verified: exact entity minus navigation; 16 routes and Intent extras unchanged")



def verify_ui_boundary(sources, back_edges):
    """Keep typed platform entry points at app wiring and fence implementation imports."""
    old = PREFIX + ".group.GroupInterfaceAdapter"
    owner = PREFIX + ".ui.subscription"
    adapter_path = SOURCE + "ui/subscription/GroupInterfaceAdapter.kt"
    adapter = sources.get(adapter_path, "")
    if not adapter or PACKAGE.search(adapter).group(1) != owner:
        raise SystemExit("Subscription UI adapter must belong to UI")
    for path, source in sources.items():
        if (old in source or PREFIX + ".ui.GroupInterfaceAdapter" in source
                or path in (SOURCE + "group/GroupInterfaceAdapter.kt", SOURCE + "ui/GroupInterfaceAdapter.kt")):
            raise SystemExit("Stale subscription UI adapter reference: " + path)
        if path != adapter_path and re.search(r"\bGroupInterfaceAdapter\b", source):
            if PACKAGE.search(source).group(1) != owner and not (
                    owner + ".GroupInterfaceAdapter" in IMPORT.findall(source)
                    or owner + ".*" in IMPORT.findall(source)
                    or owner + ".GroupInterfaceAdapter" in source):
                raise SystemExit("Missing subscription UI adapter import: " + path)
    if back_edges:
        raise SystemExit("Unexpected implementation-to-UI imports: " + repr(sorted(back_edges)))
    app = sources[SOURCE + "NieFiggerHub.kt"]
    for caller, factory, activity, call in (
        ("ServiceNotification", "profileSwitchIntent", "SwitchActivity", "service"),
        ("VpnService", "vpnPermissionIntent", "VpnRequestActivity", "this"),
    ):
        source = sources[SOURCE + f"bg/{caller}.kt"]
        if (f"import {PREFIX}.ui.{activity}" not in app
                or f"fun {factory}(context: Context) = Intent(context, {activity}::class.java)" not in app
                or f"NieFiggerHub.{factory}({call})" not in source
                or activity in source):
            raise SystemExit("Android navigation entry point changed: " + activity)
    print("UI boundary verified: the app wires both typed Android navigation entry points")



def reconstruct_group_selection(expected, sources):
    begin = expected.index("    fun currentGroupId(): Long {")
    end = expected.index("    var appTLSVersion", begin)
    moved = expected[begin:end].rstrip()
    for old, new in (
        ("fun currentGroupId(): Long {", "fun currentGroupId(\n        readSelected: () -> Long,\n        allGroups: () -> List<ProxyGroup>,\n        createGroup: (ProxyGroup) -> Long,\n        selectGroup: (Long) -> Unit,\n    ): Long {"),
        ("fun currentGroup(): ProxyGroup {", "fun currentGroup(\n        readSelected: () -> Long,\n        getById: (Long) -> ProxyGroup?,\n        allGroups: () -> List<ProxyGroup>,\n        createGroup: (ProxyGroup) -> Long,\n        selectGroup: (Long) -> Unit,\n    ): ProxyGroup {"),
        ("fun selectedGroupForImport(): Long {", "fun selectedGroupForImport(\n        currentGroup: () -> ProxyGroup,\n        allGroups: () -> List<ProxyGroup>,\n    ): Long {"),
        ("configurationStore.getLong(Key.PROFILE_GROUP, -1)", "readSelected()"),
        ("HubDatabase.groupDao.allGroups()", "allGroups()"),
        ("HubDatabase.groupDao.createGroup(", "createGroup("),
        ("HubDatabase.groupDao.getById(", "getById("),
        ("selectedGroup = groupId", "selectGroup(groupId)"),
        ("selectedGroup = group.id", "selectGroup(group.id)"),
    ):
        if old not in moved:
            raise SystemExit("Missing historical group selection anchor: " + old)
        moved = moved.replace(old, new)
    helper = "package com.niefigger.hub.database\n\nimport com.niefigger.hub.GroupType\n\n/** Group selection and fallback policy; DAO and preference ownership stays with DataStore. */\ninternal object GroupSelectionPolicy {\n" + moved + "\n}\n"
    path = SOURCE + "database/GroupSelectionPolicy.kt"
    if sources.get(layout_path(path)) != apply_parent_moves(helper, path):
        raise SystemExit("Group selection policy differs from exact reviewed extraction")
    expected = expected[:begin] + "    fun currentGroupId(): Long = GroupSelectionPolicy.currentGroupId(\n        readSelected = { configurationStore.getLong(Key.PROFILE_GROUP, -1) },\n        allGroups = { HubDatabase.groupDao.allGroups() },\n        createGroup = { HubDatabase.groupDao.createGroup(it) },\n        selectGroup = { selectedGroup = it },\n    )\n\n    fun currentGroup(): ProxyGroup = GroupSelectionPolicy.currentGroup(\n        readSelected = { configurationStore.getLong(Key.PROFILE_GROUP, -1) },\n        getById = { HubDatabase.groupDao.getById(it) },\n        allGroups = { HubDatabase.groupDao.allGroups() },\n        createGroup = { HubDatabase.groupDao.createGroup(it) },\n        selectGroup = { selectedGroup = it },\n    )\n\n    fun selectedGroupForImport(): Long = GroupSelectionPolicy.selectedGroupForImport(\n        currentGroup = { currentGroup() },\n        allGroups = { HubDatabase.groupDao.allGroups() },\n    )\n\n" + expected[end:]
    expected = expected.replace("import com.niefigger.hub.GroupType\n", "", 1)
    return expected


def reconstruct_global_settings(expected, sources):
    begin = expected.index("    fun initGlobal() {")
    end = expected.index("    var ipv6Mode", begin)
    moved = expected[begin:end].rstrip()
    for old, new in (
        ("fun initGlobal() {", "fun initGlobal(\n        readString: (String) -> String?,\n        writeSpeedInterval: (Int) -> Unit,\n        readMixedPort: () -> Int,\n        writeMixedPort: (Int) -> Unit,\n    ) {"),
        ("configurationStore.getString(", "readString("),
        ("speedInterval = 1000", "writeSpeedInterval(1000)"),
        ("mixedPort = mixedPort", "writeMixedPort(readMixedPort())"),
        ("private fun getLocalPort(key: String, default: Int): Int {", "fun getLocalPort(\n        key: String,\n        default: Int,\n        readString: (String) -> String?,\n        readUserIndex: () -> Int,\n    ): Int {"),
        ("default + userIndex", "default + readUserIndex()"),
        ("private fun saveLocalPort(key: String, value: Int) {", "fun saveLocalPort(\n        key: String,\n        value: Int,\n        writeString: (String, String) -> Unit,\n    ) {"),
        ("configurationStore.putString(key, \"$value\")", "writeString(key, \"$value\")"),
    ):
        if old not in moved:
            raise SystemExit("Missing historical global settings anchor: " + old)
        moved = moved.replace(old, new)
    helper = "package com.niefigger.hub.database\n\nimport com.niefigger.hub.Key\nimport com.niefigger.hub.ktx.parsePort\n\n/** Global preference initialization and local port encoding; storage remains owned by DataStore. */\ninternal object GlobalSettingsPolicy {\n" + moved + "\n}\n"
    path = SOURCE + "database/GlobalSettingsPolicy.kt"
    if sources.get(layout_path(path)) != apply_utils_caller(helper, path):
        raise SystemExit("Global settings policy differs from exact reviewed extraction")
    expected = expected[:begin] + "    fun initGlobal() = GlobalSettingsPolicy.initGlobal(\n        readString = { configurationStore.getString(it) },\n        writeSpeedInterval = { speedInterval = it },\n        readMixedPort = { mixedPort },\n        writeMixedPort = { mixedPort = it },\n    )\n\n    private fun getLocalPort(key: String, default: Int): Int = GlobalSettingsPolicy.getLocalPort(\n        key, default,\n        readString = { configurationStore.getString(it) },\n        readUserIndex = { userIndex },\n    )\n\n    private fun saveLocalPort(key: String, value: Int) = GlobalSettingsPolicy.saveLocalPort(\n        key, value,\n        writeString = { name, encoded -> configurationStore.putString(name, encoded) },\n    )\n\n" + expected[end:]
    return expected.replace("import com.niefigger.hub.ktx.parsePort\n", "", 1)


def apply_preference_delegate_imports(value):
    for name in ("boolean", "int", "long", "string", "stringToInt", "stringToIntIfExists"):
        old = "import " + PREFIX + ".ktx." + name + "\n"
        if value.count(old) != 1:
            raise SystemExit("Missing historical preference delegate import: " + name)
        value = value.replace(old, "import " + PREFIX + ".database.preference." + name + "\n", 1)
    return value


def reconstruct_persistent_datastore(before, sources):
    """Reconstruct the reviewed DataStore extraction from an earlier baseline."""
    path = SOURCE + "database/DataStore.kt"
    removed = (
        "import " + PREFIX + ".bg.BaseService\n",
        "import " + PREFIX + ".bg.VpnService\n",
        "    // share service state in main & bg process\n    @Volatile\n    var serviceState = BaseService.State.Idle\n\n",
        "    // only in bg process\n    var vpnService: VpnService? = null\n    var baseService: BaseService.Interface? = null\n\n    // main\n\n    var runningTest = false\n\n",
    )
    expected = before
    for fragment in removed:
        if expected.count(fragment) != 1:
            raise SystemExit("Unexpected baseline DataStore runtime declaration")
        expected = expected.replace(fragment, "")
    expected = reconstruct_group_selection(expected, sources)
    expected = reconstruct_global_settings(expected, sources)
    expected = apply_preference_delegate_imports(expected)
    return apply_parent_moves(expected, path)


def verify_runtime_state_boundary(sources):
    """DataStore must match the persisted-settings baseline minus runtime fields."""
    path = SOURCE + "database/DataStore.kt"
    before = git("show", BASELINE + ":" + path)
    if sources[path] != reconstruct_persistent_datastore(before, sources):
        raise SystemExit("DataStore differs from the persistent baseline minus runtime fields")
    if re.search(r"\b(?:BaseService|VpnService|ProcessRuntimeState|serviceState|vpnService|baseService|runningTest)\b", sources[path]):
        raise SystemExit("Runtime dependency in DataStore")
    runtime_path = SOURCE + "bg/ProcessRuntimeState.kt"
    runtime = sources.get(runtime_path, "")
    if PACKAGE.search(runtime) is None or PACKAGE.search(runtime).group(1) != PREFIX + ".bg":
        raise SystemExit("Missing process-local runtime owner")
    declarations = re.findall(r"(?m)^    (?:@Volatile\n    )?var (?:serviceState|vpnService|baseService|runningTest)[^\n]*$", runtime)
    expected_declarations = [
        "    @Volatile\n    var serviceState = BaseService.State.Idle",
        "    var vpnService: VpnService? = null",
        "    var baseService: BaseService.Interface? = null",
        "    var runningTest = false",
    ]
    if declarations != expected_declarations or "internal object ProcessRuntimeState {" not in runtime:
        raise SystemExit("Runtime field types, defaults or volatility changed")
    if re.search(r"\b(?:DataStore|RoomPreferenceDataStore|configurationStore|profileCacheStore)\b", runtime):
        raise SystemExit("Runtime owner must not access persistent storage")
    print("Runtime boundary verified: four process-local fields, persistent DataStore exact after reviewed group/global settings extraction")


def report_runtime_state_references(sources):
    """Lexical inventory; inspect aliases and indirect accesses separately."""
    pattern = re.compile(r"\b(DataStore|ProcessRuntimeState)\s*\.\s*(serviceState|vpnService|baseService|runningTest)\b")
    counts = collections.Counter()
    for path, source in sorted(sources.items()):
        for match in pattern.finditer(source):
            owner, field = match.groups()
            line = source.count("\n", 0, match.start()) + 1
            tail = source[match.end():]
            if re.match(r"\s*=(?!=)", tail):
                kind = "WRITE"
            else:
                kind = "REFERENCE"
            counts[(owner, field, kind)] += 1
            print("RUNTIME_REF", path.removeprefix(SOURCE) + ":" + str(line), owner, field, kind)
    for (owner, field, kind), count in sorted(counts.items()):
        print("RUNTIME_TOTAL", owner, field, kind, count)
    print("Runtime inventory is lexical, not a semantic read/write or thread analysis.")



def verify_migrated_runtime_consumers(sources):
    """No tracked app source may use the removed DataStore runtime API."""
    fields = r"(?:serviceState|vpnService|baseService|runningTest)"
    methods = r"(?:get|set)(?:ServiceState|VpnService|BaseService|RunningTest)"
    member = r"(?:" + fields + "|" + methods + r")"
    for path in git("ls-files", "--", "app/src/").splitlines():
        if not path.endswith((".kt", ".java")):
            continue
        source = sources.get(path)
        if source is None:
            source = (ROOT / path).read_text(encoding="utf-8")
        owners = ["DataStore"]
        owners.extend(re.findall(r"(?m)^\s*import\s+[\w.]+\.DataStore\s+as\s+(\w+)", source))
        for owner in owners:
            pattern = r"\b" + re.escape(owner) + r"\s*(?:\.\s*(?:INSTANCE\s*\.\s*)?|::\s*)" + member + r"\b"
            if re.search(pattern, source):
                raise SystemExit("Stale runtime access through DataStore: " + path)
        if re.search(r"(?m)^\s*import\s+(?:static\s+)?[\w.]+\.DataStore\.(?:\*|" + member + r"\b)", source):
            raise SystemExit("Runtime API or wildcard member import from DataStore: " + path)
    print("Runtime consumers verified: no qualified legacy runtime accesses in tracked app Kotlin/Java sources")



def verify_service_state_abi(sources):
    """State ordinals and flags travel across private Binder and must remain stable."""
    path = SOURCE + "bg/BaseService.kt"
    baseline = git("show", "649f31d6e92db2b17374af3b8c0fc97f1c3c34cd:" + path)
    pattern = re.compile(r"(?ms)^    enum class State\(\n.*?^    \}\n")
    expected = pattern.search(baseline)
    actual = pattern.search(sources[path])
    if expected is None or actual is None or expected.group(0) != actual.group(0):
        raise SystemExit("BaseService.State Binder ordinal/flag contract changed")
    print("BaseService.State ABI verified: six states, original ordinals and flags")



def verify_dashboard_query_boundary(sources):
    """Preserve session fences, JSON caps, and Binder dispatch in the extracted read queries."""
    path = SOURCE + "bg/BaseService.kt"
    baseline = git("show", "649f31d6e92db2b17374af3b8c0fc97f1c3c34cd:" + path)
    service = sources[path]
    queries = sources.get(SOURCE + "bg/ServiceDashboardQueries.kt", "")
    for old, new, args, result, call in (
        ("getDashboardProfiles", "readDashboardProfiles", "sessionId: Long", "String", "sessionId"),
        ("getActiveChainProfileId", "readActiveChainProfileId", "sessionId: Long", "Long", "sessionId"),
        ("getChainStatisticsPlan", "readChainStatisticsPlan", "sessionId: Long, profileId: Long", "String", "sessionId, profileId"),
    ):
        signature = "fun " + old + "(" + args + "): " + result
        pattern = r"(?ms)^        " + re.escape(signature) + r" \{\n.*?^        \}\n"
        match = re.search(pattern, baseline)
        if match is None:
            raise SystemExit("Missing dashboard query baseline: " + old)
        moved = "\n".join(line[8:] for line in match.group(0).rstrip().splitlines())
        moved = moved.replace("fun " + old + "(", "internal fun BaseService.Data." + new + "(", 1)
        if moved + "\n" not in queries:
            raise SystemExit("Dashboard query extraction changed behavior: " + old)
        if "        " + signature + " = " + new + "(" + call + ")\n" not in service:
            raise SystemExit("Dashboard query forwarding changed: " + old)
        binder_pattern = r"(?ms)^        override " + re.escape(signature) + r" =\n.*?^            \}\n"
        binder = re.search(binder_pattern, baseline)
        if binder is None or binder.group(0) not in service:
            raise SystemExit("Dashboard Binder dispatch changed: " + old)
    print("Dashboard query boundary verified: three query bodies and Binder dispatch unchanged")



def verify_selector_boundary(sources):
    """Keep selector checks and commands equivalent to the tested checkpoint."""
    path = SOURCE + "bg/BaseService.kt"
    baseline = git("show", "649f31d6e92db2b17374af3b8c0fc97f1c3c34cd:" + path)
    service = sources[path]
    for signature, moved_signature, call, filename in (
        ("private fun applyProfileSelection()", "internal fun BaseService.Data.applySelectedProfile(service: BaseService.Interface)", "applySelectedProfile(service)", "ServiceProfileSelection.kt"),
        ("private fun selectorConfigurationChanged(groups: LongArray, profiles: LongArray, subscriptionRefresh: Boolean)", "internal fun BaseService.Data.handleSelectorConfigurationChange(service: BaseService.Interface, groups: LongArray, profiles: LongArray, subscriptionRefresh: Boolean)", "handleSelectorConfigurationChange(service, groups, profiles, subscriptionRefresh)", "ServiceProfileSelection.kt"),
        ("fun getSelectorProbeTag(sessionId: Long, profileId: Long): String", "internal fun BaseService.Data.readSelectorProbeTag(sessionId: Long, profileId: Long): String", "readSelectorProbeTag(sessionId, profileId)", "ServiceSelectorQueries.kt"),
        ("fun selectManagedOutbound(sessionId: Long, group: String, tag: String): Int", "internal fun BaseService.Data.applyManagedOutboundSelection(service: BaseService.Interface, sessionId: Long, group: String, tag: String): Int", "applyManagedOutboundSelection(service, sessionId, group, tag)", "ServiceProfileSelection.kt"),
        ("fun reload(routingChanged: Boolean = false)", "internal fun BaseService.Interface.reloadSelectedProfile(routingChanged: Boolean)", "reloadSelectedProfile(routingChanged)", "ServiceProfileSelection.kt"),
        ("fun canReloadSelector(ent: ProxyEntity? = HubDatabase.proxyDao.getById(DataStore.selectedProxy)): Boolean", "internal fun BaseService.Interface.isSelectorReloadEligible(ent: ProxyEntity?): Boolean", "isSelectorReloadEligible(ent)", "ServiceSelectorQueries.kt"),
    ):
        pattern = r"(?ms)^        " + re.escape(signature) + r" \{\n.*?^        \}\n"
        original = re.search(pattern, baseline)
        if original is None:
            raise SystemExit("Missing selector baseline: " + signature)
        moved = "\n".join(line[8:] for line in original.group(0).rstrip().splitlines())
        moved = moved.replace(signature, moved_signature, 1)
        if moved + "\n" not in sources.get(SOURCE + "bg/" + filename, ""):
            raise SystemExit("Selector extraction changed behavior: " + signature)
        if signature.startswith("private fun "):
            if "        " + signature + " = " + call + "\n" in service:
                raise SystemExit("Obsolete private selector forwarder: " + signature)
            # The two receiver-only callers are now verified by the receiver boundary.
        elif "        " + signature + " = " + call + "\n" not in service:
            raise SystemExit("Selector forwarding changed: " + signature)
    for name in ("getSelectorProbeTag", "selectManagedOutbound"):
        pattern = r"(?ms)^        override fun " + name + r"\(.*?^            \}\n"
        original = re.search(pattern, baseline)
        if original is None or original.group(0) not in service:
            raise SystemExit("Selector Binder dispatch changed: " + name)
    print("Selector boundary verified: six extracted bodies and original Binder dispatch")



def verify_binder_callback_boundary(sources):
    """Preserve the Binder facade and exact callback protocol during extraction."""
    path = SOURCE + "bg/BaseService.kt"
    baseline = git("show", "ca5deb256922b553f0cbdafab150bc9fcf898f1a:" + path)
    def binder_block(source):
        return source[source.index("    class Binder("):source.index("    interface Interface {")]
    expected = binder_block(baseline)
    replacements = (
        ("        private val callbacks = object : RemoteCallbackList<IHubServiceCallback>() {\n            override fun onCallbackDied(callback: IHubServiceCallback?, cookie: Any?) {\n                if (callback != null) callbackIdMap.remove(callback)\n                super.onCallbackDied(callback, cookie)\n            }\n        }\n\n        val callbackIdMap: MutableMap<IHubServiceCallback, Int> = java.util.concurrent.ConcurrentHashMap()\n\n", "        private val callbackRegistry = ServiceCallbackRegistry()\n        val callbackIdMap: MutableMap<IHubServiceCallback, Int> = callbackRegistry.callbackIdMap\n\n"),
        ("        override fun registerCallback(cb: IHubServiceCallback, id: Int) {\n            if (id == HubConnection.CONNECTION_ID_RESTART_BG) {\n                Runtime.getRuntime().exit(0)\n                return\n            }\n            if (!callbackIdMap.containsKey(cb)) {\n                callbacks.register(cb)\n            }\n            callbackIdMap[cb] = id\n        }\n\n", "        override fun registerCallback(cb: IHubServiceCallback, id: Int) {\n            if (id == HubConnection.CONNECTION_ID_RESTART_BG) {\n                Runtime.getRuntime().exit(0)\n                return\n            }\n            callbackRegistry.registerCallback(cb, id)\n        }\n\n"),
        ("        private val broadcastMutex = Mutex()\n\n        suspend fun broadcast(work: (IHubServiceCallback) -> Unit) {\n            broadcastMutex.withLock {\n                val count = callbacks.beginBroadcast()\n                try {\n                    repeat(count) {\n                        try {\n                            work(callbacks.getBroadcastItem(it))\n                        } catch (_: RemoteException) {\n                        } catch (_: Exception) {\n                        }\n                    }\n                } finally {\n                    callbacks.finishBroadcast()\n                }\n            }\n        }\n\n", "        suspend fun broadcast(work: (IHubServiceCallback) -> Unit) = callbackRegistry.broadcast(work)\n\n"),
        ("        override fun unregisterCallback(cb: IHubServiceCallback) {\n            callbackIdMap.remove(cb)\n            callbacks.unregister(cb)\n        }\n\n", "        override fun unregisterCallback(cb: IHubServiceCallback) = callbackRegistry.unregisterCallback(cb)\n\n"),
        ("            callbacks.kill()\n", "            callbackRegistry.kill()\n"),
    )
    for before, after in replacements:
        if expected.count(before) != 1:
            raise SystemExit("Unexpected Binder callback baseline")
        expected = expected.replace(before, after, 1)
    # 12.4.4b: move only read-query bodies, keeping original dispatch and event capture.
    query_replacements = (
        ("        override fun getSelectorSessionId(): Long =\n            runBlocking(Dispatchers.Main.immediate) {\n                data?.takeIf { it.state == State.Connected && !it.destroyed }?.selectorSessionId ?: 0L\n            }\n", "        override fun getSelectorSessionId(): Long =\n            runBlocking(Dispatchers.Main.immediate) {\n                readSelectorSessionId(data)\n            }\n"),
        ("        override fun getDashboardSessionState(): LongArray =\n            runBlocking(Dispatchers.Main.immediate) {\n                val owner = data\n                val state = owner?.state ?: State.Idle\n                val id = owner?.takeIf { state.connected && !it.destroyed }?.selectorSessionId ?: 0L\n                longArrayOf(state.ordinal.toLong(), id, android.os.SystemClock.elapsedRealtimeNanos())\n            }\n", "        override fun getDashboardSessionState(): LongArray =\n            runBlocking(Dispatchers.Main.immediate) {\n                readDashboardSessionState(data)\n            }\n"),
        ("        private fun serviceControlSnapshot(): LongArray {\n            val owner = data?.takeUnless { it.destroyed }\n            return longArrayOf(\n                (owner?.state ?: State.Idle).ordinal.toLong(),\n                (owner?.rootHealth ?: RootHealth.UNKNOWN).ordinal.toLong(),\n                android.os.SystemClock.elapsedRealtimeNanos()\n            )\n        }\n", "        private fun serviceControlSnapshot(): LongArray = readServiceControlSnapshot(data)\n"),
        ("        override fun getDashboardTrafficHistory(sessionId: Long): LongArray =\n            runBlocking(Dispatchers.Main.immediate) {\n                val current = data?.takeIf { it.state == State.Connected && !it.destroyed &&\n                    it.selectorSessionId == sessionId && sessionId != 0L }\n                current?.trafficHistory?.snapshot(sessionId, android.os.SystemClock.elapsedRealtime())\n                    ?: LongArray(0)\n            }\n", "        override fun getDashboardTrafficHistory(sessionId: Long): LongArray =\n            runBlocking(Dispatchers.Main.immediate) {\n                readDashboardTrafficHistory(data, sessionId)\n            }\n"),
        ("        override fun getServicePssBytes(): Long {\n            // Measure the service's own address space on the Binder thread.\n            // Android throttles ActivityManager queries for other processes.\n            if (android.os.Binder.getCallingPid() == android.os.Process.myPid()) return -1L\n            return runCatching {\n                val info = android.os.Debug.MemoryInfo()\n                android.os.Debug.getMemoryInfo(info)\n                info.totalPss.toLong().takeIf { it > 0 }?.times(1024) ?: -1L\n            }.getOrDefault(-1L)\n        }\n", "        override fun getServicePssBytes(): Long = readServicePssBytes()\n"),
    )
    for before, after in query_replacements:
        if expected.count(before) != 1:
            raise SystemExit("Unexpected Binder query baseline")
        expected = expected.replace(before, after, 1)
    if sources.get(SOURCE + "bg/ServiceBinderQueries.kt", "") != "package com.niefigger.hub.bg\n\nimport com.niefigger.hub.bg.BaseService.State\nimport com.niefigger.hub.bg.root.RootHealth\n\n/** Read-only Binder snapshots. Callers retain their original thread and event timing. */\ninternal fun readSelectorSessionId(data: BaseService.Data?): Long =\n    data?.takeIf { it.state == State.Connected && !it.destroyed }?.selectorSessionId ?: 0L\n\ninternal fun readDashboardSessionState(data: BaseService.Data?): LongArray {\n    val owner = data\n    val state = owner?.state ?: State.Idle\n    val id = owner?.takeIf { state.connected && !it.destroyed }?.selectorSessionId ?: 0L\n    return longArrayOf(state.ordinal.toLong(), id, android.os.SystemClock.elapsedRealtimeNanos())\n}\n\ninternal fun readServiceControlSnapshot(data: BaseService.Data?): LongArray {\n    val owner = data?.takeUnless { it.destroyed }\n    return longArrayOf(\n        (owner?.state ?: State.Idle).ordinal.toLong(),\n        (owner?.rootHealth ?: RootHealth.UNKNOWN).ordinal.toLong(),\n        android.os.SystemClock.elapsedRealtimeNanos()\n    )\n}\n\ninternal fun readDashboardTrafficHistory(data: BaseService.Data?, sessionId: Long): LongArray {\n    val current = data?.takeIf { it.state == State.Connected && !it.destroyed &&\n        it.selectorSessionId == sessionId && sessionId != 0L }\n    return current?.trafficHistory?.snapshot(sessionId, android.os.SystemClock.elapsedRealtime())\n        ?: LongArray(0)\n}\n\ninternal fun readServicePssBytes(): Long {\n    // Measure the service's own address space on the Binder thread.\n    // Android throttles ActivityManager queries for other processes.\n    if (android.os.Binder.getCallingPid() == android.os.Process.myPid()) return -1L\n    return runCatching {\n        val info = android.os.Debug.MemoryInfo()\n        android.os.Debug.getMemoryInfo(info)\n        info.totalPss.toLong().takeIf { it > 0 }?.times(1024) ?: -1L\n    }.getOrDefault(-1L)\n}\n":
        raise SystemExit("Binder read-query bodies changed beyond reviewed extraction")
    if binder_block(sources[path]) != expected:
        raise SystemExit("Binder facade changed beyond reviewed callback and query delegation")
    registry = sources.get(SOURCE + "bg/ServiceCallbackRegistry.kt", "")
    expected_registry = "package com.niefigger.hub.bg\n\nimport android.os.RemoteCallbackList\nimport android.os.RemoteException\nimport com.niefigger.hub.aidl.IHubServiceCallback\nimport kotlinx.coroutines.sync.Mutex\nimport kotlinx.coroutines.sync.withLock\n\n/** One callback registry per Binder; preserves the original registration and broadcast protocol. */\ninternal class ServiceCallbackRegistry {\n    private val callbacks = object : RemoteCallbackList<IHubServiceCallback>() {\n        override fun onCallbackDied(callback: IHubServiceCallback?, cookie: Any?) {\n            if (callback != null) callbackIdMap.remove(callback)\n            super.onCallbackDied(callback, cookie)\n        }\n    }\n\n    val callbackIdMap: MutableMap<IHubServiceCallback, Int> = java.util.concurrent.ConcurrentHashMap()\n\n    fun registerCallback(cb: IHubServiceCallback, id: Int) {\n        if (!callbackIdMap.containsKey(cb)) {\n            callbacks.register(cb)\n        }\n        callbackIdMap[cb] = id\n    }\n\n    private val broadcastMutex = Mutex()\n\n    suspend fun broadcast(work: (IHubServiceCallback) -> Unit) {\n        broadcastMutex.withLock {\n            val count = callbacks.beginBroadcast()\n            try {\n                repeat(count) {\n                    try {\n                        work(callbacks.getBroadcastItem(it))\n                    } catch (_: RemoteException) {\n                    } catch (_: Exception) {\n                    }\n                }\n            } finally {\n                callbacks.finishBroadcast()\n            }\n        }\n    }\n\n    fun unregisterCallback(cb: IHubServiceCallback) {\n        callbackIdMap.remove(cb)\n        callbacks.unregister(cb)\n    }\n\n    fun kill() {\n        callbacks.kill()\n    }\n}\n"
    if registry != expected_registry:
        raise SystemExit("Callback registry changed beyond reviewed extraction")
    print("Binder boundary verified: registry protocol, read queries, event dispatch, scope and close order")



def apply_reviewed_localized_messages(expected, relative):
    """Replay exact reviewed presentation changes, preserving every other line."""
    changes = {
        "bg/ServiceNotification.kt": (
            ("package com.niefigger.hub.bg\n\n", "package com.niefigger.hub.bg\n\nimport androidx.core.content.ContextCompat\n"),
            (".setTicker(service.getString(R.string.forward_success))", ".setTicker(ContextCompat.getString(service, R.string.forward_success))"),
            ("    private suspend fun updateActions() {\n        service as Context\n", "    private suspend fun updateActions() {\n        service as Context\n        val localized = ContextCompat.getContextForLanguage(service)\n"),
            ("0, service.getText(R.string.stop), PendingIntent.getBroadcast(", "0, localized.getText(R.string.stop), PendingIntent.getBroadcast("),
            ("0, service.getString(R.string.action_switch), PendingIntent.getActivity(", "0, localized.getString(R.string.action_switch), PendingIntent.getActivity("),
            ("0, service.getString(R.string.reset_connections),", "0, localized.getString(R.string.reset_connections),"),
        ),
        "bg/ServiceEvents.kt": (
            ("package com.niefigger.hub.bg\n\n", "package com.niefigger.hub.bg\n\nimport com.niefigger.hub.R\nimport androidx.core.content.ContextCompat\n"),
            ("Toast.makeText(ctx, \"Reset upstream connections done\", Toast.LENGTH_SHORT)", "Toast.makeText(ctx, ContextCompat.getString(ctx, R.string.reset_upstream_done), Toast.LENGTH_SHORT)"),
        ),
        "bg/ServiceSessionLifecycle.kt": (
            ("package com.niefigger.hub.bg\n\n", "package com.niefigger.hub.bg\n\nimport com.niefigger.hub.util.android.serviceErrorMessage\nimport androidx.core.content.ContextCompat\n"),
            ("            stopRunner(\n                false, \"${getString(R.string.service_failed)}: ${exc.readableMessage}\"", "            val localized = ContextCompat.getContextForLanguage(this@startSessionUnlocked as Context)\n            stopRunner(\n                false, localized.getString(R.string.service_failed, localized.serviceErrorMessage(exc.readableMessage))"),
        ),
        "ui/BackupFragment.kt": (
            ("snackbar(\"Backup export expired; export again\")", "snackbar(getString(R.string.backup_export_expired))"),
            ("alert(\"Cannot verify VPN service state\")", "alert(getString(R.string.backup_service_state_unknown))"),
            ("error(\"Another restore or service start is in progress\")", "error(getString(R.string.backup_restore_already_busy))"),
        ),
    }
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            raise SystemExit("Historical localized message anchor mismatch: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def diagnose_reviewed_anchor(original, relative):
    """Compare the reconstructed input against pre-localization only for diagnostics."""
    path = SOURCE + relative
    if relative.endswith("Test.kt"):
        path = path.replace("/main/", "/test/", 1)
    baseline = git("show", "36d8b2170c51a14eccd06c4a4a0dff9bf1fb7015:" + path)
    source_matches(original, baseline, path + " (historical input versus pre-localization)")


def apply_reviewed_ui_changes(expected, relative):
    """Exact contextual hunks from reviewed localization and Custom Tabs fixes."""
    if relative == "ui/AboutFragment.kt":
        return replay_reviewed_commit(expected, SOURCE + relative, "2db5f795054e8cf1f64114d81b53773752e5ecfb")
    if relative == "ui/GroupFragment.kt":
        return replay_reviewed_commit(expected, SOURCE + relative, "1e9f7cb57526c1ed6895f6a4a67edf307438b764")
    if relative == "ui/DashboardFragment.kt":
        return replay_dashboard_localization(expected, relative)
    reviewed_sequences = {
        "ui/SimpleMenuPreference.kt": ("833fecc518120c502f6c2d76e8e532b27b5b8abf",),
        "widget/AppListPreference.kt": ("ef4045e845a7ca0f984744f111e8125606372f4d",),
        "widget/QRCodeDialog.kt": ("1e9f7cb57526c1ed6895f6a4a67edf307438b764",),
        "widget/StatsBar.kt": ("975533e02a2700d9d08431966a10c386dd791f4d", "2dd35936f50ff9feccce828ef5777088405e35b4"),
        "ui/DnsRulesActivity.kt": ("4c270bb0201dba30932cc2715c0c8ebfac095a0d", "ef4045e845a7ca0f984744f111e8125606372f4d"),
    }
    if relative in reviewed_sequences:
        for commit in reviewed_sequences[relative]:
            expected = replay_reviewed_commit(expected, SOURCE + relative, commit)
        return expected
    if relative in ("ui/NativeSettingsFragment.kt", "ui/SettingsPreferenceFragment.kt"):
        for commit in ("764f414735971d2a597c4e6d3bf0047c1fa5b241",
                       "1e9f7cb57526c1ed6895f6a4a67edf307438b764"):
            expected = replay_reviewed_commit(expected, SOURCE + relative, commit)
        return expected
    changes = {
        "ui/MainActivity.kt": (
            (".setTitle(\"Preview Build\")", ".setTitle(getString(R.string.preview_build_title))"),
        ),
        "ui/profile/ConfigEditActivity.kt": (
            ("android.widget.Toast.makeText(this, \"Editor session lost. Reopen the profile.\", android.widget.Toast.LENGTH_LONG).show()", "android.widget.Toast.makeText(this, getString(R.string.profile_editor_session_lost), android.widget.Toast.LENGTH_LONG).show()"),
        ),
        "ui/ConfigurationFragment.kt": (
            ("package com.niefigger.hub.ui\n\nimport com.niefigger.hub.ui.reorder.DragCommitQueue\nimport com.niefigger.hub.ui.reorder.DragOrderPolicy", "package com.niefigger.hub.ui\n\nimport androidx.core.content.ContextCompat\nimport com.niefigger.hub.ui.qr.QrFailure\nimport com.niefigger.hub.ui.reorder.DragCommitQueue\nimport com.niefigger.hub.ui.reorder.DragOrderPolicy"),
            ("                        }\n                        if (proxies.isEmpty()) onMainDispatcher {\n                            showImportMessage(app.getString(R.string.no_proxies_found_in_file))\n                        } else import(proxies, xrayProfiles, xrayChains)\n                    } catch (e: kotlinx.coroutines.CancellationException) {", "                        }\n                        if (proxies.isEmpty()) onMainDispatcher {\n                            showImportMessage(ContextCompat.getString(app, R.string.no_proxies_found_in_file))\n                        } else import(proxies, xrayProfiles, xrayChains)\n                    } catch (e: kotlinx.coroutines.CancellationException) {"),
            ("            DataStore.editingGroup = targetId\n            val count = proxies.size + xrayChains.size\n            val added = app.resources.getQuantityString(R.plurals.added, count, count)\n            showImportMessage(if (xrayProfiles) \"$added. ${app.getString(R.string.xray_import_profiles_only)}\" else added)\n        }\n    }", "            DataStore.editingGroup = targetId\n            val count = proxies.size + xrayChains.size\n            val localized = ContextCompat.getContextForLanguage(app)\n            val added = localized.resources.getQuantityString(R.plurals.added, count, count)\n            showImportMessage(if (xrayProfiles) \"$added. ${localized.getString(R.string.xray_import_profiles_only)}\" else added)\n        }\n    }"),
            ("                        val proxies = RawUpdater.parseRaw(text, onXrayChains = { xrayChains.addAll(it) }) { xrayProfiles = true }\n                        if (proxies.isNullOrEmpty()) onMainDispatcher {\n                            showImportMessage(app.getString(R.string.no_proxies_found_in_clipboard))\n                        } else import(proxies, xrayProfiles, xrayChains)\n                    } catch (e: kotlinx.coroutines.CancellationException) {", "                        val proxies = RawUpdater.parseRaw(text, onXrayChains = { xrayChains.addAll(it) }) { xrayProfiles = true }\n                        if (proxies.isNullOrEmpty()) onMainDispatcher {\n                            showImportMessage(ContextCompat.getString(app, R.string.no_proxies_found_in_clipboard))\n                        } else import(proxies, xrayProfiles, xrayChains)\n                    } catch (e: kotlinx.coroutines.CancellationException) {"),
            ("                                .setMessage(R.string.delete_confirm_prompt)\n                                .setPositiveButton(R.string.yes) { _, _ ->\n                                    runOnDefaultDispatcher {\n                                        try {\n                                            ProfileManager.deleteProfiles(toClear.map { it.id })\n                                        } catch (e: Exception) {\n                                            onMainDispatcher {\n                                                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                                                    .setMessage(e.message ?: \"Unable to delete profiles\")\n                                                    .setPositiveButton(android.R.string.ok, null).show()\n                                            }\n                                        }\n                                    }\n                                }\n                                .setNegativeButton(R.string.no, null)\n                                .show()\n                        }", "                                .setMessage(R.string.delete_confirm_prompt)\n                                .setPositiveButton(R.string.yes) { _, _ ->\n                                    runOnDefaultDispatcher {\n                                        try {\n                                            ProfileManager.deleteProfiles(toClear.map { it.id })\n                                        } catch (e: Exception) {\n                                            onMainDispatcher {\n                                                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                                                    .setMessage(e.message ?: getString(R.string.profile_delete_multiple_failed))\n                                                    .setPositiveButton(android.R.string.ok, null).show()\n                                            }\n                                        }\n                                    }\n                                }\n                                .setNegativeButton(R.string.no, null)\n                                .show()\n                        }"),
            ("                                )\n                                .setPositiveButton(R.string.yes) { _, _ ->\n                                    runOnDefaultDispatcher {\n                                        try {\n                                            ProfileManager.deleteProfiles(toClear.map { it.id })\n                                        } catch (e: Exception) {\n                                            onMainDispatcher {\n                                                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                                                    .setMessage(e.message ?: \"Unable to delete profiles\")\n                                                    .setPositiveButton(android.R.string.ok, null).show()\n                                            }\n                                        }\n                                    }\n                                }\n                                .setNegativeButton(R.string.no, null)\n                                .show()\n                        }", "                                )\n                                .setPositiveButton(R.string.yes) { _, _ ->\n                                    runOnDefaultDispatcher {\n                                        try {\n                                            ProfileManager.deleteProfiles(toClear.map { it.id })\n                                        } catch (e: Exception) {\n                                            onMainDispatcher {\n                                                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                                                    .setMessage(e.message ?: getString(R.string.profile_delete_multiple_failed))\n                                                    .setPositiveButton(android.R.string.ok, null).show()\n                                            }\n                                        }\n                                    }\n                                }\n                                .setNegativeButton(R.string.no, null)\n                                .show()\n                        }"),
            ("                        onMainDispatcher {\n                            if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                                .setMessage(e.message ?: \"Unable to save order\")\n                                .setPositiveButton(android.R.string.ok, null).show()\n                        }", "                        onMainDispatcher {\n                            if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                                .setMessage(e.message ?: getString(R.string.ui_order_save_failed))\n                                .setPositiveButton(android.R.string.ok, null).show()\n                        }"),
            ("                                onMainDispatcher {\n                                    if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                                        .setMessage(e.message ?: \"Unable to delete profile\")\n                                        .setPositiveButton(android.R.string.ok, null).show()\n                                }", "                                onMainDispatcher {\n                                    if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                                        .setMessage(e.message ?: getString(R.string.profile_delete_single_failed))\n                                        .setPositiveButton(android.R.string.ok, null).show()\n                                }"),
            ("                                        val group = HubDatabase.groupDao.getById(selected.groupId)\n                                        require(group == null || (group.frontProxy <= 0L && group.landingProxy <= 0L)) {\n                                            \"Group front/landing proxies cannot be represented by portable chain export\"\n                                        }\n                                        val link = ProfileQrPayload.build(selected, ProfileQrPayload.Format.SN) {", "                                        val group = HubDatabase.groupDao.getById(selected.groupId)\n                                        require(group == null || (group.frontProxy <= 0L && group.landingProxy <= 0L)) {\n                                            getString(R.string.portable_chain_group_proxies)\n                                        }\n                                        val link = ProfileQrPayload.build(selected, ProfileQrPayload.Format.SN) {"),
            ("                            )\n                        }\n                    }\n                } catch (e: Exception) {\n                    Logs.w(e)\n                    (activity as MainActivity).snackbar(e.readableMessage).show()", "                            )\n                        }\n                    }\n                } catch (e: QrFailure) {\n                    (activity as MainActivity).snackbar(e.messageRes).show()\n                    return true\n                } catch (e: Exception) {\n                    Logs.w(e)\n                    (activity as MainActivity).snackbar(e.readableMessage).show()"),
        ),
        "ui/ScannerActivity.kt": (
            ("package com.niefigger.hub.ui\n\nimport android.Manifest\nimport android.content.Intent", "package com.niefigger.hub.ui\n\nimport com.niefigger.hub.ui.qr.QrFailure\nimport android.Manifest\nimport android.content.Intent"),
            ("                    throw e\n                } catch (e: Exception) {\n                    showImportError()\n                }\n            }", "                    throw e\n                } catch (e: Exception) {\n                    showImportError(e)\n                }\n            }"),
            ("                } catch (e: Exception) {\n                    if (session.cancelPicker()) resumeAnalysis()\n                    showImportError()\n                }\n            }", "                } catch (e: Exception) {\n                    if (session.cancelPicker()) resumeAnalysis()\n                    showImportError(e)\n                }\n            }"),
            ("        lifecycleScope.launch {\n            cameraScan.setAnalyzeImage(false)\n            try {\n                importResult(result)", "        lifecycleScope.launch {\n            cameraScan.setAnalyzeImage(false)\n            var error = R.string.action_import_err\n            try {\n                importResult(result)"),
            ("                // Retry requires explicit user action; do not keep importing\n                // the same invalid QR in every camera frame.\n            }\n            completeImport()\n        }\n        return true", "                // Retry requires explicit user action; do not keep importing\n                // the same invalid QR in every camera frame.\n                error = (e as? QrFailure)?.messageRes ?: R.string.action_import_err\n            }\n            completeImport(error)\n        }\n        return true"),
            ("    }\n\n    private fun showImportError() {\n        // Some parser exceptions contain credentials. Do not show or log the QR payload.\n        Toast.makeText(this, getString(R.string.action_import_err), Toast.LENGTH_SHORT).show()\n    }\n", "    }\n\n    private fun showImportError(error: Exception? = null) {\n        // Some parser exceptions contain credentials. Do not show or log the QR payload.\n        Toast.makeText(this, (error as? QrFailure)?.messageRes ?: R.string.action_import_err, Toast.LENGTH_SHORT).show()\n    }\n"),
            ("    }\n\n    private fun completeImport() {\n        if (importedN.get() > 0 || forwardedSubscription) {\n            finishImport()", "    }\n\n    private fun completeImport(@androidx.annotation.StringRes error: Int = R.string.action_import_err) {\n        if (importedN.get() > 0 || forwardedSubscription) {\n            finishImport()"),
            ("        if (!session.fail() || isFinishing || isDestroyed) return\n        MaterialAlertDialogBuilder(this)\n            .setMessage(R.string.action_import_err)\n            .setPositiveButton(android.R.string.ok) { _, _ ->\n                if (session.retry()) resumeAnalysis()", "        if (!session.fail() || isFinishing || isDestroyed) return\n        MaterialAlertDialogBuilder(this)\n            .setMessage(error)\n            .setPositiveButton(android.R.string.ok) { _, _ ->\n                if (session.retry()) resumeAnalysis()"),
            ("    private fun finishImport() {\n        session.close()\n        if (importedN.get() > 0) {\n            Toast.makeText(this, getString(R.string.action_import_msg) + \"\\n\" +\n                importedN.get() + \" profile(s)\", Toast.LENGTH_LONG).show()\n        }\n        finish()", "    private fun finishImport() {\n        session.close()\n        val count = importedN.get()\n        if (count > 0) {\n            Toast.makeText(this, resources.getQuantityString(R.plurals.added, count, count), Toast.LENGTH_LONG).show()\n        }\n        finish()"),
        ),
        "ui/LogcatFragment.kt": (
            ("package com.niefigger.hub.ui\n\nimport android.os.Bundle\nimport android.view.View", "package com.niefigger.hub.ui\n\nimport com.niefigger.hub.util.documents.exportDocumentError\nimport android.os.Bundle\nimport android.view.View"),
            ("                        } finally { file.delete() }\n                    }\n                    if (isAdded) snackbar(\"Logs saved\").show()\n                } catch (e: Exception) {\n                    if (e is kotlinx.coroutines.CancellationException) throw e\n                    if (isAdded) snackbar(e.readableMessage).show()\n                } finally { busy.value = false }\n            }", "                        } finally { file.delete() }\n                    }\n                    if (isAdded) snackbar(getString(R.string.logs_saved)).show()\n                } catch (e: Exception) {\n                    if (e is kotlinx.coroutines.CancellationException) throw e\n                    if (isAdded) snackbar(requireContext().exportDocumentError(e)).show()\n                } finally { busy.value = false }\n            }"),
            ("                                }\n                                DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {\n                                    DropdownMenuItem(text = { Text(\"Share logs\") }, onClick = { exportMenu = false; shareLogs() })\n                                    DropdownMenuItem(text = { Text(\"Save to device\") }, onClick = {\n                                        exportMenu = false\n                                        saveLog.launch(\"niefigger_hub_${java.text.SimpleDateFormat(\"yyyyMMdd_HHmmss\", java.util.Locale.US).format(java.util.Date())}.log\")", "                                }\n                                DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {\n                                    DropdownMenuItem(text = { Text(getString(R.string.logs_share)) }, onClick = { exportMenu = false; shareLogs() })\n                                    DropdownMenuItem(text = { Text(getString(R.string.logs_save_to_device)) }, onClick = {\n                                        exportMenu = false\n                                        saveLog.launch(\"niefigger_hub_${java.text.SimpleDateFormat(\"yyyyMMdd_HHmmss\", java.util.Locale.US).format(java.util.Date())}.log\")"),
            ("                            IconButton(onClick = { confirmClear = true }, enabled = !busy.value) { Icon(painterResource(R.drawable.baseline_delete_sweep_24), getString(R.string.clear_logcat)) }\n                        })\n                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(\"Search logs\") }, singleLine = true,\n                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))\n                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {\n                        FilterChip(selected = !errorsOnly, onClick = { errorsOnly = false }, label = { Text(\"All\") })\n                        FilterChip(selected = errorsOnly, onClick = { errorsOnly = true }, label = { Text(\"Warnings & errors\") })\n                    }\n                    if (busy.value) LinearProgressIndicator(Modifier.fillMaxWidth())", "                            IconButton(onClick = { confirmClear = true }, enabled = !busy.value) { Icon(painterResource(R.drawable.baseline_delete_sweep_24), getString(R.string.clear_logcat)) }\n                        })\n                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(getString(R.string.logs_search)) }, singleLine = true,\n                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))\n                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {\n                        FilterChip(selected = !errorsOnly, onClick = { errorsOnly = false }, label = { Text(getString(R.string.ui_all)) })\n                        FilterChip(selected = errorsOnly, onClick = { errorsOnly = true }, label = { Text(getString(R.string.logs_warnings_errors)) })\n                    }\n                    if (busy.value) LinearProgressIndicator(Modifier.fillMaxWidth())"),
            ("                        SelectionContainer {\n                            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp)) {\n                                if (annotated.isEmpty()) Text(\"No logs\", color = colors.onSurfaceVariant)\n                                else Text(annotated, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)\n                            }", "                        SelectionContainer {\n                            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp)) {\n                                if (annotated.isEmpty()) Text(getString(R.string.logs_empty), color = colors.onSurfaceVariant)\n                                else Text(annotated, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)\n                            }"),
        ),
        "ui/NativeProtonFragment.kt": (
            ("package com.niefigger.hub.ui\n\nimport com.niefigger.hub.ui.generator.common.copyGeneratedConfiguration\nimport com.niefigger.hub.ui.generator.common.shareGeneratedConfiguration", "package com.niefigger.hub.ui\n\nimport com.niefigger.hub.util.documents.ExportDocumentException\nimport com.niefigger.hub.ui.generator.common.copyGeneratedConfiguration\nimport com.niefigger.hub.ui.generator.common.shareGeneratedConfiguration"),
            ("            lifecycleScope.launch {\n                try {\n                    val ok = withContext(Dispatchers.IO) {\n                        runCatching {\n                            val destination = resolver.ensureExportExtension(uri, output.fileName)\n                            resolver.writeGeneratedConfiguration(destination, output.text)\n                        }.isSuccess\n                    }\n                    notify(context, if (ok) requireContext().getString(R.string.ui_configuration_saved) else requireContext().getString(R.string.ui_unable_to_save_configuration))\n                } finally {\n                    model.saving = false", "            lifecycleScope.launch {\n                try {\n                    val result = withContext(Dispatchers.IO) {\n                        runCatching {\n                            val destination = resolver.ensureExportExtension(uri, output.fileName)\n                            resolver.writeGeneratedConfiguration(destination, output.text)\n                        }\n                    }\n                    val message = when {\n                        result.isSuccess -> R.string.ui_configuration_saved\n                        else -> (result.exceptionOrNull() as? ExportDocumentException)?.messageRes\n                            ?: R.string.ui_unable_to_save_configuration\n                    }\n                    notify(context, getString(message))\n                } finally {\n                    model.saving = false"),
        ),
        "ui/NativeWarpFragment.kt": (
            ("package com.niefigger.hub.ui\n\nimport androidx.compose.ui.res.stringResource\n", "package com.niefigger.hub.ui\n\nimport com.niefigger.hub.util.documents.ExportDocumentException\nimport androidx.compose.ui.res.stringResource\n"),
            ("        model.pendingOutput = null\n        if (uri != null && output != null) {\n            val context = requireContext().applicationContext\n            val resolver = context.contentResolver\n            model.saving = true\n            lifecycleScope.launch {\n                try {\n                    val ok = withContext(Dispatchers.IO) {\n                        runCatching {\n                            val destination = resolver.ensureExportExtension(uri, output.fileName)\n                            resolver.writeGeneratedConfiguration(destination, output.text)\n                        }.isSuccess\n                    }\n                    Toast.makeText(context, if (ok) requireContext().getString(R.string.ui_configuration_saved) else requireContext().getString(R.string.ui_unable_to_save_configuration),\n                        Toast.LENGTH_SHORT).show()\n                } finally {", "        model.pendingOutput = null\n        if (uri != null && output != null) {\n            val context = requireContext()\n            val resolver = context.contentResolver\n            model.saving = true\n            lifecycleScope.launch {\n                try {\n                    val result = withContext(Dispatchers.IO) {\n                        runCatching {\n                            val destination = resolver.ensureExportExtension(uri, output.fileName)\n                            resolver.writeGeneratedConfiguration(destination, output.text)\n                        }\n                    }\n                    val message = when {\n                        result.isSuccess -> R.string.ui_configuration_saved\n                        else -> (result.exceptionOrNull() as? ExportDocumentException)?.messageRes\n                            ?: R.string.ui_unable_to_save_configuration\n                    }\n                    Toast.makeText(context, context.getString(message),\n                        Toast.LENGTH_SHORT).show()\n                } finally {"),
        ),
        "util/documents/ExportDocuments.kt": (
            ("import android.provider.OpenableColumns\nimport androidx.activity.result.contract.ActivityResultContract\nimport java.io.IOException\nimport java.util.Locale\n\n/** Do not advertise arbitrary text-based formats as text/plain: SAF providers\n * may otherwise append .txt to the explicitly requested filename. */", "import android.provider.OpenableColumns\nimport androidx.activity.result.contract.ActivityResultContract\nimport androidx.annotation.StringRes\nimport com.niefigger.hub.R\nimport com.niefigger.hub.util.logging.readableMessage\nimport java.io.IOException\nimport java.util.Locale\n\ninternal class ExportDocumentException(@StringRes val messageRes: Int, message: String) : IOException(message)\n\ninternal fun Context.exportDocumentError(error: Exception): String =\n    (error as? ExportDocumentException)?.let { getString(it.messageRes) } ?: error.readableMessage\n\n/** Do not advertise arbitrary text-based formats as text/plain: SAF providers\n * may otherwise append .txt to the explicitly requested filename. */"),
            ("    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {\n        if (it.moveToFirst()) it.getString(0) else null\n    } ?: throw IOException(\"Cannot verify exported filename\")\n\n/** Providers can ignore the suggested MIME/name. Correct an added suffix,", "    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {\n        if (it.moveToFirst()) it.getString(0) else null\n    } ?: throw ExportDocumentException(R.string.export_filename_unverified, \"Cannot verify exported filename\")\n\n/** Providers can ignore the suggested MIME/name. Correct an added suffix,"),
            ("    if (actual == corrected) return uri\n    val renamed = DocumentsContract.renameDocument(this, uri, corrected)\n        ?: throw IOException(\"Document provider cannot preserve the requested file extension\")\n    val finalName = exportDisplayName(renamed)\n    val extension = requested.substringAfterLast('.', \"\")\n    if (!finalName.endsWith(\".$extension\", ignoreCase = true))\n        throw IOException(\"Document provider changed the requested file extension\")\n    return renamed\n}", "    if (actual == corrected) return uri\n    val renamed = DocumentsContract.renameDocument(this, uri, corrected)\n        ?: throw ExportDocumentException(R.string.export_extension_unavailable, \"Document provider cannot preserve the requested file extension\")\n    val finalName = exportDisplayName(renamed)\n    val extension = requested.substringAfterLast('.', \"\")\n    if (!finalName.endsWith(\".$extension\", ignoreCase = true))\n        throw ExportDocumentException(R.string.export_extension_changed, \"Document provider changed the requested file extension\")\n    return renamed\n}"),
        ),
        "ui/navigation/Browsers.kt": (
            ("  package com.niefigger.hub.ui.navigation\n\nimport android.content.Context\nimport android.net.Uri\nimport androidx.browser.customtabs.CustomTabColorSchemeParams\nimport androidx.browser.customtabs.CustomTabsIntent\nimport com.niefigger.hub.R\nimport com.niefigger.hub.util.display.getColorAttr\n\nfun Context.launchCustomTab(link: String) {\n    CustomTabsIntent.Builder().apply {\n        setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM)\n        setColorSchemeParams(\n            CustomTabsIntent.COLOR_SCHEME_LIGHT,\n            CustomTabColorSchemeParams.Builder().apply {\n                setToolbarColor(getColorAttr(R.attr.colorPrimary))\n            }.build()\n        )\n        setColorSchemeParams(\n            CustomTabsIntent.COLOR_SCHEME_DARK,\n            CustomTabColorSchemeParams.Builder().apply {\n                setToolbarColor(getColorAttr(R.attr.colorPrimary))\n            }.build()\n        )\n    }.build().apply {\n        if (intent.resolveActivity(packageManager) != null) {\n            launchUrl(this@launchCustomTab, Uri.parse(link))\n        }\n    }\n}", "package com.niefigger.hub.ui.navigation\n\nimport android.content.Context\nimport android.content.res.Configuration\nimport android.net.Uri\nimport androidx.browser.customtabs.CustomTabColorSchemeParams\nimport androidx.browser.customtabs.CustomTabsIntent\nimport androidx.core.content.ContextCompat\nimport com.google.android.material.color.MaterialColors\nimport com.niefigger.hub.R\n\nfun Context.launchCustomTab(link: String) {\n    // Match the activity's effective theme, including an explicit AppCompat\n    // night-mode override, instead of the system-wide browser theme.\n    val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==\n        Configuration.UI_MODE_NIGHT_YES\n    // Primary is an accent (often light in a dark Material You palette).\n    // Use the themed surface, as on the app's own top bars.\n    val surface = MaterialColors.getColor(\n        this,\n        com.google.android.material.R.attr.colorSurface,\n        ContextCompat.getColor(this, R.color.niefiger_surface)\n    )\n    val scheme = if (dark) CustomTabsIntent.COLOR_SCHEME_DARK\n        else CustomTabsIntent.COLOR_SCHEME_LIGHT\n    val params = CustomTabColorSchemeParams.Builder()\n        .setToolbarColor(surface)\n        .build()\n\n    CustomTabsIntent.Builder()\n        .setColorScheme(scheme)\n        .setDefaultColorSchemeParams(params)\n        .setColorSchemeParams(scheme, params)\n        .build().apply {\n            if (intent.resolveActivity(packageManager) != null) {\n                launchUrl(this@launchCustomTab, Uri.parse(link))\n            }\n        }\n}\n"),
        ),
    }
    original = expected
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            diagnose_reviewed_anchor(original, relative)
            raise SystemExit("Historical UI change anchor mismatch: " + relative)
        expected = expected.replace(old, new, 1)
    expected = apply_reviewed_dashboard_srs_changes(expected, relative)
    return apply_reviewed_additional_ui_changes(expected, relative)


def replay_dashboard_localization(expected, relative):
    """Replay reviewed commits in chronological order, validating each input exactly."""
    main = SOURCE
    test = SOURCE.replace("/main/", "/test/", 1)
    fragment = "ui/DashboardFragment.kt"
    live = "ui/dashboard/DashboardLiveTab.kt"
    proxies = "ui/dashboard/DashboardProxiesTab.kt"
    rules = "ui/dashboard/DashboardRulesTab.kt"
    chain = "ui/dashboard/DashboardChainStatistics.kt"
    policy = "ui/dashboard/DashboardRulePolicy.kt"
    tabs = "ui/dashboard/DashboardTabState.kt"
    fixture = "ui/dashboard/DashboardRulePolicyTest.kt"
    steps = (
        ("a92ae94708c4cc200a145d0c8d2321c3a8119a2e", {fragment, live, proxies, rules, chain}),
        ("c7ee307f97cf2280f16ea4df1649c6d54d707dcc", {fragment, live, chain}),
        ("975533e02a2700d9d08431966a10c386dd791f4d", {fragment, live, proxies, rules, policy, tabs}),
        ("2dd35936f50ff9feccce828ef5777088405e35b4", {fixture}),
        ("69891f720179e93c58d2f1bc080902e1f2e6869b", {live, proxies}),
    )
    for commit, paths in steps:
        if relative in paths:
            expected = replay_reviewed_commit(expected, (test if relative == fixture else main) + relative, commit)
    return expected


def apply_reviewed_dashboard_srs_changes(expected, relative):
    """Exact reviewed Dashboard and SRS changes, including the added rule fixture."""
    if relative in {"ui/dashboard/" + name + ".kt" for name in (
            "DashboardRulePolicyTest", "DashboardTabState", "DashboardLiveTab",
            "DashboardProxiesTab", "DashboardRulesTab", "DashboardRulePolicy", "DashboardChainStatistics")}:
        return replay_dashboard_localization(expected, relative)
    changes = {
        "ui/dashboard/DashboardRulePolicyTest.kt": (
            ("        assertEquals(DashboardRulePolicy.Kind.OTHER, DashboardRulePolicy.action(\"bypass()\").kind)\n    }\n}", "        assertEquals(DashboardRulePolicy.Kind.OTHER, DashboardRulePolicy.action(\"bypass()\").kind)\n    }\n\n    @Test fun translatingDisplayLabelsPreservesRuleTypesAndOutboundTags() {\n        val labels = mapOf(\"Final\" to \"Завершающее правило\", \"DNS Resolve\" to \"Разрешение DNS\")\n        val translate: (String) -> String = { labels[it] ?: it }\n        assertTrue(DashboardRulePolicy.isFinal(\"MATCH\"))\n        assertTrue(DashboardRulePolicy.isFinal(\"final\"))\n        assertFalse(DashboardRulePolicy.isFinal(\"default\"))\n        assertEquals(\"Завершающее правило\", DashboardRulePolicy.label(\"MATCH\", \"\", translate))\n        assertEquals(\"Разрешение DNS\", DashboardRulePolicy.action(\"resolve(remote)\", translate).label)\n        assertEquals(\"DNS Resolve\", DashboardRulePolicy.action(\"route(DNS Resolve)\", translate).label)\n    }\n}"),
        ),
        "ui/dashboard/DashboardTabState.kt": (
            ("    val connections = Search()\n    val rules = Search()\n    var routeFilter by mutableStateOf(\"All\")\n        private set\n    var selectedGroup by mutableStateOf<String?>(null)", "    val connections = Search()\n    val rules = Search()\n    companion object {\n        const val ALL_ROUTES = \"All\"\n    }\n\n    var routeFilter by mutableStateOf(ALL_ROUTES)\n        private set\n    var selectedGroup by mutableStateOf<String?>(null)"),
        ),
        "ui/dashboard/DashboardLiveTab.kt": (
            (") {\n    val detail get() = chains.asReversed().joinToString(\" → \").ifBlank { rule }\n    val searchText get() = listOf(title, address, source, network, process, detail, rule).joinToString(\" \")\n}\n", ") {\n    val detail get() = chains.asReversed().joinToString(\" → \").ifBlank { rule }\n    fun displayTitle(unknownDestination: String) = title.ifBlank { unknownDestination }\n    fun searchText(unknownDestination: String) =\n        listOf(displayTitle(unknownDestination), address, source, network, process, detail, rule).joinToString(\" \")\n}\n"),
            ("        val start = item.string(\"start\")\n        val id = item.string(\"id\").ifBlank { \"legacy:$i:$source:$address:$start\" }\n        entries.add(DashboardEntry(id, host.ifBlank { \"Unknown destination\" }, address, source,\n            metadata.string(\"network\"), metadata.string(\"processPath\"), start, chains, item.string(\"rule\"),\n            DashboardConnectionPolicy.route(chains, types), item.optLong(\"download\").coerceAtLeast(0),", "        val start = item.string(\"start\")\n        val id = item.string(\"id\").ifBlank { \"legacy:$i:$source:$address:$start\" }\n        entries.add(DashboardEntry(id, host, address, source,\n            metadata.string(\"network\"), metadata.string(\"processPath\"), start, chains, item.string(\"rule\"),\n            DashboardConnectionPolicy.route(chains, types), item.optLong(\"download\").coerceAtLeast(0),"),
            ("        if (selectedId != null && selected == null) selectedId = null\n    }\n    selected?.let { item ->\n        AlertDialog(onDismissRequest = { selectedId = null }, title = { Text(item.title) },\n            text = {\n                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 400.dp)", "        if (selectedId != null && selected == null) selectedId = null\n    }\n    val unknownDestination = stringResource(R.string.dashboard_unknown_destination)\n    selected?.let { item ->\n        AlertDialog(onDismissRequest = { selectedId = null }, title = { Text(item.displayTitle(unknownDestination)) },\n            text = {\n                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 400.dp)"),
            ("                Box {\n                    IconButton(onClick = { filterMenu = true }) {\n                        Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_filter_alt), contentDescription = stringResource(R.string.ui_filter_connections), tint = if (routeFilter == \"All\") colors.onSurface else colors.primary)\n                    }\n                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {\n                        listOf(\"All\", \"Proxy\", \"Direct\", \"Other\").forEach { option ->\n                            DropdownMenuItem(text = { val label = when (option) { \"All\" -> stringResource(R.string.ui_all); \"Proxy\" -> stringResource(R.string.ui_proxy); \"Direct\" -> stringResource(R.string.ui_direct); else -> stringResource(R.string.ui_other) }; Text(if (routeFilter == option) \"✓  $label\" else label) }, onClick = { tabs.changeRouteFilter(option); filterMenu = false })\n                        }\n                        DropdownMenuItem(text = { Text(stringResource(R.string.ui_search)) }, onClick = { tabs.connections.changeOpen(!searching); filterMenu = false })", "                Box {\n                    IconButton(onClick = { filterMenu = true }) {\n                        Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_filter_alt), contentDescription = stringResource(R.string.ui_filter_connections), tint = if (routeFilter == DashboardTabState.ALL_ROUTES) colors.onSurface else colors.primary)\n                    }\n                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {\n                        val options = listOf(\n                            DashboardTabState.ALL_ROUTES to R.string.ui_all,\n                            DashboardConnectionPolicy.Route.PROXY.label to R.string.ui_proxy,\n                            DashboardConnectionPolicy.Route.DIRECT.label to R.string.ui_direct,\n                            DashboardConnectionPolicy.Route.OTHER.label to R.string.ui_other,\n                        )\n                        options.forEach { (option, labelRes) ->\n                            DropdownMenuItem(\n                                text = {\n                                    val label = stringResource(labelRes)\n                                    Text(if (routeFilter == option) \"✓  $label\" else label)\n                                },\n                                onClick = { tabs.changeRouteFilter(option); filterMenu = false },\n                            )\n                        }\n                        DropdownMenuItem(text = { Text(stringResource(R.string.ui_search)) }, onClick = { tabs.connections.changeOpen(!searching); filterMenu = false })"),
            ("                    color = colors.onSurfaceVariant)\n            }\n            val filtered = remember(entries, routeFilter, query) {\n                entries.filter { item ->\n                    (routeFilter == \"All\" || item.route.label == routeFilter) && item.searchText.contains(query, ignoreCase = true)\n                }\n            }", "                    color = colors.onSurfaceVariant)\n            }\n            val filtered = remember(entries, routeFilter, query, unknownDestination) {\n                entries.filter { item ->\n                    (routeFilter == DashboardTabState.ALL_ROUTES || item.route.label == routeFilter) &&\n                        item.searchText(unknownDestination).contains(query, ignoreCase = true)\n                }\n            }"),
            ("                        }\n                        Column(Modifier.weight(1f)) {\n                            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1,\n                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)\n                            Text(item.address, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,", "                        }\n                        Column(Modifier.weight(1f)) {\n                            Text(item.displayTitle(unknownDestination), style = MaterialTheme.typography.titleSmall, maxLines = 1,\n                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)\n                            Text(item.address, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,"),
        ),
        "ui/dashboard/DashboardProxiesTab.kt": (
            ("package com.niefigger.hub.ui.dashboard\n\nimport com.niefigger.hub.R\n", "package com.niefigger.hub.ui.dashboard\n\nimport androidx.compose.ui.res.pluralStringResource\nimport com.niefigger.hub.R\n"),
            ("}\n\n@Composable\ninternal fun DashboardProxiesTab(", "}\n\ninternal data class DashboardDelayFailure(val group: String, val count: Int)\n\n@Composable\ninternal fun DashboardProxiesTab("),
            ("    onSelect: ((String, String) -> Unit)? = null,\n    onTest: ((String) -> Unit)? = null,\n    modifier: Modifier = Modifier\n) {\n    val selectedGroup = tabs.selectedGroup", "    onSelect: ((String, String) -> Unit)? = null,\n    onTest: ((String) -> Unit)? = null,\n    modifier: Modifier = Modifier,\n    delayFailure: DashboardDelayFailure? = null,\n) {\n    val selectedGroup = tabs.selectedGroup"),
            ("                }\n            }\n            if (group == null || group.nodes.isEmpty()) {\n                Text(stringResource(R.string.ui_no_servers_available), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)", "                }\n            }\n            delayFailure?.takeIf { it.group == group?.name }?.let { failure ->\n                Text(pluralStringResource(R.plurals.dashboard_delay_test_failed, failure.count, failure.count),\n                    color = colors.error)\n            }\n            if (group == null || group.nodes.isEmpty()) {\n                Text(stringResource(R.string.ui_no_servers_available), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)"),
            ("internal fun DashboardLiveProxies(connected: Boolean, expectedSession: Long, cache: DashboardSessionCache, tabs: DashboardTabState, service: () -> com.niefigger.hub.aidl.IHubService?) {\n    var groups by remember(connected) { mutableStateOf(emptyList<DashboardProxyGroup>()) }\n    var error by remember(connected) { mutableStateOf<String?>(null) }\n    var busy by remember(connected) { mutableStateOf(false) }\n    val scope = rememberCoroutineScope()", "internal fun DashboardLiveProxies(connected: Boolean, expectedSession: Long, cache: DashboardSessionCache, tabs: DashboardTabState, service: () -> com.niefigger.hub.aidl.IHubService?) {\n    var groups by remember(connected) { mutableStateOf(emptyList<DashboardProxyGroup>()) }\n    var error by remember(connected) { mutableStateOf<Int?>(null) }\n    var delayFailure by remember(connected, expectedSession) { mutableStateOf<DashboardDelayFailure?>(null) }\n    var busy by remember(connected) { mutableStateOf(false) }\n    val scope = rememberCoroutineScope()"),
            ("                outcomes = emptyMap()\n                groups = emptyList()\n                error = \"Local API unavailable; refresh failed\"\n                retryMs = (retryMs * 2).coerceAtMost(30000L)\n            }", "                outcomes = emptyMap()\n                groups = emptyList()\n                delayFailure = null\n                error = R.string.dashboard_proxy_refresh_failed\n                retryMs = (retryMs * 2).coerceAtMost(30000L)\n            }"),
            ("        if (busy || !connected) return\n        busy = true\n        scope.launch {\n            try { block(); if (refreshAfter) refresh(); error = null }\n            catch (e: kotlinx.coroutines.CancellationException) { throw e }\n            catch (e: Exception) { error = e.message?.takeIf { it.startsWith(\"Delay test failed for \") } ?: \"Proxy operation failed\" }\n            finally { busy = false }\n        }\n    }\n    Column(Modifier.fillMaxSize()) {\n    DashboardProxiesTab(connected, tabs, groups, modifier = Modifier.weight(1f),\n        onSelect = if (busy || displayedSessionId == 0L) null else { group, node ->\n            val sessionId = displayedSessionId", "        if (busy || !connected) return\n        busy = true\n        delayFailure = null\n        scope.launch {\n            try { block(); if (refreshAfter) refresh(); error = null }\n            catch (e: kotlinx.coroutines.CancellationException) { throw e }\n            catch (e: Exception) { error = R.string.dashboard_proxy_operation_failed }\n            finally { busy = false }\n        }\n    }\n    Column(Modifier.fillMaxSize()) {\n    DashboardProxiesTab(connected, tabs, groups, modifier = Modifier.weight(1f), delayFailure = delayFailure,\n        onSelect = if (busy || displayedSessionId == 0L) null else { group, node ->\n            val sessionId = displayedSessionId"),
            ("                groups = updated.groups\n                val failed = tags.count { it !in results }\n                if (failed > 0) error(\"Delay test failed for $failed server(s)\")\n            }\n        })\n    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())\n    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }\n    }\n}", "                groups = updated.groups\n                val failed = tags.count { it !in results }\n                if (failed > 0) delayFailure = DashboardDelayFailure(group, failed)\n            }\n        })\n    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())\n    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }\n    }\n}"),
        ),
        "ui/dashboard/DashboardRulesTab.kt": (
            ("package com.niefigger.hub.ui.dashboard\n\nimport com.niefigger.hub.R\n", "package com.niefigger.hub.ui.dashboard\n\nimport android.content.Context\nimport androidx.compose.ui.platform.LocalContext\nimport com.niefigger.hub.R\n"),
            ("@Composable\ninternal fun DashboardRulesTab(connected: Boolean, rules: List<DashboardRule> = emptyList(), status: String? = null, search: DashboardTabState.Search) {\n    val query = search.query\n    val searchOpen = search.open", "@Composable\ninternal fun DashboardRulesTab(connected: Boolean, rules: List<DashboardRule> = emptyList(), status: String? = null, search: DashboardTabState.Search) {\n    val context = LocalContext.current\n    val query = search.query\n    val searchOpen = search.open"),
            ("    detail?.let { rule ->\n        AlertDialog(onDismissRequest = { detail = null },\n            title = { Text(\"#${rule.order} · ${ruleLabel(rule)}\") },\n            text = {\n                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),", "    detail?.let { rule ->\n        AlertDialog(onDismissRequest = { detail = null },\n            title = { Text(\"#${rule.order} · ${ruleLabel(rule, context)}\") },\n            text = {\n                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),"),
            ("                    Text(stringResource(R.string.ui_type) + rule.type)\n                    Text(stringResource(R.string.ui_conditions) + rule.payload.ifBlank { stringResource(R.string.ui_no_conditions_reported) })\n                    Text(stringResource(R.string.ui_action) + ruleAction(rule.target))\n                    Text(stringResource(R.string.ui_core_action) + rule.target.ifBlank { \"—\" })\n                }\n            }, confirmButton = { TextButton(onClick = { detail = null }) { Text(stringResource(R.string.ui_close)) } })\n    }\n    val filtered = remember(rules, query) {\n        rules.filter { \"${it.order} ${ruleLabel(it)} ${it.type} ${it.payload} ${ruleAction(it.target)} ${it.target}\".contains(query, ignoreCase = true) }\n    }\n    Card(Modifier.fillMaxSize(), shape = RoundedCornerShape(12.dp),", "                    Text(stringResource(R.string.ui_type) + rule.type)\n                    Text(stringResource(R.string.ui_conditions) + rule.payload.ifBlank { stringResource(R.string.ui_no_conditions_reported) })\n                    Text(stringResource(R.string.ui_action) + ruleAction(rule.target, context))\n                    Text(stringResource(R.string.ui_core_action) + rule.target.ifBlank { \"—\" })\n                }\n            }, confirmButton = { TextButton(onClick = { detail = null }) { Text(stringResource(R.string.ui_close)) } })\n    }\n    val filtered = remember(rules, query, context) {\n        rules.filter { \"${it.order} ${ruleLabel(it, context)} ${DashboardRulePolicy.label(it.type, it.payload)} ${it.type} ${it.payload} ${ruleAction(it.target, context)} ${DashboardRulePolicy.action(it.target).label} ${it.target}\".contains(query, ignoreCase = true) }\n    }\n    Card(Modifier.fillMaxSize(), shape = RoundedCornerShape(12.dp),"),
            ("                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 4.dp),\n                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {\n                        RuleTypeIcon(ruleLabel(rule))\n                        Column(Modifier.weight(1f)) {\n                            Text((if (rule.order > 0) \"#${rule.order} · \" else \"\") + ruleLabel(rule), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)\n                            Text(rule.payload.ifBlank { if (ruleLabel(rule) == \"Final\") stringResource(R.string.ui_all_remaining_traffic) else \"—\" }, style = MaterialTheme.typography.bodySmall,\n                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)\n                        }", "                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 4.dp),\n                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {\n                        RuleTypeIcon(DashboardRulePolicy.label(rule.type, rule.payload))\n                        Column(Modifier.weight(1f)) {\n                            Text((if (rule.order > 0) \"#${rule.order} · \" else \"\") + ruleLabel(rule, context), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)\n                            Text(rule.payload.ifBlank { if (DashboardRulePolicy.isFinal(rule.type)) stringResource(R.string.ui_all_remaining_traffic) else \"—\" }, style = MaterialTheme.typography.bodySmall,\n                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)\n                        }"),
            ("                        }\n                        Surface(shape = RoundedCornerShape(20.dp), color = targetColor.copy(alpha = .15f)) {\n                            Text(ruleAction(rule.target), Modifier.padding(horizontal = 7.dp, vertical = 3.dp).widthIn(max = 100.dp), color = targetColor,\n                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)\n                        }", "                        }\n                        Surface(shape = RoundedCornerShape(20.dp), color = targetColor.copy(alpha = .15f)) {\n                            Text(ruleAction(rule.target, context), Modifier.padding(horizontal = 7.dp, vertical = 3.dp).widthIn(max = 100.dp), color = targetColor,\n                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)\n                        }"),
            ("}\n\nprivate fun ruleLabel(rule: DashboardRule): String = DashboardRulePolicy.label(rule.type, rule.payload)\n\nprivate fun ruleAction(target: String): String = DashboardRulePolicy.action(target).label\n", "}\n\nprivate fun ruleLabel(rule: DashboardRule, context: Context): String =\n    DashboardRulePolicy.label(rule.type, rule.payload, context::dashboardRuleLabel)\n\nprivate fun ruleAction(target: String, context: Context): String =\n    DashboardRulePolicy.action(target, context::dashboardRuleLabel).label\n\nprivate fun Context.dashboardRuleLabel(label: String): String {\n    val resource = when (label) {\n        \"Network\" -> R.string.network\n        \"Protocol\" -> R.string.protocol\n        \"Destination port\" -> R.string.dashboard_rule_destination_port\n        \"Destination port range\" -> R.string.dashboard_rule_destination_port_range\n        \"Source port\" -> R.string.dashboard_rule_source_port\n        \"Source port range\" -> R.string.dashboard_rule_source_port_range\n        \"Private destination IP\" -> R.string.dashboard_rule_private_destination_ip\n        \"Private source IP\" -> R.string.dashboard_rule_private_source_ip\n        \"Source IP CIDR\" -> R.string.dashboard_rule_source_ip_cidr\n        \"Destination IP CIDR\" -> R.string.dashboard_rule_destination_ip_cidr\n        \"IP version\" -> R.string.editor_ip_version\n        \"Rule set (SRS)\" -> R.string.dashboard_rule_rule_set_srs\n        \"Domain suffix\" -> R.string.dashboard_rule_domain_suffix\n        \"Domain keyword\" -> R.string.dashboard_rule_domain_keyword\n        \"Domain regex\" -> R.string.dashboard_rule_domain_regex\n        \"Domain\" -> R.string.generator_domain\n        \"Application\" -> R.string.dashboard_rule_application\n        \"Clash mode\" -> R.string.dashboard_rule_clash_mode\n        \"Network type\" -> R.string.dashboard_rule_network_type\n        \"Authenticated user\" -> R.string.dashboard_rule_authenticated_user\n        \"Inverted logical rule\" -> R.string.dashboard_rule_inverted_logical_rule\n        \"Logical rule\" -> R.string.dashboard_rule_logical_rule\n        \"Inverted rule\" -> R.string.dashboard_rule_inverted_rule\n        \"Unconditional rule\" -> R.string.dashboard_rule_unconditional_rule\n        \"Routing rule\" -> R.string.dashboard_rule_routing_rule\n        \"Final\" -> R.string.dashboard_rule_final\n        \"Bypass action\" -> R.string.dashboard_rule_bypass_action\n        \"Reject\" -> R.string.dashboard_rule_reject\n        \"DNS Hijack\" -> R.string.dashboard_rule_dns_hijack\n        \"DNS Resolve\" -> R.string.dashboard_rule_dns_resolve\n        \"Sniff\" -> R.string.dashboard_rule_sniff\n        \"Route options\" -> R.string.dashboard_rule_route_options\n        else -> return label\n    }\n    return getString(resource)\n}\n"),
        ),
        "ui/dashboard/DashboardRulePolicy.kt": (
            ("    )\n\n    fun label(type: String, payload: String): String {\n        val normalized = type.lowercase(Locale.ROOT).replace(\"-\", \"\").replace(\"_\", \"\")\n        val text = payload.trim()\n        if (normalized == \"logical\") return if (text.startsWith(\"!(\")) \"Inverted logical rule\" else \"Logical rule\"\n        if (normalized == \"default\") {\n            if (text.startsWith(\"!(\")) return \"Inverted rule\"\n            if (text.isBlank()) return \"Unconditional rule\"\n            // The API exposes a human-readable expression, not a structured rule.\n            // Do not split arbitrary regex/list values or reconstruct match semantics.\n            val field = text.substringBefore('=').substringBefore(':').trim().lowercase(Locale.ROOT)\n            return fields[field] ?: \"Routing rule\"\n        }\n        return when (normalized) {\n            \"match\", \"final\" -> \"Final\"\n            \"domain\" -> \"Domain\"", "    )\n\n    private fun normalizedType(type: String) = type.lowercase(Locale.ROOT).replace(\"-\", \"\").replace(\"_\", \"\")\n\n    fun isFinal(type: String): Boolean = normalizedType(type) in setOf(\"match\", \"final\")\n\n    fun label(type: String, payload: String, translate: (String) -> String = { it }): String {\n        val normalized = normalizedType(type)\n        val text = payload.trim()\n        if (normalized == \"logical\") return translate(if (text.startsWith(\"!(\")) \"Inverted logical rule\" else \"Logical rule\")\n        if (normalized == \"default\") {\n            if (text.startsWith(\"!(\")) return translate(\"Inverted rule\")\n            if (text.isBlank()) return translate(\"Unconditional rule\")\n            // The API exposes a human-readable expression, not a structured rule.\n            // Do not split arbitrary regex/list values or reconstruct match semantics.\n            val field = text.substringBefore('=').substringBefore(':').trim().lowercase(Locale.ROOT)\n            return translate(fields[field] ?: \"Routing rule\")\n        }\n        return translate(when (normalized) {\n            \"match\", \"final\" -> \"Final\"\n            \"domain\" -> \"Domain\""),
            ("            \"geosite\" -> \"Geosite\"\n            \"ruleset\" -> \"Rule set (SRS)\"\n            else -> type.ifBlank { \"Routing rule\" }\n        }\n    }\n\n    fun action(raw: String): Action {\n        val text = raw.trim()\n        val name = text.substringBefore('(').lowercase(Locale.ROOT)", "            \"geosite\" -> \"Geosite\"\n            \"ruleset\" -> \"Rule set (SRS)\"\n            else -> return type.ifBlank { translate(\"Routing rule\") }\n        })\n    }\n\n    fun action(raw: String, translate: (String) -> String = { it }): Action {\n        val text = raw.trim()\n        val name = text.substringBefore('(').lowercase(Locale.ROOT)"),
            ("        return when (name) {\n            \"route\" -> route(argument)\n            \"bypass\" -> if (text.contains('(')) Action(\"Bypass action\" + if (argument.isNotBlank()) \" → $argument\" else \"\", Kind.OTHER) else route(\"bypass\")\n            \"direct\", \"proxy\", \"block\" -> route(name)\n            \"reject\" -> Action(if (argument.isBlank()) \"Block\" else \"Reject ($argument)\", Kind.BLOCK)\n            \"hijack-dns\" -> Action(\"DNS Hijack\", Kind.DNS)\n            \"resolve\" -> Action(\"DNS Resolve\", Kind.DNS)\n            \"sniff\" -> Action(\"Sniff\", Kind.OTHER)\n            \"route-options\" -> Action(\"Route options\", Kind.OTHER)\n            else -> Action(text.ifBlank { \"—\" }, Kind.OTHER)\n        }", "        return when (name) {\n            \"route\" -> route(argument)\n            \"bypass\" -> if (text.contains('(')) Action(translate(\"Bypass action\") + if (argument.isNotBlank()) \" → $argument\" else \"\", Kind.OTHER) else route(\"bypass\")\n            \"direct\", \"proxy\", \"block\" -> route(name)\n            \"reject\" -> Action(if (argument.isBlank()) \"Block\" else translate(\"Reject\") + \" ($argument)\", Kind.BLOCK)\n            \"hijack-dns\" -> Action(translate(\"DNS Hijack\"), Kind.DNS)\n            \"resolve\" -> Action(translate(\"DNS Resolve\"), Kind.DNS)\n            \"sniff\" -> Action(translate(\"Sniff\"), Kind.OTHER)\n            \"route-options\" -> Action(translate(\"Route options\"), Kind.OTHER)\n            else -> Action(text.ifBlank { \"—\" }, Kind.OTHER)\n        }"),
        ),
        "ui/assets/OnlineSrsPicker.kt": (
            ("package com.niefigger.hub.ui.assets\n\nimport android.text.Editable\nimport android.text.TextWatcher", "package com.niefigger.hub.ui.assets\n\nimport com.niefigger.hub.R\nimport android.text.Editable\nimport android.text.TextWatcher"),
            ("            setSelection(if (DataStore.rulesProvider == 5) 1 else 0)\n        }\n        val search = EditText(activity).apply { hint = \"Search online SRS\"; setSingleLine(true) }\n        val list = ListView(activity)\n        container.addView(provider)\n        container.addView(search)\n        container.addView(list, LinearLayout.LayoutParams(-1, (300 * activity.resources.displayMetrics.density).toInt()))\n        val dialog = MaterialAlertDialogBuilder(activity).setTitle(\"Online SRS repository\")\n            .setView(container).setNegativeButton(android.R.string.cancel, null).create()\n        var catalog: List<Item>? = null", "            setSelection(if (DataStore.rulesProvider == 5) 1 else 0)\n        }\n        val search = EditText(activity).apply { hint = activity.getString(R.string.srs_search_online); setSingleLine(true) }\n        val list = ListView(activity)\n        container.addView(provider)\n        container.addView(search)\n        container.addView(list, LinearLayout.LayoutParams(-1, (300 * activity.resources.displayMetrics.density).toInt()))\n        val dialog = MaterialAlertDialogBuilder(activity).setTitle(activity.getString(R.string.srs_online_catalog))\n            .setView(container).setNegativeButton(android.R.string.cancel, null).create()\n        var catalog: List<Item>? = null"),
            ("            val query = search.text.toString().trim()\n            val visible = loaded.filter { it.name.contains(query, ignoreCase = true) }\n            if (visible.isEmpty()) { status(\"No matching SRS\"); return }\n            list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1,\n                visible.map { it.name.removeSuffix(\".srs\") + if (it.name in installed) \"  · Installed\" else \"\" })\n            list.setOnItemClickListener { _, _, position, _ ->\n                if (loadedProvider != provider.selectedItemPosition) return@setOnItemClickListener", "            val query = search.text.toString().trim()\n            val visible = loaded.filter { it.name.contains(query, ignoreCase = true) }\n            if (visible.isEmpty()) { status(activity.getString(R.string.srs_no_matches)); return }\n            list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1,\n                visible.map {\n                    val name = it.name.removeSuffix(\".srs\")\n                    if (it.name in installed) activity.getString(R.string.srs_installed_label, name) else name\n                })\n            list.setOnItemClickListener { _, _, position, _ ->\n                if (loadedProvider != provider.selectedItemPosition) return@setOnItemClickListener"),
            ("            catalog = null\n            loadedProvider = -1\n            status(\"Loading repository catalog…\")\n            request = activity.lifecycleScope.launch {\n                try {", "            catalog = null\n            loadedProvider = -1\n            status(activity.getString(R.string.srs_catalog_loading))\n            request = activity.lifecycleScope.launch {\n                try {"),
            ("                    if (id != requestId || !dialog.isShowing) return@launch\n                    requestedProvider = -1\n                    status(\"Catalog error: ${e.message} — tap to retry\")\n                    list.setOnItemClickListener { _, _, _, _ -> load() }\n                }", "                    if (id != requestId || !dialog.isShowing) return@launch\n                    requestedProvider = -1\n                    status(activity.getString(R.string.srs_catalog_failed, e.message ?: e.javaClass.simpleName))\n                    list.setOnItemClickListener { _, _, _, _ -> load() }\n                }"),
        ),
        "ui/RouteSettingsActivity.kt": (
            ("import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener\nimport com.niefigger.hub.util.logging.Logs\nimport com.niefigger.hub.util.android.app\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher", "import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener\nimport com.niefigger.hub.util.logging.Logs\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),
            ("            if (!packageName.isNullOrBlank()) {\n                packages = setOf(packageName)\n                name = app.getString(R.string.route_for, PackageCache.loadLabel(packageName))\n            }\n        }.init()", "            if (!packageName.isNullOrBlank()) {\n                packages = setOf(packageName)\n                name = getString(R.string.route_for, PackageCache.loadLabel(packageName))\n            }\n        }.init()"),
            ("                DataStore.dirty = true\n                refreshEditor()\n                Toast.makeText(this@RouteSettingsActivity, \"Installed and selected: $selector\", Toast.LENGTH_LONG).show()\n            } catch (e: kotlinx.coroutines.CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                if (!isFinishing && !isDestroyed) MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setTitle(\"SRS download failed\").setMessage(e.message ?: \"Unknown error\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            } finally {", "                DataStore.dirty = true\n                refreshEditor()\n                Toast.makeText(this@RouteSettingsActivity, getString(R.string.srs_installed_selected, selector), Toast.LENGTH_LONG).show()\n            } catch (e: kotlinx.coroutines.CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                if (!isFinishing && !isDestroyed) MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setTitle(getString(R.string.srs_download_failed)).setMessage(e.message ?: getString(R.string.ui_unknown_error))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            } finally {"),
            ("            if (files.isEmpty()) {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setTitle(\"No installed SRS files\")\n                    .setMessage(\"Download rule sets from Route → Assets first.\")\n                    .setPositiveButton(\"Open Assets\") { _, _ ->\n                        startActivity(Intent(this@RouteSettingsActivity, AssetsActivity::class.java))\n                    }.setNeutralButton(\"Online\") { _, _ -> showOnlineSrsPicker() }", "            if (files.isEmpty()) {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setTitle(getString(R.string.srs_installed_empty))\n                    .setMessage(getString(R.string.srs_install_first))\n                    .setPositiveButton(getString(R.string.srs_open_assets)) { _, _ ->\n                        startActivity(Intent(this@RouteSettingsActivity, AssetsActivity::class.java))\n                    }.setNeutralButton(\"Online\") { _, _ -> showOnlineSrsPicker() }"),
            ("                }\n                val search = EditText(this@RouteSettingsActivity).apply {\n                    hint = \"Search SRS\"\n                    setSingleLine(true)\n                }", "                }\n                val search = EditText(this@RouteSettingsActivity).apply {\n                    hint = getString(R.string.editor_search_srs)\n                    setSingleLine(true)\n                }"),
            ("                })\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setTitle(\"Installed SRS rule sets\")\n                    .setView(container)\n                    .setPositiveButton(android.R.string.ok) { _, _ ->", "                })\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setTitle(getString(R.string.srs_installed_rule_sets))\n                    .setView(container)\n                    .setPositiveButton(android.R.string.ok) { _, _ ->"),
            ("        runOnDefaultDispatcher {\n            try {\n                val profile = requireNotNull(editorProfileId) { \"Reopen the rule editor\" }\n                val original = requireNotNull(originalRule) { \"Reopen the rule editor\" }\n                check(id == original.id) { \"Rule editor changed\" }\n                ProfileManager.deleteRule(id, profile, original)", "        runOnDefaultDispatcher {\n            try {\n                val profile = requireNotNull(editorProfileId) { getString(R.string.routing_profile_reopen_rules) }\n                val original = requireNotNull(originalRule) { getString(R.string.routing_profile_reopen_rules) }\n                check(id == original.id) { \"Rule editor changed\" }\n                ProfileManager.deleteRule(id, profile, original)"),
            ("                onMainDispatcher {\n                    if (!isFinishing) MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                        .setMessage(e.message ?: \"Unable to delete rule\")\n                        .setPositiveButton(android.R.string.ok, null).show()\n                }", "                onMainDispatcher {\n                    if (!isFinishing) MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                        .setMessage(e.message ?: getString(R.string.routing_delete_failed))\n                        .setPositiveButton(android.R.string.ok, null).show()\n                }"),
            ("            onMainDispatcher {\n                if (!isFinishing && !isDestroyed) Toast.makeText(this@RouteSettingsActivity,\n                    \"SRS download in progress\", Toast.LENGTH_SHORT).show()\n            }\n            return", "            onMainDispatcher {\n                if (!isFinishing && !isDestroyed) Toast.makeText(this@RouteSettingsActivity,\n                    getString(R.string.srs_download_running), Toast.LENGTH_SHORT).show()\n            }\n            return"),
            ("            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(\"ICMP rules currently support only Bypass or Block. Choose one of these actions.\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(getString(R.string.routing_icmp_actions))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(\"Invalid routing DNS target\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(getString(R.string.routing_dns_target_invalid))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(\"Choose Automatic DNS for traffic-only or custom conditions, or use a domain/application-only rule. Advanced DNS matching is available in DNS Rules.\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(getString(R.string.routing_dns_automatic_conditions))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(validation.exceptionOrNull()?.message ?: \"Invalid logical rule\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(when (val detail = validation.exceptionOrNull()?.message) {\n                        \"Logical rule requires at least one condition\" -> getString(R.string.routing_logical_condition_required)\n                        \"Invalid logical match mode\", null -> getString(R.string.routing_invalid_logical_rule)\n                        else -> detail\n                    })\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(localTags.exceptionOrNull()?.message ?: \"Invalid custom routing rule\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(localTags.exceptionOrNull()?.message ?: getString(R.string.routing_invalid_custom_rule))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("                onMainDispatcher {\n                    MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                        .setTitle(\"Missing SRS rule sets\")\n                        .setMessage(\"These rule sets are not installed:\\n\\n\" +\n                            missing.joinToString(\"\\n\") +\n                            \"\\n\\nInstall them in Assets or save the rule anyway.\")\n                        .setPositiveButton(\"Open Assets\") { _, _ ->\n                            startActivity(Intent(this@RouteSettingsActivity, AssetsActivity::class.java))\n                        }\n                        .setNeutralButton(\"Save anyway\") { _, _ ->\n                            runOnDefaultDispatcher { saveAndExit(skipSrsWarning = true) }\n                        }", "                onMainDispatcher {\n                    MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                        .setTitle(getString(R.string.srs_missing_rule_sets))\n                        .setMessage(getString(R.string.srs_missing_not_installed) + \"\\n\\n\" +\n                            missing.joinToString(\"\\n\") +\n                            \"\\n\\n\" + getString(R.string.routing_srs_install_or_save))\n                        .setPositiveButton(getString(R.string.srs_open_assets)) { _, _ ->\n                            startActivity(Intent(this@RouteSettingsActivity, AssetsActivity::class.java))\n                        }\n                        .setNeutralButton(getString(R.string.routing_save_anyway)) { _, _ ->\n                            runOnDefaultDispatcher { saveAndExit(skipSrsWarning = true) }\n                        }"),
            ("\n        try {\n            val profile = requireNotNull(editorProfileId) { \"Reopen the rule editor\" }\n            val editingId = DataStore.editingId\n            if (editingId == 0L) {", "\n        try {\n            val profile = requireNotNull(editorProfileId) { getString(R.string.routing_profile_reopen_rules) }\n            val editingId = DataStore.editingId\n            if (editingId == 0L) {"),
            ("                if (intent.hasExtra(EXTRA_PACKAGE_NAME)) setResult(RESULT_OK, Intent())\n            } else {\n                val original = requireNotNull(originalRule) { \"Reopen the rule editor\" }\n                check(original.id == editingId) { \"Rule editor changed. Reopen rules.\" }\n                ProfileManager.updateRule(original.copy().apply { serialize() }, profile, original)", "                if (intent.hasExtra(EXTRA_PACKAGE_NAME)) setResult(RESULT_OK, Intent())\n            } else {\n                val original = requireNotNull(originalRule) { getString(R.string.routing_profile_reopen_rules) }\n                check(original.id == editingId) { \"Rule editor changed. Reopen rules.\" }\n                ProfileManager.updateRule(original.copy().apply { serialize() }, profile, original)"),
            ("            onMainDispatcher {\n                if (!isFinishing) MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(e.message ?: \"Unable to save rule\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            onMainDispatcher {\n                if (!isFinishing) MaterialAlertDialogBuilder(this@RouteSettingsActivity)\n                    .setMessage(e.message ?: getString(R.string.routing_save_failed))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("                Toast.makeText(\n                    NieFiggerHub.application,\n                    \"Error on createPreferences, please try again.\",\n                    Toast.LENGTH_SHORT\n                ).show()", "                Toast.makeText(\n                    NieFiggerHub.application,\n                    R.string.profile_preferences_load_failed,\n                    Toast.LENGTH_SHORT\n                ).show()"),
            ("\n}", "\n}\n"),
        ),
    }
    original = expected
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            diagnose_reviewed_anchor(original, relative)
            raise SystemExit("Historical Dashboard/SRS anchor mismatch: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def apply_reviewed_additional_ui_changes(expected, relative):
    """Exact source changes reviewed in the second technical debt pass."""
    changes = {
        "ui/compose/GroupEditor.kt": (
            ("if (link.contains(\"\\n\")) \"Unexpected new line\"", "if (link.contains(\"\\n\")) stringResource(R.string.profile_unexpected_new_line)"),
            ("}.getOrElse { it.localizedMessage ?: \"Invalid URL\" }", "}.getOrElse { stringResource(R.string.profile_invalid_url) }"),
        ),
        "ui/profile/ProfileSettingsActivity.kt": (
            ("Toast.makeText(this, \"Editor session lost. Reopen the profile.\", Toast.LENGTH_LONG).show()", "Toast.makeText(this, getString(R.string.profile_editor_session_lost), Toast.LENGTH_LONG).show()"),
            (".setMessage(e.message ?: \"Unable to delete\")", ".setMessage(e.message ?: getString(R.string.profile_delete_failed))"),
            ("\"Error on createPreferences, please try again.\",", "getString(R.string.profile_preferences_load_failed),"),
        ),
        "ui/DashboardFragment.kt": (
            ("package com.niefigger.hub.ui\n\nimport com.niefigger.hub.service.traffic.DashboardTrafficHistory\nimport com.niefigger.hub.service.traffic.DashboardTrafficSample", "package com.niefigger.hub.ui\n\nimport com.niefigger.hub.Key\nimport com.niefigger.hub.ui.compose.serviceModeTitle\nimport com.niefigger.hub.service.traffic.DashboardTrafficHistory\nimport com.niefigger.hub.service.traffic.DashboardTrafficSample"),
            ("                                                style = MaterialTheme.typography.titleMedium\n                                            )\n                                            Text(ui.mode + \" · NF Core\", style = MaterialTheme.typography.bodySmall)\n                                        }\n                                    }", "                                                style = MaterialTheme.typography.titleMedium\n                                            )\n                                            Text(serviceModeTitle(ui.mode) + \" · NF Core\", style = MaterialTheme.typography.bodySmall)\n                                        }\n                                    }"),
            ("private fun DashboardMemory(visible: Boolean, connected: Boolean, mode: String, tabs: DashboardTabState, sessionId: Long,\n    service: () -> com.niefigger.hub.aidl.IHubService?) {\n    val rootMode = mode.contains(\"root\", ignoreCase = true) || mode.contains(\"tproxy\", ignoreCase = true)\n    var sample by remember(connected, mode, sessionId) { mutableStateOf<DashboardMemorySample?>(null) }\n    val rootSampler = remember(mode, sessionId) { com.niefigger.hub.bg.root.RootMemorySampler() }", "private fun DashboardMemory(visible: Boolean, connected: Boolean, mode: String, tabs: DashboardTabState, sessionId: Long,\n    service: () -> com.niefigger.hub.aidl.IHubService?) {\n    val rootMode = mode in setOf(Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)\n    var sample by remember(connected, mode, sessionId) { mutableStateOf<DashboardMemorySample?>(null) }\n    val rootSampler = remember(mode, sessionId) { com.niefigger.hub.bg.root.RootMemorySampler() }"),
        ),
        "ui/profile/StandardV2RaySettingsActivity.kt": (
            ("        val category = PreferenceCategory(requireContext()).apply {\n            key = \"xhttpStructured\"\n            title = \"XHTTP advanced settings\"\n        }\n        preferenceScreen.addPreference(category)\n        val fields = linkedMapOf(\n            \"headers\" to \"Headers (JSON)\",\n            \"x_padding_bytes\" to \"Padding bytes\",\n            \"no_grpc_header\" to \"Disable gRPC header\",\n            \"no_sse_header\" to \"Disable SSE header\",\n            \"sc_max_each_post_bytes\" to \"Max POST bytes\",\n            \"sc_min_posts_interval_ms\" to \"Min POST interval (ms)\",\n            \"sc_max_buffered_posts\" to \"Max buffered POSTs\",\n            \"sc_stream_up_server_secs\" to \"Stream up server seconds\",\n            \"x_padding_obfs_mode\" to \"Padding obfuscation\",\n            \"x_padding_key\" to \"Padding key\",\n            \"x_padding_header\" to \"Padding header\",\n            \"x_padding_placement\" to \"Padding placement\",\n            \"x_padding_method\" to \"Padding method\",\n            \"uplink_http_method\" to \"Uplink HTTP method\",\n            \"session_placement\" to \"Session placement\",\n            \"session_key\" to \"Session key\",\n            \"session_id_table\" to \"Session ID table\",\n            \"session_id_length\" to \"Session ID length\",\n            \"seq_placement\" to \"Sequence placement\",\n            \"seq_key\" to \"Sequence key\",\n            \"uplink_data_placement\" to \"Uplink data placement\",\n            \"uplink_data_key\" to \"Uplink data key\",\n            \"uplink_chunk_size\" to \"Uplink chunk size\",\n            \"server_max_header_bytes\" to \"Max header bytes\",\n            \"domain_strategy\" to \"Domain strategy\",\n            \"congestion_controller\" to \"Congestion controller\",\n            \"cwnd\" to \"CWND\",\n            \"trusted_x_forwarded_for\" to \"Trusted X-Forwarded-For\",\n            \"xmux\" to \"XMUX (JSON)\",\n            \"download\" to \"Download settings (JSON)\"\n        )\n        val booleans = setOf(\"no_grpc_header\", \"no_sse_header\", \"x_padding_obfs_mode\")", "        val category = PreferenceCategory(requireContext()).apply {\n            key = \"xhttpStructured\"\n            title = getString(R.string.xhttp_advanced_settings)\n        }\n        preferenceScreen.addPreference(category)\n        val fields = linkedMapOf(\n            \"headers\" to getString(R.string.xhttp_field_headers),\n            \"x_padding_bytes\" to getString(R.string.xhttp_field_x_padding_bytes),\n            \"no_grpc_header\" to getString(R.string.xhttp_field_no_grpc_header),\n            \"no_sse_header\" to getString(R.string.xhttp_field_no_sse_header),\n            \"sc_max_each_post_bytes\" to getString(R.string.xhttp_field_sc_max_each_post_bytes),\n            \"sc_min_posts_interval_ms\" to getString(R.string.xhttp_field_sc_min_posts_interval_ms),\n            \"sc_max_buffered_posts\" to getString(R.string.xhttp_field_sc_max_buffered_posts),\n            \"sc_stream_up_server_secs\" to getString(R.string.xhttp_field_sc_stream_up_server_secs),\n            \"x_padding_obfs_mode\" to getString(R.string.xhttp_field_x_padding_obfs_mode),\n            \"x_padding_key\" to getString(R.string.xhttp_field_x_padding_key),\n            \"x_padding_header\" to getString(R.string.xhttp_field_x_padding_header),\n            \"x_padding_placement\" to getString(R.string.xhttp_field_x_padding_placement),\n            \"x_padding_method\" to getString(R.string.xhttp_field_x_padding_method),\n            \"uplink_http_method\" to getString(R.string.xhttp_field_uplink_http_method),\n            \"session_placement\" to getString(R.string.xhttp_field_session_placement),\n            \"session_key\" to getString(R.string.xhttp_field_session_key),\n            \"session_id_table\" to getString(R.string.xhttp_field_session_id_table),\n            \"session_id_length\" to getString(R.string.xhttp_field_session_id_length),\n            \"seq_placement\" to getString(R.string.xhttp_field_seq_placement),\n            \"seq_key\" to getString(R.string.xhttp_field_seq_key),\n            \"uplink_data_placement\" to getString(R.string.xhttp_field_uplink_data_placement),\n            \"uplink_data_key\" to getString(R.string.xhttp_field_uplink_data_key),\n            \"uplink_chunk_size\" to getString(R.string.xhttp_field_uplink_chunk_size),\n            \"server_max_header_bytes\" to getString(R.string.xhttp_field_server_max_header_bytes),\n            \"domain_strategy\" to getString(R.string.xhttp_field_domain_strategy),\n            \"congestion_controller\" to getString(R.string.xhttp_field_congestion_controller),\n            \"cwnd\" to getString(R.string.xhttp_field_cwnd),\n            \"trusted_x_forwarded_for\" to getString(R.string.xhttp_field_trusted_x_forwarded_for),\n            \"xmux\" to getString(R.string.xhttp_field_xmux),\n            \"download\" to getString(R.string.xhttp_field_download)\n        )\n        val booleans = setOf(\"no_grpc_header\", \"no_sse_header\", \"x_padding_obfs_mode\")"),
            ("                true\n            } catch (e: Exception) {\n                android.widget.Toast.makeText(requireContext(), \"Invalid XHTTP value\", android.widget.Toast.LENGTH_SHORT).show()\n                false\n            }", "                true\n            } catch (e: Exception) {\n                android.widget.Toast.makeText(requireContext(), R.string.xhttp_invalid_value, android.widget.Toast.LENGTH_SHORT).show()\n                false\n            }"),
            ("        }.getOrNull()\n        val xmuxFields = linkedMapOf(\n            \"xmux.max_concurrency\" to \"XMUX Max concurrency\",\n            \"xmux.max_connections\" to \"XMUX Max connections\",\n            \"xmux.c_max_reuse_times\" to \"XMUX Connection reuse times\",\n            \"xmux.h_max_request_times\" to \"XMUX HTTP request times\",\n            \"xmux.h_max_reusable_secs\" to \"XMUX Reusable seconds\",\n            \"xmux.h_keep_alive_period\" to \"XMUX Keep alive period\"\n        )\n        val downloadFields = linkedMapOf(\n            \"download.server\" to \"Download server address\",\n            \"download.server_port\" to \"Download server port\",\n            \"download.host\" to \"Download host\",\n            \"download.path\" to \"Download path\",\n            \"download.x_padding_bytes\" to \"Download padding bytes\",\n            \"download.headers\" to \"Download headers (JSON)\",\n            \"download.detour\" to \"Download detour\",\n            \"download.tls.enabled\" to \"Download TLS\",\n            \"download.tls.server_name\" to \"Download SNI\",\n            \"download.tls.insecure\" to \"Download allow insecure\",\n            \"download.tls.alpn\" to \"Download ALPN (JSON array)\",\n            \"download.tls.utls.enabled\" to \"Download uTLS\",\n            \"download.tls.utls.fingerprint\" to \"Download fingerprint\",\n            \"download.tls.reality.enabled\" to \"Download Reality\",\n            \"download.tls.reality.public_key\" to \"Download Reality public key\",\n            \"download.tls.reality.short_id\" to \"Download Reality short ID\"\n        )\n        val downloadSwitches = setOf(\"download.tls.enabled\", \"download.tls.insecure\", \"download.tls.utls.enabled\", \"download.tls.reality.enabled\")\n        category.addPreference(androidx.preference.SwitchPreferenceCompat(requireContext()).apply {\n            key = \"xhttp_download_enabled\"\n            title = \"Separate download connection\"\n            isPersistent = false\n            isChecked = read(\"download\") != null", "        }.getOrNull()\n        val xmuxFields = linkedMapOf(\n            \"xmux.max_concurrency\" to getString(R.string.xhttp_field_xmux_max_concurrency),\n            \"xmux.max_connections\" to getString(R.string.xhttp_field_xmux_max_connections),\n            \"xmux.c_max_reuse_times\" to getString(R.string.xhttp_field_xmux_c_max_reuse_times),\n            \"xmux.h_max_request_times\" to getString(R.string.xhttp_field_xmux_h_max_request_times),\n            \"xmux.h_max_reusable_secs\" to getString(R.string.xhttp_field_xmux_h_max_reusable_secs),\n            \"xmux.h_keep_alive_period\" to getString(R.string.xhttp_field_xmux_h_keep_alive_period)\n        )\n        val downloadFields = linkedMapOf(\n            \"download.server\" to getString(R.string.xhttp_field_download_server),\n            \"download.server_port\" to getString(R.string.xhttp_field_download_server_port),\n            \"download.host\" to getString(R.string.xhttp_field_download_host),\n            \"download.path\" to getString(R.string.xhttp_field_download_path),\n            \"download.x_padding_bytes\" to getString(R.string.xhttp_field_download_x_padding_bytes),\n            \"download.headers\" to getString(R.string.xhttp_field_download_headers),\n            \"download.detour\" to getString(R.string.xhttp_field_download_detour),\n            \"download.tls.enabled\" to getString(R.string.xhttp_field_download_tls_enabled),\n            \"download.tls.server_name\" to getString(R.string.xhttp_field_download_tls_server_name),\n            \"download.tls.insecure\" to getString(R.string.xhttp_field_download_tls_insecure),\n            \"download.tls.alpn\" to getString(R.string.xhttp_field_download_tls_alpn),\n            \"download.tls.utls.enabled\" to getString(R.string.xhttp_field_download_tls_utls_enabled),\n            \"download.tls.utls.fingerprint\" to getString(R.string.xhttp_field_download_tls_utls_fingerprint),\n            \"download.tls.reality.enabled\" to getString(R.string.xhttp_field_download_tls_reality_enabled),\n            \"download.tls.reality.public_key\" to getString(R.string.xhttp_field_download_tls_reality_public_key),\n            \"download.tls.reality.short_id\" to getString(R.string.xhttp_field_download_tls_reality_short_id)\n        )\n        val downloadSwitches = setOf(\"download.tls.enabled\", \"download.tls.insecure\", \"download.tls.utls.enabled\", \"download.tls.reality.enabled\")\n        category.addPreference(androidx.preference.SwitchPreferenceCompat(requireContext()).apply {\n            key = \"xhttp_download_enabled\"\n            title = getString(R.string.xhttp_separate_download)\n            isPersistent = false\n            isChecked = read(\"download\") != null"),
            ("                    })\n                } catch (e: Exception) {\n                    android.widget.Toast.makeText(requireContext(), \"Invalid XHTTP value\", android.widget.Toast.LENGTH_SHORT).show()\n                    false\n                }", "                    })\n                } catch (e: Exception) {\n                    android.widget.Toast.makeText(requireContext(), R.string.xhttp_invalid_value, android.widget.Toast.LENGTH_SHORT).show()\n                    false\n                }"),
        ),
        "ui/profile/WireGuardSettingsActivity.kt": (
            ("                    onImport = {\n                        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WireGuardSettingsActivity)\n                            .setMessage(\"Replace current connection settings?\")\n                            .setPositiveButton(\"Import\") { _, _ -> launchImport() }\n                            .setNegativeButton(android.R.string.cancel, null).show()\n                    },\n                    onExport = {\n                        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WireGuardSettingsActivity)\n                            .setMessage(\"The exported file contains private keys. Keep it secure.\")\n                            .setPositiveButton(\"Export\") { _, _ -> launchExport() }\n                            .setNegativeButton(android.R.string.cancel, null).show()\n                    },", "                    onImport = {\n                        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WireGuardSettingsActivity)\n                            .setMessage(R.string.wg_replace_settings)\n                            .setPositiveButton(R.string.backup_import) { _, _ -> launchImport() }\n                            .setNegativeButton(android.R.string.cancel, null).show()\n                    },\n                    onExport = {\n                        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WireGuardSettingsActivity)\n                            .setMessage(R.string.wg_private_export_warning)\n                            .setPositiveButton(R.string.action_export) { _, _ -> launchExport() }\n                            .setNegativeButton(android.R.string.cancel, null).show()\n                    },"),
            ("            importConf.launch(arrayOf(\"*/*\"))\n        } catch (e: Exception) {\n            wireGuardFileState.consume(request)\n            fileError(\"import\", e)\n        }\n    }\n", "            importConf.launch(arrayOf(\"*/*\"))\n        } catch (e: Exception) {\n            wireGuardFileState.consume(request)\n            fileError(R.string.wg_import_failed, e)\n        }\n    }\n"),
            ("            }\n        } catch (e: Exception) {\n            fileError(\"export\", e)\n        }\n    }\n\n    private fun fileError(operation: String, e: Exception) {\n        android.widget.Toast.makeText(this, \"WireGuard \" + operation + \" failed: \" + e.message, android.widget.Toast.LENGTH_LONG).show()\n    }\n\n    private fun showPendingImport() {\n        if (!canEditDraft() || importDialog?.isShowing == true || supportFragmentManager.isStateSaved) return", "            }\n        } catch (e: Exception) {\n            fileError(R.string.wg_export_failed, e)\n        }\n    }\n\n    private fun fileError(@androidx.annotation.StringRes operation: Int, e: Exception) {\n        // Parser and document-provider exceptions can contain configuration data.\n        val detail = when (e) {\n            is java.io.IOException, is SecurityException ->\n                if (operation == R.string.wg_import_failed) R.string.file_read_failed else R.string.file_write_failed\n            else -> when (e.message) {\n                \"At least one peer is required\" -> R.string.wg_peer_required\n                \"Conflicting WireGuard Reserved values\" -> R.string.wg_reserved_conflict\n                \"Required WireGuard fields are missing\" -> R.string.wg_required_fields_missing\n                else -> R.string.wg_invalid_config\n            }\n        }\n        android.widget.Toast.makeText(this, getString(operation, getString(detail)), android.widget.Toast.LENGTH_LONG).show()\n    }\n\n    private fun warningMessage(warning: String): String = when {\n        warning == \"DNS from file was not applied; global DNS is unchanged.\" -> getString(R.string.wg_dns_ignored)\n        warning == \"Reserved ignored: it is not an AmneziaWG parameter.\" -> getString(R.string.wg_reserved_ignored)\n        else -> {\n            val option = warning.removePrefix(\"Ignored unsupported option: \")\n            if (option != warning && option.matches(Regex(\"[a-z0-9_-]{1,48}\"))) {\n                getString(R.string.wg_option_ignored, option)\n            } else getString(R.string.wg_unknown_option_ignored)\n        }\n    }\n\n    private fun showPendingImport() {\n        if (!canEditDraft() || importDialog?.isShowing == true || supportFragmentManager.isStateSaved) return"),
            ("        val protocol = if (bean.isAmnezia) \"AmneziaWG\" else \"WireGuard\"\n        importDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)\n            .setTitle(\"Detected protocol: \" + protocol)\n            .setMessage((listOf(\"Replace current connection settings?\") + request.warnings).joinToString(\"\\n\\n\"))\n            .setPositiveButton(\"Import\") { _, _ ->\n                if (canEditDraft() && wireGuardFileState.consume(request)) {\n                    try {", "        val protocol = if (bean.isAmnezia) \"AmneziaWG\" else \"WireGuard\"\n        importDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)\n            .setTitle(getString(R.string.wg_detected_protocol, protocol))\n            .setMessage((listOf(getString(R.string.wg_replace_settings)) + request.warnings.map(::warningMessage)).joinToString(\"\\n\\n\"))\n            .setPositiveButton(R.string.backup_import) { _, _ ->\n                if (canEditDraft() && wireGuardFileState.consume(request)) {\n                    try {"),
            ("                        DataStore.dirty = true\n                    } catch (e: Exception) {\n                        fileError(\"import\", e)\n                    }\n                }", "                        DataStore.dirty = true\n                    } catch (e: Exception) {\n                        fileError(R.string.wg_import_failed, e)\n                    }\n                }"),
            ("        }\n        try {\n            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error(\"Cannot read file\")\n            val result = com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(text)\n            val bean = result.bean", "        }\n        try {\n            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: throw java.io.IOException(\"Cannot read file\")\n            val result = com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(text)\n            val bean = result.bean"),
            ("            showPendingImport()\n        } catch (e: Exception) {\n            wireGuardFileState.consume(request)\n            fileError(\"import\", e)\n        }\n    }\n    private val exportConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument(\"text/plain\")) { uri ->", "            showPendingImport()\n        } catch (e: Exception) {\n            wireGuardFileState.consume(request)\n            fileError(R.string.wg_import_failed, e)\n        }\n    }\n    private val exportConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument(\"text/plain\")) { uri ->"),
            ("        if (!wireGuardFileState.consume(request) || uri == null || !canEditDraft()) return@registerForActivityResult\n        try {\n            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(request.text) } ?: error(\"Cannot write file\")\n        } catch (e: Exception) {\n            fileError(\"export\", e)\n        }\n    }", "        if (!wireGuardFileState.consume(request) || uri == null || !canEditDraft()) return@registerForActivityResult\n        try {\n            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(request.text) } ?: throw java.io.IOException(\"Cannot write file\")\n        } catch (e: Exception) {\n            fileError(R.string.wg_export_failed, e)\n        }\n    }"),
        ),
        "ui/AssetsActivity.kt": (
            ("                            Box {\n                                IconButton(onClick = { expanded = true }) {\n                                    Icon(painterResource(R.drawable.ic_baseline_more_vert_24), \"More options\")\n                                }\n                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {", "                            Box {\n                                IconButton(onClick = { expanded = true }) {\n                                    Icon(painterResource(R.drawable.ic_baseline_more_vert_24), getString(R.string.ui_more_options))\n                                }\n                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {"),
            ("                                    DropdownMenuItem(text = { Text(getString(R.string.srs_install_runet_pack)) },\n                                        onClick = { expanded = false; installMissingRunetSets() })\n                                    DropdownMenuItem(text = { Text(\"Detect missing sources\") },\n                                        onClick = { expanded = false; detectSources() })\n                                    DropdownMenuItem(text = { Text(\"Assign missing sources\") },\n                                        onClick = { expanded = false; chooseBulkSource() })\n                                    DropdownMenuItem(text = { Text(getString(R.string.route_rules_custom)) },", "                                    DropdownMenuItem(text = { Text(getString(R.string.srs_install_runet_pack)) },\n                                        onClick = { expanded = false; installMissingRunetSets() })\n                                    DropdownMenuItem(text = { Text(getString(R.string.srs_detect_sources)) },\n                                        onClick = { expanded = false; detectSources() })\n                                    DropdownMenuItem(text = { Text(getString(R.string.srs_assign_sources)) },\n                                        onClick = { expanded = false; chooseBulkSource() })\n                                    DropdownMenuItem(text = { Text(getString(R.string.route_rules_custom)) },"),
            ("            if (isFinishing || isDestroyed || operations.busy) return@launch\n            MaterialAlertDialogBuilder(this@AssetsActivity)\n                .setTitle(\"Delete SRS database?\")\n                .setMessage(\"Delete ${file.name}? Rules referencing it may stop working.\")\n                .setPositiveButton(android.R.string.ok) { _, _ ->\n                    runSourceOperation {", "            if (isFinishing || isDestroyed || operations.busy) return@launch\n            MaterialAlertDialogBuilder(this@AssetsActivity)\n                .setTitle(getString(R.string.srs_delete_title))\n                .setMessage(getString(R.string.srs_delete_message, file.name))\n                .setPositiveButton(android.R.string.ok) { _, _ ->\n                    runSourceOperation {"),
            ("                            BackupAssets.delete(file.name)\n                        }\n                        \"SRS deleted. Reconnect an active VPN/ROOT session to apply changes.\"\n                    }\n                }", "                            BackupAssets.delete(file.name)\n                        }\n                        getString(R.string.srs_deleted)\n                    }\n                }"),
            ("        if (uri != null) {\n            if (operations.busy || isFinishing || isDestroyed) {\n                if (!isFinishing && !isDestroyed) snackbar(\"Another SRS operation is running. Try importing again.\").show()\n                return@registerForActivityResult\n            }", "        if (uri != null) {\n            if (operations.busy || isFinishing || isDestroyed) {\n                if (!isFinishing && !isDestroyed) snackbar(getString(R.string.srs_busy_import)).show()\n                return@registerForActivityResult\n            }"),
            ("                    }\n                } finally { temp.delete() }\n                \"SRS import completed. Reconnect an active VPN/ROOT session if changed.\"\n            }\n        }", "                    }\n                } finally { temp.delete() }\n                getString(R.string.srs_imported)\n            }\n        }"),
            ("                    runSourceOperation {\n                        val changed = SrsDownloads.installCatalog(item.name, item.downloadUrl, item.provider)\n                        if (changed) \"Installed: ${item.name}\" + reconnectHint(1)\n                        else \"SRS unchanged: ${item.name}\"\n                    }\n                }", "                    runSourceOperation {\n                        val changed = SrsDownloads.installCatalog(item.name, item.downloadUrl, item.provider)\n                        if (changed) getString(R.string.srs_installed, item.name) + reconnectHint(1)\n                        else getString(R.string.srs_named_unchanged, item.name)\n                    }\n                }"),
            ("        )\n        if (sources.all { it.second.isBlank() }) {\n            alert(\"Enter at least one GeoIP or GeoSite SRS URL first.\").tryToShow()\n            return\n        }", "        )\n        if (sources.all { it.second.isBlank() }) {\n            alert(getString(R.string.srs_enter_url)).tryToShow()\n            return\n        }"),
            ("                }\n                adapter.reloadAssets()\n                snackbar(\"Updated: $updated, unchanged: $unchanged\" + reconnectHint(updated)).show()\n            } catch (e: Exception) {\n                if (e is CancellationException) throw e", "                }\n                adapter.reloadAssets()\n                snackbar(getString(R.string.srs_update_summary, updated, unchanged) + reconnectHint(updated)).show()\n            } catch (e: Exception) {\n                if (e is CancellationException) throw e"),
            ("                val choices = mutableListOf<Pair<String, String?>>()\n                SrsSourcePolicy.candidates(file.name).forEach { choices.add(SrsSourcePolicy.label(it) to it) }\n                if (!SrsSourcePolicy.protectedLocal(file.name)) choices.add(\"Custom URL\" to null)\n                choices.add(\"Local — no updates\" to null)\n                MaterialAlertDialogBuilder(this@AssetsActivity)\n                    .setTitle(\"Assign source: ${file.name}\")\n                    .setItems(choices.map { it.first }.toTypedArray()) { _, index ->\n                        val choice = choices[index]\n                        if (choice.first == \"Custom URL\") {\n                            val input = EditText(this@AssetsActivity).apply {\n                                setSingleLine()", "                val choices = mutableListOf<Pair<String, String?>>()\n                SrsSourcePolicy.candidates(file.name).forEach { choices.add(SrsSourcePolicy.label(it) to it) }\n                val customIndex = if (SrsSourcePolicy.protectedLocal(file.name)) -1 else choices.size\n                if (customIndex >= 0) choices.add(getString(R.string.srs_custom_url) to null)\n                choices.add(getString(R.string.srs_local_no_updates) to null)\n                MaterialAlertDialogBuilder(this@AssetsActivity)\n                    .setTitle(getString(R.string.srs_assign_named, file.name))\n                    .setItems(choices.map { it.first }.toTypedArray()) { _, index ->\n                        val choice = choices[index]\n                        if (index == customIndex) {\n                            val input = EditText(this@AssetsActivity).apply {\n                                setSingleLine()"),
            ("                            }\n                            MaterialAlertDialogBuilder(this@AssetsActivity)\n                                .setTitle(\"Custom HTTPS URL\").setView(input)\n                                .setPositiveButton(android.R.string.ok) { _, _ ->\n                                    confirmSource(target, input.text.toString().trim())", "                            }\n                            MaterialAlertDialogBuilder(this@AssetsActivity)\n                                .setTitle(getString(R.string.srs_custom_https)).setView(input)\n                                .setPositiveButton(android.R.string.ok) { _, _ ->\n                                    confirmSource(target, input.text.toString().trim())"),
            ("        catch (e: Exception) { alert(e.readableMessage).tryToShow(); return }\n        MaterialAlertDialogBuilder(this)\n            .setTitle(\"Save update source?\")\n            .setMessage(target.admission.ticket.name + \"\\n\\n\" +\n                (valid ?: \"Local — no updates\") +\n                \"\\n\\nThe installed SRS stays unchanged. Future updates use the selected source.\")\n            .setPositiveButton(android.R.string.ok) { _, _ ->\n                runSourceOperation {\n                    BackupAssets.assignSource(target, valid)\n                    if (valid == null) \"Local source saved. Automatic updates disabled.\"\n                    else \"Source saved. Use Update to download new contents.\"\n                }\n            }.setNegativeButton(android.R.string.cancel, null).show()", "        catch (e: Exception) { alert(e.readableMessage).tryToShow(); return }\n        MaterialAlertDialogBuilder(this)\n            .setTitle(getString(R.string.srs_save_source))\n            .setMessage(getString(R.string.srs_source_confirm, target.admission.ticket.name, valid ?: getString(R.string.srs_local_no_updates)))\n            .setPositiveButton(android.R.string.ok) { _, _ ->\n                runSourceOperation {\n                    BackupAssets.assignSource(target, valid)\n                    if (valid == null) getString(R.string.srs_local_source_saved)\n                    else getString(R.string.srs_source_saved)\n                }\n            }.setNegativeButton(android.R.string.cancel, null).show()"),
            ("    private fun chooseBulkSource() {\n        if (operations.busy) return\n        MaterialAlertDialogBuilder(this).setTitle(\"Assign missing sources\")\n            .setItems(arrayOf(\"SagerNet\", \"RunetFreedom\")) { _, index ->\n                val provider = if (index == 0) 0 else 5", "    private fun chooseBulkSource() {\n        if (operations.busy) return\n        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.srs_assign_sources))\n            .setItems(arrayOf(\"SagerNet\", \"RunetFreedom\")) { _, index ->\n                val provider = if (index == 0) 0 else 5"),
            ("                        }\n                        if (operations.busy || isFinishing || isDestroyed) return@launch\n                        if (targets.isEmpty()) { snackbar(\"No eligible SRS without a source\").show(); return@launch }\n                        val selected = BooleanArray(targets.size)\n                        MaterialAlertDialogBuilder(this@AssetsActivity)\n                            .setTitle(\"Select SRS for \" + if (provider == 0) \"SagerNet\" else \"RunetFreedom\")\n                            .setMultiChoiceItems(targets.map { it.admission.ticket.name }.toTypedArray(), selected) { _, i, checked -> selected[i] = checked }\n                            .setPositiveButton(\"Assign\") { _, _ ->\n                                val chosen = targets.filterIndexed { i, _ -> selected[i] }\n                                if (chosen.isEmpty()) return@setPositiveButton", "                        }\n                        if (operations.busy || isFinishing || isDestroyed) return@launch\n                        if (targets.isEmpty()) { snackbar(getString(R.string.srs_no_candidates)).show(); return@launch }\n                        val selected = BooleanArray(targets.size)\n                        MaterialAlertDialogBuilder(this@AssetsActivity)\n                            .setTitle(getString(R.string.srs_select_for_provider, if (provider == 0) \"SagerNet\" else \"RunetFreedom\"))\n                            .setMultiChoiceItems(targets.map { it.admission.ticket.name }.toTypedArray(), selected) { _, i, checked -> selected[i] = checked }\n                            .setPositiveButton(getString(R.string.srs_assign)) { _, _ ->\n                                val chosen = targets.filterIndexed { i, _ -> selected[i] }\n                                if (chosen.isEmpty()) return@setPositiveButton"),
            ("                                        }\n                                    }\n                                    \"Assigned: $assigned, failed: $failed. Files unchanged; use Update All.\"\n                                }\n                            }.setNegativeButton(android.R.string.cancel, null).show()", "                                        }\n                                    }\n                                    getString(R.string.srs_assigned_result, assigned, failed)\n                                }\n                            }.setNegativeButton(android.R.string.cancel, null).show()"),
            ("    private fun detectSources() {\n        if (operations.busy) return\n        MaterialAlertDialogBuilder(this).setTitle(\"Detect missing sources\")\n            .setMessage(\"Download provider candidates for comparison. Only a unique matching SHA-256 assigns a source. Installed databases will not be replaced.\")\n            .setPositiveButton(\"Detect\") { _, _ ->\n                runSourceOperation {\n                    val targets = missingSourceTargets()", "    private fun detectSources() {\n        if (operations.busy) return\n        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.srs_detect_sources))\n            .setMessage(getString(R.string.srs_detect_sources_note))\n            .setPositiveButton(getString(R.string.srs_detect)) { _, _ ->\n                runSourceOperation {\n                    val targets = missingSourceTargets()"),
            ("                        }\n                    }\n                    \"Matched: $assigned, unresolved: $unresolved, failed: $failed. Installed files unchanged.\"\n                }\n            }.setNegativeButton(android.R.string.cancel, null).show()", "                        }\n                    }\n                    getString(R.string.srs_detect_result, assigned, unresolved, failed)\n                }\n            }.setNegativeButton(android.R.string.cancel, null).show()"),
            ("                    }\n                }\n                val result = \"Updated: $updated, unchanged: $unchanged, skipped (unknown source): $skipped, failed: ${errors.size}\" + reconnectHint(updated)\n                MaterialAlertDialogBuilder(this@AssetsActivity)\n                    .setTitle(\"Update all installed SRS\")\n                    .setMessage(result + if (errors.isEmpty()) \"\" else \"\\n\\n\" + errors.take(8).joinToString(\"\\n\"))\n                    .setPositiveButton(android.R.string.ok, null).show()", "                    }\n                }\n                val result = getString(R.string.srs_update_report, updated, unchanged, skipped, errors.size) + reconnectHint(updated)\n                MaterialAlertDialogBuilder(this@AssetsActivity)\n                    .setTitle(getString(R.string.srs_update_all))\n                    .setMessage(result + if (errors.isEmpty()) \"\" else \"\\n\\n\" + errors.take(8).joinToString(\"\\n\"))\n                    .setPositiveButton(android.R.string.ok, null).show()"),
            ("    }\n    private fun reconnectHint(updated: Int): String =\n        if (updated > 0) \"\\nReconnect an active VPN/ROOT session to apply all SRS changes.\" else \"\"\n\n    private fun beginGlobalOperation(): AssetOperationAdmission.Ticket? {", "    }\n    private fun reconnectHint(updated: Int): String =\n        if (updated > 0) \"\\n\" + getString(R.string.srs_reconnect_hint) else \"\"\n\n    private fun beginGlobalOperation(): AssetOperationAdmission.Ticket? {"),
            ("                SrsMetadata.tile(it.description) + \" | \" +\n                    getString(R.string.route_asset_modified, DateFormat.getDateFormat(app).format(Date(it.modified)))\n            } ?: \"SRS metadata unavailable\"\n            com.niefigger.hub.ui.compose.installAssetTile(binding.root as androidx.compose.ui.platform.ComposeView,\n                file.name, version, android.text.format.Formatter.formatFileSize(this@AssetsActivity, info?.bytes ?: 0L),", "                SrsMetadata.tile(it.description) + \" | \" +\n                    getString(R.string.route_asset_modified, DateFormat.getDateFormat(app).format(Date(it.modified)))\n            } ?: getString(R.string.srs_metadata_unavailable)\n            com.niefigger.hub.ui.compose.installAssetTile(binding.root as androidx.compose.ui.platform.ComposeView,\n                file.name, version, android.text.format.Formatter.formatFileSize(this@AssetsActivity, info?.bytes ?: 0L),"),
            ("                        val changed = withContext(Dispatchers.IO) { downloadRuleSet(file) }\n                        adapter.reloadAssets()\n                        if (changed) snackbar(\"SRS updated.\" + reconnectHint(1)).show()\n                        else snackbar(\"SRS unchanged\").show()\n                    } catch (e: Exception) {\n                        if (e is CancellationException) throw e", "                        val changed = withContext(Dispatchers.IO) { downloadRuleSet(file) }\n                        adapter.reloadAssets()\n                        if (changed) snackbar(getString(R.string.srs_updated) + reconnectHint(1)).show()\n                        else snackbar(getString(R.string.srs_unchanged)).show()\n                    } catch (e: Exception) {\n                        if (e is CancellationException) throw e"),
        ),
        "ui/RouteFragment.kt": (
            ("package com.niefigger.hub.ui\n\nimport android.content.Intent\nimport android.os.Build", "package com.niefigger.hub.ui\n\nimport android.content.Context\nimport android.content.Intent\nimport android.os.Build"),
            ("import com.google.android.material.button.MaterialButton\nimport com.google.android.material.card.MaterialCardView\nimport androidx.appcompat.widget.Toolbar\nimport androidx.core.view.ViewCompat", "import com.google.android.material.button.MaterialButton\nimport com.google.android.material.card.MaterialCardView\nimport androidx.annotation.StringRes\nimport androidx.appcompat.widget.Toolbar\nimport androidx.core.view.ViewCompat"),
            ("import com.niefigger.hub.databinding.LayoutEmptyRouteBinding\nimport com.niefigger.hub.databinding.LayoutRouteItemBinding\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher", "import com.niefigger.hub.databinding.LayoutEmptyRouteBinding\nimport com.niefigger.hub.databinding.LayoutRouteItemBinding\nimport com.niefigger.hub.fmt.RouteDnsChoice\nimport com.niefigger.hub.ui.dns.dnsTargetLabel\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),
            ("        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)\n        toolbar.setTitle(R.string.menu_route)\n        toolbar.subtitle = \"Default\"\n        toolbar.inflateMenu(R.menu.add_route_menu)\n        toolbar.setOnMenuItemClickListener(this)", "        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)\n        toolbar.setTitle(R.string.menu_route)\n        toolbar.subtitle = getString(R.string.routing_logic_default)\n        toolbar.inflateMenu(R.menu.add_route_menu)\n        toolbar.setOnMenuItemClickListener(this)"),
            ("            } catch (e: Exception) {\n                MaterialAlertDialogBuilder(requireContext())\n                    .setMessage(e.message ?: \"Operation failed\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }", "            } catch (e: Exception) {\n                MaterialAlertDialogBuilder(requireContext())\n                    .setMessage(e.message ?: getString(R.string.ui_operation_failed))\n                    .setPositiveButton(android.R.string.ok, null).show()\n            }"),
            ("    private fun profileNameDialog(id: String? = null, duplicate: Boolean = false) {\n        val input = EditText(requireContext()).apply {\n            hint = \"Profile name\"\n            setSingleLine()\n            val original = RouteProfiles.all().firstOrNull { it.id == id }?.name.orEmpty()", "    private fun profileNameDialog(id: String? = null, duplicate: Boolean = false) {\n        val input = EditText(requireContext()).apply {\n            hint = getString(R.string.route_profile_name)\n            setSingleLine()\n            val original = RouteProfiles.all().firstOrNull { it.id == id }?.name.orEmpty()"),
            ("        }\n        MaterialAlertDialogBuilder(requireContext())\n            .setTitle(if (duplicate) \"Duplicate routing profile\" else if (id == null) \"New routing profile\" else \"Rename profile\")\n            .setView(input)\n            .setPositiveButton(android.R.string.ok) { _, _ ->", "        }\n        MaterialAlertDialogBuilder(requireContext())\n            .setTitle(if (duplicate) getString(R.string.routing_profile_duplicate) else if (id == null) getString(R.string.routing_profile_new) else getString(R.string.routing_profile_rename))\n            .setView(input)\n            .setPositiveButton(android.R.string.ok) { _, _ ->"),
            ("        routeBackCallback.isEnabled = false\n        toolbar.subtitle = null\n        toolbar.title = \"Routing profiles\"\n        syncComposeBar()\n        ruleListView.visibility = View.GONE", "        routeBackCallback.isEnabled = false\n        toolbar.subtitle = null\n        toolbar.title = getString(R.string.routing_profiles_title)\n        syncComposeBar()\n        ruleListView.visibility = View.GONE"),
            ("                val profile = RouteProfiles.all().firstOrNull { it.id == id }\n                if (profile != null) MaterialAlertDialogBuilder(requireContext())\n                    .setTitle(\"Delete ${profile.name}?\")\n                    .setMessage(\"This routing profile and its rules will be deleted.\")\n                    .setPositiveButton(android.R.string.ok) { _, _ ->\n                        profileAction { RouteProfiles.delete(id) }", "                val profile = RouteProfiles.all().firstOrNull { it.id == id }\n                if (profile != null) MaterialAlertDialogBuilder(requireContext())\n                    .setTitle(getString(R.string.routing_delete_named, profile.name))\n                    .setMessage(getString(R.string.routing_delete_profile_message))\n                    .setPositiveButton(android.R.string.ok) { _, _ ->\n                        profileAction { RouteProfiles.delete(id) }"),
            ("                } catch (e: Exception) {\n                    MaterialAlertDialogBuilder(activity)\n                        .setMessage(e.message ?: \"Unable to read routing profile\")\n                        .setPositiveButton(android.R.string.ok, null).show()\n                    return true", "                } catch (e: Exception) {\n                    MaterialAlertDialogBuilder(activity)\n                        .setMessage(e.message ?: getString(R.string.routing_profile_read_failed))\n                        .setPositiveButton(android.R.string.ok, null).show()\n                    return true"),
            ("                if (expectedProfile == null) {\n                    MaterialAlertDialogBuilder(activity)\n                        .setMessage(\"Routing profile changed. Reopen rules.\")\n                        .setPositiveButton(android.R.string.ok, null).show()\n                    return true", "                if (expectedProfile == null) {\n                    MaterialAlertDialogBuilder(activity)\n                        .setMessage(getString(R.string.routing_profile_reopen_rules))\n                        .setPositiveButton(android.R.string.ok, null).show()\n                    return true"),
            ("                                onMainDispatcher {\n                                    if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                                        .setMessage(e.message ?: \"Unable to reset routing rules\")\n                                        .setPositiveButton(android.R.string.ok, null).show()\n                                }", "                                onMainDispatcher {\n                                    if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                                        .setMessage(e.message ?: getString(R.string.routing_reset_failed))\n                                        .setPositiveButton(android.R.string.ok, null).show()\n                                }"),
            ("            } catch (e: Exception) {\n                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                    .setMessage(e.message ?: \"Unable to delete rule\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n                0", "            } catch (e: Exception) {\n                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                    .setMessage(e.message ?: getString(R.string.routing_delete_failed))\n                    .setPositiveButton(android.R.string.ok, null).show()\n                0"),
            ("                    onMainDispatcher {\n                        if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                            .setMessage(e.message ?: \"Unable to edit routing rules\")\n                            .setPositiveButton(android.R.string.ok, null).show()\n                    }", "                    onMainDispatcher {\n                        if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                            .setMessage(e.message ?: getString(R.string.routing_edit_failed))\n                            .setPositiveButton(android.R.string.ok, null).show()\n                    }"),
            ("                        if (result.isSuccess) NieFiggerHub.notifyRoutingChanged()\n                        else MaterialAlertDialogBuilder(requireContext())\n                            .setMessage(result.exceptionOrNull()?.message ?: \"Unable to reorder rules\")\n                            .setPositiveButton(android.R.string.ok, null).show()\n                    }", "                        if (result.isSuccess) NieFiggerHub.notifyRoutingChanged()\n                        else MaterialAlertDialogBuilder(requireContext())\n                            .setMessage(result.exceptionOrNull()?.message ?: getString(R.string.routing_reorder_failed))\n                            .setPositiveButton(android.R.string.ok, null).show()\n                    }"),
            ("            if (owners.any { it != owner }) {\n                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                    .setMessage(\"Routing profile changed. Cannot undo deletion.\")\n                    .setPositiveButton(android.R.string.ok, null).show()\n                return", "            if (owners.any { it != owner }) {\n                if (isAdded) MaterialAlertDialogBuilder(requireContext())\n                    .setMessage(getString(R.string.routing_profile_cannot_undo))\n                    .setPositiveButton(android.R.string.ok, null).show()\n                return"),
            ("                host.setContent {\n                    com.niefigger.hub.ui.compose.HubTheme {\n                        com.niefigger.hub.ui.compose.RuleTile(ruleEntity.displayName(), ruleEntity.mkSummary().toString(),\n                            ruleEntity.displayOutbound().toString(), ruleEntity.enabled,\n                            toggle = { checked ->\n                                editBound(boundProfile) {", "                host.setContent {\n                    com.niefigger.hub.ui.compose.HubTheme {\n                        val context = androidx.compose.ui.platform.LocalContext.current\n                        com.niefigger.hub.ui.compose.RuleTile(ruleEntity.displayName(context), context.routeRuleSummary(ruleEntity),\n                            ruleEntity.displayOutbound(context), ruleEntity.enabled,\n                            toggle = { checked ->\n                                editBound(boundProfile) {"),
            ("    }\n}\n", "    }\n}\n\nprivate fun Context.routeRuleSummary(rule: RuleEntity): String = with(rule) {\n    val summary = buildString {\n        fun field(@StringRes label: Int, value: String) {\n            if (value.isNotBlank()) appendLine(getString(R.string.routing_summary_field, getString(label), value))\n        }\n\n        val target = runCatching { RouteDnsChoice.validatedTarget(config) }\n        if (target.isFailure || target.getOrNull().orEmpty().isNotEmpty()) {\n            val label = target.getOrNull()?.let { dnsTargetLabel(it) } ?: getString(R.string.routing_dns_target_invalid)\n            appendLine(getString(R.string.routing_summary_dns, label))\n        }\n        if (runCatching { RouteDnsChoice.clean(config) }.getOrDefault(config).isNotBlank()) {\n            appendLine(getString(R.string.editor_custom_configuration))\n        }\n        if (domains.isNotBlank()) appendLine(domains)\n        if (ip.isNotBlank()) appendLine(ip)\n        field(R.string.editor_source_ip_addresses, source)\n        field(R.string.editor_source_ports, sourcePort)\n        field(R.string.editor_destination_ports, port)\n        field(R.string.editor_transport_protocol, network)\n        field(R.string.editor_protocol, protocol)\n        if (packages.isNotEmpty()) appendLine(resources.getQuantityString(R.plurals.apps_message, packages.size, packages.size))\n    }.trim()\n    val lines = summary.lineSequence().take(4).toList()\n    if (lines.size > 3) lines.take(3).joinToString(\"\\n\", postfix = \"\\n...\") else summary\n}\n"),
        ),
    }
    original = expected
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            diagnose_reviewed_anchor(original, relative)
            raise SystemExit("Historical additional UI anchor mismatch: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def verify_receiver_boundary(sources):
    """Preserve event dispatch, idle state, and receiver registration and release."""
    path = SOURCE + "bg/BaseService.kt"
    before = git("show", "0bca9ecfe074009f9634a4bf4a831a4de668e7af:" + path)
    service = sources[path]
    events = sources.get(SOURCE + "bg/ServiceEvents.kt", "")
    receiver = re.search(r"(?ms)^        val receiver = broadcastReceiver \{ ctx, intent ->\n(.*?)^        \}\n", before)
    registration = re.search(r"(?ms)^            if \(!data.closeReceiverRegistered\) \{\n.*?^            \}\n", before)
    release = re.search(r"(?ms)^        fun releaseServiceReceiver\(\) \{\n.*?^        \}\n", before)
    if not (receiver and registration and release):
        raise SystemExit("Receiver checkpoint boundary not found")
    def dedent(block, count):
        return "\n".join(line[count:] for line in block.rstrip().splitlines())
    body = dedent(receiver.group(1), 8)
    body = body.replace("Action.SELECT_PROFILE -> applyProfileSelection()", "Action.SELECT_PROFILE -> applySelectedProfile(service)")
    body = body.replace("Action.SELECTOR_CHANGED -> selectorConfigurationChanged(", "Action.SELECTOR_CHANGED -> handleSelectorConfigurationChange(\n            service,")
    expected = "package com.niefigger.hub.bg\n\nimport android.content.Context\nimport android.content.Intent\nimport android.content.IntentFilter\nimport android.os.Build\nimport android.os.PowerManager\nimport android.widget.Toast\nimport com.niefigger.hub.Action\nimport com.niefigger.hub.NieFiggerHub\nimport com.niefigger.hub.bg.BaseService.State\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.ktx.*\nimport com.niefigger.hub.utils.Util\nimport kotlinx.coroutines.CancellationException\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.launch\nimport kotlinx.coroutines.withContext\n" + "\n/** Event dispatch retains the current Data owner and the existing Binder scope. */\n"
    expected += "internal fun BaseService.Data.dispatchServiceEvent(service: BaseService.Interface, ctx: Context, intent: Intent) {\n" + body + "\n}\n\n"
    expected += "internal fun Context.registerServiceEvents(data: BaseService.Data) {\n" + dedent(registration.group(0), 8) + "\n}\n\n"
    expected += dedent(release.group(0), 8).replace("fun releaseServiceReceiver()", "internal fun BaseService.Interface.unregisterServiceEvents()", 1) + "\n"
    expected = apply_coroutine_lifecycle_imports(expected, "bg/ServiceEvents.kt")
    expected = apply_logging_wildcard_d2(expected, "bg/ServiceEvents.kt")
    expected = apply_utils_caller(expected, SOURCE + "bg/ServiceEvents.kt")
    if events != apply_reviewed_localized_messages(expected, "bg/ServiceEvents.kt"):
        raise SystemExit("Extracted service event protocol changed")
    if "        val receiver = broadcastReceiver { ctx, intent ->\n            dispatchServiceEvent(service, ctx, intent)\n        }\n" not in service:
        raise SystemExit("Service receiver forwarding changed")
    if "internal var lastDeviceIdle = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && NieFiggerHub.power.isDeviceIdleMode\n        var closeReceiverRegistered = false" not in service:
        raise SystemExit("Receiver state ownership/default changed")
    if "com.niefigger.hub.bg.root.RootBoot.adoptionEnabled()\n    registerServiceEvents(data)\n" not in sources.get(SOURCE + "bg/ServiceSessionLifecycle.kt", ""):
        raise SystemExit("Service receiver registration moved relative to boot policy")
    if "        fun releaseServiceReceiver() = unregisterServiceEvents()\n" not in service:
        raise SystemExit("Receiver release forwarding changed")
    print("Receiver boundary verified: event protocol, idle state, registration and release")


def reconstruct_network_transition_policy(expected, sources):
    """Apply only the reviewed pure transition predicate extraction."""
    for before, after in (
        ("if (previous != null && !lost) {", "if (NetworkTransitionPolicy.lossStarted(previous, lost)) {"),
        ("val validationRegained = oldNetwork == network && oldName == name && !restored &&\n                previousValidated == false && validated == true", "val validationRegained = NetworkTransitionPolicy.validationRegained(\n                oldNetwork, network, oldName, name, restored, previousValidated, validated)"),
        ("val physicalChanged = oldNetwork != null && (restored || oldNetwork != network || oldName != name)", "val physicalChanged = NetworkTransitionPolicy.physicalChanged(oldNetwork, network, oldName, name, restored)"),
        ("if (oldNetwork != null && (restored || oldNetwork != network || oldName != name)) {", "if (physicalChanged) {"),
    ):
        if expected.count(before) != 1:
            raise SystemExit("Network transition predicate boundary missing")
        expected = expected.replace(before, after)
    if sources.get(SOURCE + "bg/NetworkTransitionPolicy.kt", "") != "package com.niefigger.hub.bg\n\n/** Classify verified upstream observations without owning session state or performing network I/O. */\ninternal object NetworkTransitionPolicy {\n    fun lossStarted(previous: Any?, lost: Boolean): Boolean =\n        previous != null && !lost\n\n    fun validationRegained(\n        oldNetwork: Any?, network: Any, oldName: String?, name: String,\n        restored: Boolean, previousValidated: Boolean?, validated: Boolean?,\n    ): Boolean =\n        oldNetwork == network && oldName == name && !restored &&\n            previousValidated == false && validated == true\n\n    fun physicalChanged(\n        oldNetwork: Any?, network: Any, oldName: String?, name: String, restored: Boolean,\n    ): Boolean =\n        oldNetwork != null && (restored || oldNetwork != network || oldName != name)\n}\n":
        raise SystemExit("Network transition policy changed beyond reviewed extraction")
    return expected


def reconstruct_vpn_network_refresh_policy(expected, sources):
    """Preserve original cache invalidation and refresh admission predicates."""
    for before, after in (
        ("        if (owner.profile.type == ProxyEntity.TYPE_CONFIG || owner.profile.isRawCoreConfig()) return\n        // Embedded VPN still uses an immutable app-captured scope.\n        // ROOT native DNS cache validates network changes in the core;\n        // do not rotate its manual-clear generation on handover.\n        if (ordinaryVpn && DataStore.dnsCacheStorage == \"persistent\") {", "        // Embedded VPN still uses an immutable app-captured scope.\n        // ROOT native DNS cache validates network changes in the core;\n        // do not rotate its manual-clear generation on handover.\n        if (VpnNetworkRefreshPolicy.invalidateDiskScope(\n                owner.profile.type == ProxyEntity.TYPE_CONFIG,\n                { owner.profile.isRawCoreConfig() }, ordinaryVpn, { DataStore.dnsCacheStorage })) {"),
        ("                    val persistentCacheRequested = DataStore.dnsCacheStorage == \"persistent\" &&\n                        !owner.profile.isRawCoreConfig() && owner.profile.type != ProxyEntity.TYPE_CONFIG\n                    val refreshInPlace = DataStore.vpnInPlaceNetworkRefresh &&\n                        !persistentCacheRequested &&\n                        !owner.profile.isRawCoreConfig() &&\n                        owner.config.externalIndex.all { it.chain.isEmpty() }", "                    val persistentCacheRequested = VpnNetworkRefreshPolicy.persistentCacheRequested(\n                        DataStore.dnsCacheStorage, { owner.profile.isRawCoreConfig() },\n                        { owner.profile.type == ProxyEntity.TYPE_CONFIG })\n                    val refreshInPlace = VpnNetworkRefreshPolicy.canRefreshInPlace(\n                        DataStore.vpnInPlaceNetworkRefresh, persistentCacheRequested,\n                        { owner.profile.isRawCoreConfig() },\n                        { owner.config.externalIndex.all { it.chain.isEmpty() } })"),
    ):
        if expected.count(before) != 1:
            raise SystemExit("VPN network refresh policy boundary missing")
        expected = expected.replace(before, after)
    if sources.get(SOURCE + "bg/VpnNetworkRefreshPolicy.kt", "") != "package com.niefigger.hub.bg\n\n/** Admission only. The session owner retains generation updates, native refresh and restart. */\ninternal object VpnNetworkRefreshPolicy {\n    // Preserve the original short-circuit order of profile and settings reads.\n    inline fun invalidateDiskScope(\n        configProfile: Boolean, rawConfig: () -> Boolean, ordinaryVpn: Boolean,\n        storage: () -> String?,\n    ): Boolean =\n        !configProfile && !rawConfig() && ordinaryVpn && storage() == \"persistent\"\n\n    inline fun persistentCacheRequested(\n        storage: String?, rawConfig: () -> Boolean, configProfile: () -> Boolean,\n    ): Boolean =\n        storage == \"persistent\" && !rawConfig() && !configProfile()\n\n    inline fun canRefreshInPlace(\n        enabled: Boolean, persistentCacheRequested: Boolean,\n        rawConfig: () -> Boolean, noExternalChains: () -> Boolean,\n    ): Boolean =\n        enabled && !persistentCacheRequested && !rawConfig() && noExternalChains()\n}\n":
        raise SystemExit("VPN network refresh policy changed beyond reviewed extraction")
    return expected


def reconstruct_network_refresh_fence(expected):
    """Use one session-local predicate for the three identical refresh fences."""
    for before, after in (
        ("    var refreshRevision = 0L\n", "    var refreshRevision = 0L\n\n    // Called on Main before refresh, after native completion and before fallback.\n    fun refreshStillCurrent(network: Network, revision: Long): Boolean =\n        data.proxy === owner && data.networkListenerKey === key &&\n            data.state == State.Connected && !lost && previous == network &&\n            refreshRevision == revision\n\n"),
        ("                if (data.proxy === owner && data.networkListenerKey === key &&\n                    data.state == State.Connected && !lost && previous == network &&\n                    refreshRevision == revision && DataStore.networkChangeResetConnections && DataStore.serviceMode == Key.MODE_VPN) {", "                if (refreshStillCurrent(network, revision) &&\n                    DataStore.networkChangeResetConnections && DataStore.serviceMode == Key.MODE_VPN) {"),
        ("                            if (data.proxy !== owner || data.networkListenerKey !== key ||\n                                data.state != State.Connected || lost || previous != network ||\n                                refreshRevision != revision) return@launch", "                            if (!refreshStillCurrent(network, revision)) return@launch"),
        ("                    if (data.proxy !== owner || data.networkListenerKey !== key ||\n                        data.state != State.Connected || lost || previous != network ||\n                        refreshRevision != revision || !DataStore.networkChangeResetConnections ||", "                    if (!refreshStillCurrent(network, revision) || !DataStore.networkChangeResetConnections ||"),
    ):
        if expected.count(before) != 1:
            raise SystemExit("Network refresh fence boundary missing")
        expected = expected.replace(before, after)
    return expected


def verify_network_observation_boundary(sources):
    """Preserve the session-scoped observer and all existing teardown paths."""
    path = SOURCE + "bg/BaseService.kt"
    before = git("show", "b2591af997037a582f80663481f9a95cbe704934:" + path)
    service = sources[path]
    match = re.search(r"(?ms)^        suspend fun preInit\(\) \{\n.*?^        \}\n", before)
    if match is None:
        raise SystemExit("Missing network observer baseline")
    moved = "\n".join(line[8:] for line in match.group(0).rstrip().splitlines())
    moved = moved.replace("suspend fun preInit()", "internal suspend fun BaseService.Interface.startNetworkObservation()", 1)
    expected = "package com.niefigger.hub.bg\n\nimport android.net.Network\nimport android.net.NetworkCapabilities\nimport android.os.Build\nimport android.os.Handler\nimport android.os.Looper\nimport com.niefigger.hub.Key\nimport com.niefigger.hub.NieFiggerHub\nimport com.niefigger.hub.bg.BaseService.State\nimport com.niefigger.hub.bg.proto.isRawCoreConfig\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.ktx.Logs\nimport com.niefigger.hub.utils.DefaultNetworkListener\nimport kotlinx.coroutines.CancellationException\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.delay\nimport kotlinx.coroutines.launch\nimport kotlinx.coroutines.withContext\n\n/** Observe the upstream for the current service session; lifecycle ownership stays in BaseService. */\n" + moved + "\n"
    expected = reconstruct_network_transition_policy(expected, sources)
    expected = reconstruct_vpn_network_refresh_policy(expected, sources)
    expected = reconstruct_network_refresh_fence(expected)
    expected = apply_logging_service_c1(expected, "bg/ServiceNetworkMonitor.kt")
    listener = SOURCE + "bg/ServiceNetworkMonitor.kt"
    if sources.get(listener, "") != apply_parent_moves(expected, listener):
        raise SystemExit("Network observer differs from reviewed extraction")
    if "        suspend fun preInit() = startNetworkObservation()\n" not in service:
        raise SystemExit("Network observer forwarding changed")
    # Start/stop call sites and cleanup ordering are checked by the session and cleanup boundaries.
    for field in ("var networkListenerKey: Any? = null", "var networkReconnectJob: Job? = null", "var upstreamInterfaceName: String?"):
        if service.count(field) != 1:
            raise SystemExit("Network field ownership changed: " + field)
    print("Network observation boundary verified: exact observer, session ownership and lifecycle cleanup")



def verify_resource_cleanup_boundary(sources):
    """Preserve teardown ordering and dispatch through the original service hooks."""
    path = SOURCE + "bg/BaseService.kt"
    before = git("show", "49446ebaf5708ff2a743ab01c9819adb956df774:" + path)
    service = sources[path]
    bodies = []
    for signature, moved_signature, call in (
        ("fun killProcesses()", "internal fun BaseService.Interface.releaseSessionProcesses()", "releaseSessionProcesses()"),
        ("fun removeServiceNotification()", "internal fun BaseService.Interface.releaseSessionNotification()", "releaseSessionNotification()"),
        ("fun cleanupOnDestroy(deferProcessCleanup: Boolean = false)", "internal fun BaseService.Interface.releaseDestroyedSession(deferProcessCleanup: Boolean)", "releaseDestroyedSession(deferProcessCleanup)"),
    ):
        pattern = r"(?ms)^        " + re.escape(signature) + r" \{\n.*?^        \}\n"
        original = re.search(pattern, before)
        if original is None:
            raise SystemExit("Missing cleanup checkpoint: " + signature)
        moved = "\n".join(line[8:] for line in original.group(0).rstrip().splitlines())
        bodies.append(moved.replace(signature, moved_signature, 1))
        if "        " + signature + " = " + call + "\n" not in service:
            raise SystemExit("Cleanup forwarding changed: " + signature)
    expected = "package com.niefigger.hub.bg\n\nimport com.niefigger.hub.bg.BaseService.State\nimport com.niefigger.hub.ktx.Logs\nimport com.niefigger.hub.ktx.runOnDefaultDispatcher\nimport com.niefigger.hub.utils.DefaultNetworkListener\n\n/** Release the existing service's resources without changing its virtual lifecycle hooks. */\n" + "\n\n".join(bodies) + "\n"
    expected = apply_coroutine_lifecycle_imports(expected, "bg/ServiceResourceCleanup.kt")
    expected = apply_logging_service_c1(expected, "bg/ServiceResourceCleanup.kt")
    cleanup = SOURCE + "bg/ServiceResourceCleanup.kt"
    if sources.get(cleanup, "") != apply_parent_moves(expected, cleanup):
        raise SystemExit("Resource cleanup differs from reviewed extraction")
    # Check the concrete destruction paths, including VPN's super.killProcesses
    # and ROOT's deferred serialized native teardown.
    for filename in ("VpnService.kt", "RootService.kt", "ProxyService.kt"):
        path = SOURCE + "bg/" + filename
        original = git("show", "49446ebaf5708ff2a743ab01c9819adb956df774:" + path)
        for name in ("onDestroy", "killProcesses"):
            block = re.search(r"(?ms)^    override fun " + name + r"\(\) \{\n.*?^    \}\n", original)
            if block is not None and block.group(0) not in sources[path]:
                raise SystemExit("Concrete cleanup hook changed: " + filename + ":" + name)
    print("Resource cleanup boundary verified: teardown order, virtual hooks and deferred ROOT destruction")



def verify_session_lifecycle_boundary(sources):
    """Keep the original start/stop orchestration, private gate and virtual hooks."""
    path = SOURCE + "bg/BaseService.kt"
    before = git("show", "d94fb5981999aa420e61df6f94bc1a518d31f133:" + path)
    service = sources[path]
    def block(signature):
        match = re.search(r"(?ms)^        " + re.escape(signature) + r" \{\n.*?^        \}\n", before)
        if match is None:
            raise SystemExit("Missing lifecycle baseline: " + signature)
        return match.group(0)
    def dedent(value):
        return "\n".join(line[8:] for line in value.rstrip().splitlines())
    stop = block("fun stopRunner(restart: Boolean = false, msg: String? = null)")
    start = block("private fun startSession(adoptOnly: Boolean = false, waitForBoot: Boolean = false): Int")
    unlocked = block("private fun startSessionUnlocked(adoptOnly: Boolean, waitForBoot: Boolean): Int")
    entry = re.search(r"(?ms)^        "+re.escape("fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int")+r" =\n.*?^            \)\n", before)
    if entry is None:
        raise SystemExit("Missing start entry baseline")
    parts = (
        dedent(stop).replace("fun stopRunner(restart: Boolean = false, msg: String? = null)", "internal fun BaseService.Interface.stopServiceSession(restart: Boolean, msg: String?)", 1).replace("this@Interface", "this@stopServiceSession"),
        dedent(entry.group(0)).replace("fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int", "internal fun BaseService.Interface.startServiceSession(intent: Intent?): Int", 1),
        dedent("        // Called only on service Main, by Android or by a verified ROOT reload.\n" + start).replace("private fun startSession(adoptOnly: Boolean = false, waitForBoot: Boolean = false): Int", "private fun BaseService.Interface.startSession(adoptOnly: Boolean = false, waitForBoot: Boolean = false): Int", 1),
        dedent(unlocked).replace("private fun startSessionUnlocked(adoptOnly: Boolean, waitForBoot: Boolean): Int", "private fun BaseService.Interface.startSessionUnlocked(adoptOnly: Boolean, waitForBoot: Boolean): Int", 1).replace("this@Interface", "this@startSessionUnlocked"),
    )
    expected = "package com.niefigger.hub.bg\n\nimport android.app.Service\nimport android.content.Context\nimport android.content.Intent\nimport android.os.Looper\nimport android.widget.Toast\nimport com.niefigger.hub.BootReceiver\nimport com.niefigger.hub.R\nimport com.niefigger.hub.bg.BaseService.State\nimport com.niefigger.hub.bg.root.RootHealth\nimport com.niefigger.hub.bg.root.RootLifecyclePolicy\nimport com.niefigger.hub.bg.root.ServiceControl\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.database.HubDatabase\nimport com.niefigger.hub.ktx.*\nimport com.niefigger.hub.plugin.PluginManager\nimport kotlinx.coroutines.*\nimport java.net.UnknownHostException\n\n/** Start/stop orchestration for the existing Android service and its single session owner. */\n" + "\n\n".join(parts) + "\n"
    expected = apply_coroutine_lifecycle_imports(expected, "bg/ServiceSessionLifecycle.kt")
    expected = apply_logging_wildcard_d2(expected, "bg/ServiceSessionLifecycle.kt")
    lifecycle = SOURCE + "bg/ServiceSessionLifecycle.kt"
    expected = apply_utils_caller(expected, lifecycle)
    if sources.get(lifecycle, "") != apply_reviewed_localized_messages(expected, "bg/ServiceSessionLifecycle.kt"):
        raise SystemExit("Session lifecycle differs from reviewed extraction")
    for forwarding in ("        fun stopRunner(restart: Boolean = false, msg: String? = null) = stopServiceSession(restart, msg)\n", "        fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = startServiceSession(intent)\n"):
        if forwarding not in service:
            raise SystemExit("Session lifecycle forwarding changed")
    if "private fun startSession" in service:
        raise SystemExit("Duplicate session start gate")
    for name in ("VpnService.kt", "RootService.kt", "ProxyService.kt"):
        path = SOURCE + "bg/" + name
        original = git("show", "d94fb5981999aa420e61df6f94bc1a518d31f133:" + path)
        original = apply_coroutine_lifecycle_imports(original, "bg/" + name)
        original = apply_logging_service_c1(original, "bg/" + name)
        original = apply_logging_wildcard_d2(original, "bg/" + name)
        if sources[path] != apply_utils_caller(original, path):
            raise SystemExit("Concrete service changed during lifecycle extraction: " + name)
    print("Session lifecycle boundary verified: startup gate, stop/restart ordering, boot adoption and virtual hooks")



def verify_base_service_owner_contract(sources):
    """Keep the remaining Data state owner and virtual hooks at the 12.4 checkpoint."""
    path = SOURCE + "bg/BaseService.kt"
    before = git("show", "649f31d6e92db2b17374af3b8c0fc97f1c3c34cd:" + path)
    service = sources[path]
    def fields(source):
        data = source[source.index("    class Data"):source.index("    class Binder")]
        return [line for line in data.splitlines()
                if re.match(r"^        (?:(?:internal|private|@Volatile) )?(?:val|var) ", line)
                and not line.startswith("        val receiver =")]
    expected = [line.replace("private var lastDeviceIdle", "internal var lastDeviceIdle")
                for line in fields(before)]
    if fields(service) != expected:
        raise SystemExit("BaseService.Data state declaration or initialization order changed")
    for name in ("changeState", "startProcesses", "startRunner", "beforeStopProcesses", "lateInit", "persistStats"):
        pattern = r"(?ms)^        (?:suspend )?fun " + name + r"\([^\n]*\)[^\n]*\{(?:\}\n|\n.*?^        \}\n)"
        original = re.search(pattern, before)
        if original is None or original.group(0) not in service:
            raise SystemExit("Remaining BaseService owner/lifecycle hook changed: " + name)
    print("BaseService owner contract verified: unchanged state fields/order and six remaining hooks")



def verify_root_daemon_contract(sources):
    """Keep native protocol identities and the existing RootDaemon monitor boundaries."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "8366b3fdad2e22bdbe7e73852d12d9e433efde6a:" + path)
    daemon = sources[path]
    for name in ("TUN_DEVICE", "OWNER", "SCHEMA", "HEV_TUN_DEVICE", "FLOW_USERNAME"):
        pattern = r"(?m)^    (?:private )?const val " + name + r" = .+$"
        original = re.search(pattern, baseline)
        current = re.search(pattern, daemon)
        if original is None or current is None or original.group(0) != current.group(0):
            raise SystemExit("ROOT native identity changed: " + name)
    mode_pattern = r"(?m)^    enum class Mode\(val wire: String\) \{.*\}$"
    original = re.search(mode_pattern, baseline)
    current = re.search(mode_pattern, daemon)
    if original is None or current is None or original.group(0) != current.group(0):
        raise SystemExit("ROOT native mode wire contract changed")
    pattern = r"(?m)^    @Synchronized\n    (?:internal |private )?fun (\w+)\("
    locks = re.findall(pattern, baseline)
    if locks != re.findall(pattern, daemon):
        raise SystemExit("RootDaemon synchronized entry points changed; review shared monitor ownership")
    print("RootDaemon contract verified: native identities, four wire modes and", len(locks), "synchronized entry points")



def verify_root_interface_policy(sources):
    """Preserve interface parsing, reserved identities, validation and daemon forwarding."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "7ef709778fd50fc307dc31ed74d34757c11cce12:" + path)
    old = baseline[baseline.index("    private val exactInterface"):baseline.index("    fun configuredTunInterfaces()")]
    reserved = re.search(r"(?m)^    private val internalInterfaces = .+\n", old).group(0)
    body = old.replace(reserved, "").replace("private val exactInterface", "val exactInterface")
    body = body.replace("private val interfaceSelector", "val interfaceSelector").replace("private fun interfaceItems", "fun interfaceItems")
    body = body.replace("Interfaces(value: String): Boolean", "Interfaces(value: String, internalInterfaces: Set<String>): Boolean").rstrip()
    expected = "package com.niefigger.hub.bg.root\n\n/** Pure interface validation, shared by ROOT configuration and host regression tests. */\ninternal object RootInterfacePolicy {\n" + body + "\n}\n"
    if sources.get(SOURCE + "bg/root/RootInterfacePolicy.kt", "") != expected:
        raise SystemExit("ROOT interface validation differs from baseline")
    daemon = sources[path]
    if "    private val internalInterfaces = setOf(\"lo\", TUN_DEVICE, HEV_TUN_DEVICE)\n\n    fun validTunInterfaces(value: String): Boolean = RootInterfacePolicy.validTunInterfaces(value, internalInterfaces)\n\n    fun validIgnoredInterfaces(value: String): Boolean = RootInterfacePolicy.validIgnoredInterfaces(value, internalInterfaces)\n\n" not in daemon:
        raise SystemExit("ROOT interface validation forwarding/reserved names changed")
    if "import com.niefigger.hub.bg.root.RootInterfacePolicy.exactInterface\nimport com.niefigger.hub.bg.root.RootInterfacePolicy.interfaceItems\nimport com.niefigger.hub.bg.root.RootInterfacePolicy.interfaceSelector\n" not in daemon:
        raise SystemExit("ROOT interface helper imports changed")
    print("Root interface policy verified: original rules, reserved set and public forwarding")



def verify_root_selection_inputs(sources):
    """Keep UID resolution and tether selector ordering/filtering equivalent to the baseline."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "9a0d4ecdb830ebec82d3d740cb4c78d53c942624:" + path)
    def block(name, kind):
        match = re.search(r"(?ms)^    fun " + name + r"\(\): List<" + kind + r"> \{\n.*?^    \}\n", baseline)
        if match is None:
            raise SystemExit("Missing ROOT selection baseline: " + name)
        return "\n".join(line[4:] for line in match.group(0).rstrip().splitlines())
    uid = block("appUids", "Int").replace("fun appUids()", "internal fun resolveRootAppUids()", 1)
    if sources.get(SOURCE + "bg/root/RootAppSelection.kt", "") != "package com.niefigger.hub.bg.root\n\nimport com.niefigger.hub.NieFiggerHub\nimport com.niefigger.hub.database.DataStore\n\n/** Resolve configured application UIDs using the existing Android and ROOT lookup paths. */\n" + uid + "\n":
        raise SystemExit("ROOT UID resolver changed")
    selectors = block("tetherSelectors", "String").replace("fun tetherSelectors(): List<String>", "internal fun rootTetherSelectors(wifi: Boolean, usb: Boolean, bluetooth: Boolean, ethernet: Boolean, custom: String): List<String>", 1)
    for old, new in (("DataStore.tetherWifi", "wifi"), ("DataStore.tetherUsb", "usb"), ("DataStore.tetherBluetooth", "bluetooth"), ("DataStore.tetherEthernet", "ethernet"), ("DataStore.tetherCustom", "custom")):
        selectors = selectors.replace(old, new)
    if sources.get(SOURCE + "bg/root/RootTetherSelectorPolicy.kt", "") != "package com.niefigger.hub.bg.root\n\n/** Pure ordered selector generation; intentionally retains the historical tether-specific filter. */\n" + selectors + "\n":
        raise SystemExit("ROOT tether selectors changed")
    for forwarding in ("    fun appUids(): List<Int> = resolveRootAppUids()\n", "    fun tetherSelectors(): List<String> = rootTetherSelectors(\n        DataStore.tetherWifi, DataStore.tetherUsb, DataStore.tetherBluetooth,\n        DataStore.tetherEthernet, DataStore.tetherCustom,\n    )\n"):
        if forwarding not in sources[path]:
            raise SystemExit("ROOT selection forwarding changed")
    print("Root selection inputs verified: UID resolver, tether selectors and forwarding")



def verify_root_config_json(sources):
    """Compare JSON readers and logging rewrite with the original native configuration path."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "6bceae1bb1e86dada35e308fc6792dd85c2c268f:" + path)
    daemon = sources[path]
    bodies = []
    for signature, end, moved_signature, replacements, forwarding in (
        ("private fun managedTunInbound(root: JsonObject): JsonObject?", "    private fun withTunDownstreams", "internal fun findManagedRootTunInbound(root: JsonObject, tunDevice: String): JsonObject?", (("== TUN_DEVICE", "== tunDevice"),), "    private fun managedTunInbound(root: JsonObject): JsonObject? = findManagedRootTunInbound(root, TUN_DEVICE)\n\n"),
        ("private fun tunInterfacesFromConfig(json: String): List<String>", "    fun buildConfig(", "internal fun readRootTunInterfaces(json: String, tunDevice: String, internalInterfaces: Set<String>): List<String>", (("== TUN_DEVICE", "== tunDevice"), ("exactInterface.matches(it)", "RootInterfacePolicy.exactInterface.matches(it)"),), "    private fun tunInterfacesFromConfig(json: String): List<String> = readRootTunInterfaces(json, TUN_DEVICE, internalInterfaces)\n\n"),
        ("private fun withLogFile(json: String): String", "    @Volatile private var tailer", "internal fun withRootLogFile(json: String, gson: Gson, coreLogPath: () -> String): String", (("addProperty(\"output\", coreLogPath)", "addProperty(\"output\", coreLogPath())"),), "    private fun withLogFile(json: String): String = withRootLogFile(json, gson) { coreLogPath }\n\n"),
    ):
        start = baseline.index("    " + signature)
        stop = baseline.index(end, start)
        moved = "\n".join(line[4:] for line in baseline[start:stop].rstrip().splitlines())
        moved = moved.replace(signature, moved_signature, 1)
        for old, new in replacements:
            moved = moved.replace(old, new, 1)
        bodies.append(moved)
        if forwarding not in daemon:
            raise SystemExit("ROOT JSON forwarding changed: " + signature)
    expected = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.Gson\nimport com.google.gson.JsonObject\n\n/** Pure JSON reads and log transformation; retain the caller's serializer and native identities. */\n" + "\n\n".join(bodies) + "\n"
    if sources.get(SOURCE + "bg/root/RootConfigJson.kt", "") != expected:
        raise SystemExit("ROOT JSON helper changed beyond reviewed extraction")
    print("Root config JSON verified: TUN reads, original serializer and log fallback")



def verify_root_config_transforms(sources):
    """Keep downstream route and private SOCKS JSON transforms equivalent."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "066ca8f82d8addb71a514c1bf11e2bc0250909ae:" + path)
    bodies = []
    for signature, moved_signature, replacements, forwarding in (
        ("private fun withFlowMetadata(json: String, token: String): String", "internal fun withRootFlowMetadata(json: String, token: String, gson: Gson, username: String, socksPort: () -> Int): String", (("DataStore.socksPort", "socksPort()"), ("FLOW_USERNAME", "username"),), "    private fun withFlowMetadata(json: String, token: String): String =\n        withRootFlowMetadata(json, token, gson, FLOW_USERNAME) { DataStore.socksPort }\n"),
        ("private fun withTunDownstreams(json: String, snapshot: DownstreamSnapshot?): String", "internal fun withRootTunDownstreams(json: String, tunDevice: String, names: List<String>, identity: List<String>, ipv6Prefixes: List<String>, gson: Gson, onExclusions: (List<String>) -> Unit): String", (("managedTunInbound(root)", "findManagedRootTunInbound(root, tunDevice)"), ("    val names = snapshot?.names.orEmpty()\n", ""), ("snapshot?.identity.orEmpty().mapNotNull", "identity.mapNotNull"), ("snapshot?.ipv6Prefixes.orEmpty().map { it.subnet }", "ipv6Prefixes"), ("Logs.i(\"ROOT TUN: local tether route exclusions=${added.distinct()}\")", "onExclusions(added.distinct())"),), "    private fun withTunDownstreams(json: String, snapshot: DownstreamSnapshot?): String =\n        withRootTunDownstreams(json, TUN_DEVICE, snapshot?.names.orEmpty(), snapshot?.identity.orEmpty(),\n            snapshot?.ipv6Prefixes.orEmpty().map { it.subnet }, gson) { added ->\n            Logs.i(\"ROOT TUN: local tether route exclusions=$added\")\n        }\n"),
    ):
        match = re.search(r"(?ms)^    " + re.escape(signature) + r" \{\n.*?^    \}\n", baseline)
        if match is None:
            raise SystemExit("Missing ROOT transform baseline: " + signature)
        moved = "\n".join(line[4:] for line in match.group(0).rstrip().splitlines()).replace(signature, moved_signature, 1)
        for old, new in replacements:
            moved = moved.replace(old, new, 1)
        bodies.append(moved)
        if forwarding not in sources[path]:
            raise SystemExit("ROOT transform forwarding changed: " + signature)
    expected = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.Gson\nimport com.google.gson.JsonArray\nimport com.google.gson.JsonObject\n\n/** Core JSON transformations; activation and runtime ownership remain with RootDaemon. */\n" + "\n\n".join(bodies) + "\n\n" + "private fun strings(list: List<String>) = JsonArray().also { a -> list.forEach { a.add(it) } }\n"
    if sources.get(SOURCE + "bg/root/RootConfigTransforms.kt", "") != expected:
        raise SystemExit("ROOT config transforms changed beyond reviewed extraction")
    # Activation, token generation, config publication and readiness stay in the original start body.
    start = re.search(r"(?ms)^    fun start\(mode: Mode,.*?^    \}\n", baseline)
    if start is None:
        raise SystemExit("Missing ROOT startup baseline")
    expected_start = start.group(0)
    boot_start = expected_start.index("                    val bootPolicy = if (managed) buildString {\n")
    boot_end = expected_start.index("                    val bootError = runCatching {\n", boot_start)
    boot_block = expected_start[boot_start:boot_end]
    marker = boot_block.index("                    // Marker strings are inserted structurally")
    def boot_dedent(value):
        return "\n".join(line[16:] if line else line for line in value.split("\n"))
    policy = boot_dedent(boot_block[:marker]).replace("    val bootPolicy = if (managed) buildString {", "    return if (managed) buildString {", 1)
    templates = boot_dedent(boot_block[marker:]).replace("core.bundled", "bundled", 1)
    expected_boot = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.Gson\nimport com.google.gson.JsonArray\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.bg.root.RootInterfacePolicy.interfaceSelector\nimport com.niefigger.hub.database.DataStore\n\n/** Prepare boot-only policy and templates without publishing files or changing runtime state. */\ninternal fun RootDaemon.prepareRootBootPolicy(\n    managed: Boolean, mode: Mode, ipv6: Boolean,\n    internalInterfaces: Set<String>, ignoredInterfaces: () -> List<String>,\n): String? {\n" + policy + "}\n\ninternal data class RootBootTemplates(val core: String?, val daemon: JsonObject?)\n\ninternal fun prepareRootBootTemplates(\n    managed: Boolean, mode: Mode, bundled: Boolean, bootCore: String,\n    bootDaemon: JsonObject, gatewayDnsPort: Int?, gson: Gson,\n    withLogFile: (String) -> String, managedTunInbound: (JsonObject) -> JsonObject?,\n): RootBootTemplates {\n" + templates + "    return RootBootTemplates(templateCore, templateDaemon)\n}\n\nprivate fun strings(list: List<String>) = JsonArray().also { a -> list.forEach { a.add(it) } }\n"
    if sources.get(SOURCE + "bg/root/RootBootSnapshotPreparation.kt", "") != expected_boot:
        raise SystemExit("ROOT boot policy or template preparation changed")
    expected_start = expected_start[:boot_start] + "                    val bootPolicy = prepareRootBootPolicy(managed, mode, ipv6, internalInterfaces, ::ignoredInterfaces)\n                    val templates = prepareRootBootTemplates(managed, mode, core.bundled, bootCore,\n                        bootDaemon, gatewayDnsPort, gson, ::withLogFile, ::managedTunInbound)\n                    val templateCore = templates.core\n                    val templateDaemon = templates.daemon\n" + expected_start[boot_end:]
    apk_start = expected_start.index("        // Validate APK files, not copies under /data/adb which the app UID cannot stat.\n")
    apk_end = expected_start.index("\n        preparePrivateRuntime()?.let { return it }", apk_start)
    expected_start = expected_start[:apk_start] + "        validateRootApkLibraries(mode) { libDir }?.let { return it }\n" + expected_start[apk_end:]
    stage_start = expected_start.index("        val stage = File(NieFiggerHub.application.noBackupFilesDir, \"root-stage\").apply { mkdirs() }\n")
    stage_end = expected_start.index("\n        mark(\"install and validate configs\")", stage_start)
    stage_body = expected_start[stage_start:stage_end]
    expected_stage = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.NieFiggerHub\nimport com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.ktx.Logs\nimport java.io.File\n\n/** Stage and validate the live configuration only after prior-supervisor cleanup. */\ninternal fun RootDaemon.stageRootConfiguration(\n    mode: Mode, core: RootCore.Active, managed: Boolean, ipv6: Boolean,\n    stagedCorePath: String, tproxyPort: Int, effectiveConfig: String, baseConfig: String,\n    flowToken: String?, useMatcher: Boolean, daemonDownstreams: List<String>?,\n    dynamicDownstreams: DownstreamSnapshot?, serviceControl: JsonObject, gatewayDnsPort: Int?,\n    withLogFile: (String) -> String, mark: (String) -> Unit,\n): String? {\n" + "\n".join(line[4:] if line else line for line in stage_body.split("\n")) + "    return null\n}\n"
    expected_stage = apply_logging_root_imports(expected_stage, "bg/root/RootConfigurationStaging.kt")
    if sources.get(SOURCE + "bg/root/RootConfigurationStaging.kt", "") != expected_stage:
        raise SystemExit("ROOT configuration staging changed beyond reviewed extraction")
    expected_start = expected_start[:stage_start] + "        stageRootConfiguration(mode, core, managed, ipv6, stagedCorePath, tproxyPort,\n            effectiveConfig, baseConfig, flowToken, useMatcher, daemonDownstreams,\n            dynamicDownstreams, serviceControl, gatewayDnsPort, ::withLogFile, ::mark)?.let { return it }\n" + expected_start[stage_end:]
    launch_start = expected_start.index("        val command = if (monitorOnly) \"monitor\" else \"start\"\n")
    launch_end = expected_start.index("        if (!r.ok) {\n            shutdown()\n            return r.err.ifBlank { \"failed to launch asteriskd\" }\n", launch_start)
    launch_body = "\n".join(line[4:] if line else line for line in expected_start[launch_start:launch_end].split("\n")).replace("    val r = RootShell.run(", "    return RootShell.run(", 1)
    expected_launch = "package com.niefigger.hub.bg.root\n\n/** Native launch transport; the caller retains readiness, ownership and failure cleanup. */\ninternal fun RootDaemon.launchRootSupervisor(monitorOnly: Boolean, serviceHandoff: String?): RootShell.Result {\n" + launch_body + "}\n"
    if sources.get(SOURCE + "bg/root/RootSupervisorLaunch.kt", "") != expected_launch:
        raise SystemExit("ROOT native launch transport changed beyond reviewed extraction")
    expected_start = expected_start[:launch_start] + "        val r = launchRootSupervisor(monitorOnly, serviceHandoff)\n" + expected_start[launch_end:]
    ready_start = expected_start.index("        // Keep log-forward SU processes out of the readiness critical path.\n")
    ready_test = expected_start.index("            if (nativeHealth == RootHealth.RUNNING || waiting) {\n", ready_start) + len("            if (nativeHealth == RootHealth.RUNNING || waiting) {\n")
    ready_end = expected_start.index("            }\n            if (nativeHealth == RootHealth.FAILED || nativeHealth == RootHealth.CYCLE_FAILED) break\n", ready_test)
    failure_start = expected_start.index("        mark(\"readiness failed\")\n", ready_end)
    failure_end = len(expected_start) - len("    }\n")
    def ready_dedent(value):
        return "\n".join(line[4:] if line else line for line in value.split("\n"))
    ready_prefix = ready_dedent(expected_start[ready_start:ready_test]).replace("PHASE.find(st)", "phasePattern.find(st)", 1).replace("RootHealth.parse(statusResult, OWNER,", "RootHealth.parse(statusResult, owner,", 1)
    expected_readiness = "package com.niefigger.hub.bg.root\n\nimport android.os.SystemClock\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\n\ninternal sealed interface RootSupervisorReadiness {\n    data class Ready(val waiting: Boolean, val statusResult: JsonObject?) : RootSupervisorReadiness\n    data class Failed(val last: String) : RootSupervisorReadiness\n}\n\n/** Synchronous polling only; the caller retains readiness side effects and failure cleanup. */\ninternal fun RootDaemon.awaitRootSupervisorReadiness(\n    mode: Mode, monitorOnly: Boolean, serviceHandoff: String?,\n    serviceControl: JsonObject, fullServiceCycle: Boolean, owner: String, phasePattern: Regex,\n    parseControlResult: (String, String) -> JsonObject?, alive: () -> Boolean,\n): RootSupervisorReadiness {\n" + ready_prefix + "            return RootSupervisorReadiness.Ready(waiting, statusResult)\n" + ready_dedent(expected_start[ready_end:failure_start]) + "    return RootSupervisorReadiness.Failed(last)\n}\n"
    if sources.get(SOURCE + "bg/root/RootSupervisorReadiness.kt", "") != expected_readiness:
        raise SystemExit("ROOT readiness polling changed beyond reviewed extraction")
    failure_body = "\n".join("        " + line if line else line for line in expected_start[failure_start:failure_end].split("\n"))
    expected_start = expected_start[:ready_start] + "        when (val readiness = awaitRootSupervisorReadiness(mode, monitorOnly, serviceHandoff,\n            serviceControl, fullServiceCycle, OWNER, PHASE, ::parseControlResult, ::alive)) {\n            is RootSupervisorReadiness.Ready -> {\n                val waiting = readiness.waiting\n                val statusResult = readiness.statusResult\n" + expected_start[ready_test:ready_end] + "            }\n            is RootSupervisorReadiness.Failed -> {\n                val last = readiness.last\n" + failure_body + "            }\n        }\n" + expected_start[failure_end:]
    publication_start = expected_start.index("                hotTetherServiceControl = serviceControl.get(\"enabled\")?.asBoolean == true\n")
    publication_end = expected_start.index("                return null\n            }\n            is RootSupervisorReadiness.Failed", publication_start)
    publication_body = expected_start[publication_start:publication_end]
    expected_publication = "    /** Publish only after readiness, forwarding verification and optional boot snapshot. */\n    private fun publishStartedSession(\n        mode: Mode, managed: Boolean, ipv6: Boolean, daemonDownstreams: List<String>?,\n        dynamicDownstreams: DownstreamSnapshot?, serviceControl: JsonObject,\n        bootEnabled: Boolean, gatewayDnsPort: Int?, waiting: Boolean, statusResult: JsonObject?,\n    ) {\n" + "\n".join(line[8:] if line else line for line in publication_body.split("\n")) + "    }\n\n"
    if sources[path].count(expected_publication) != 1 or expected_publication + "    /** the daemon, the core and the helpers must not fight over a port */\n" not in sources[path]:
        raise SystemExit("ROOT started-state publication or worker ordering changed")
    expected_start = expected_start[:publication_start] + "                publishStartedSession(mode, managed, ipv6, daemonDownstreams, dynamicDownstreams,\n                    serviceControl, bootEnabled, gatewayDnsPort, waiting, statusResult)\n" + expected_start[publication_end:]
    expected_start = expected_start.replace("com.niefigger.hub.ktx.LogRedactor", "com.niefigger.hub.util.logging.LogRedactor")
    if expected_start not in sources[path]:
        raise SystemExit("ROOT transform activation/startup changed beyond reviewed boot, admission, staging, launch, readiness and state publication extraction")
    boot_path = SOURCE + "bg/root/RootBoot.kt"
    expected_boot_source = apply_logging_root_imports(git("show", "51ea9231f96562f3401020fcde1f30d9806182a9:" + boot_path), "bg/root/RootBoot.kt")
    if sources.get(boot_path, "") != expected_boot_source:
        raise SystemExit("ROOT boot publication/monitor transaction changed")
    print("Root config transforms verified: local route exclusions, private SOCKS admission, exact boot preparation and startup/publication")



def verify_root_supervisor_config(sources):
    """Preserve the complete schema builder, lazy inputs and public facade."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "db60694c2375453a3de03b1d83f1ad27fb493141:" + path)
    daemon = sources[path]
    def dedent(value):
        return "\n".join(line[4:] for line in value.rstrip().splitlines())
    def original(pattern):
        match = re.search(pattern, baseline)
        if match is None:
            raise SystemExit("Missing supervisor config checkpoint: " + pattern)
        return dedent(match.group(0))
    moved = original(r"(?ms)^    fun buildConfig\(mode: Mode,[^\n]*\{\n.*?^    \}\n")
    moved = moved.replace("fun buildConfig(mode: Mode, corePath: String, tproxyPort: Int, ipv6: Boolean, singBoxConfig: String, flowToken: String? = null, matcher: Boolean = false, downstreams: List<String>? = null, downstreamIpv6: List<String> = emptyList(), serviceControl: JsonObject = ServiceControl.toJson(), tetherDnsHijack: Boolean = false, gatewayDnsPort: Int? = null): String", "internal fun RootDaemon.buildSupervisorConfig(mode: Mode, corePath: String, tproxyPort: Int, ipv6: Boolean, singBoxConfig: String, flowToken: String?, matcher: Boolean, downstreams: List<String>?, downstreamIpv6: List<String>, serviceControl: JsonObject, tetherDnsHijack: Boolean, gatewayDnsPort: Int?, schema: Int, owner: String, gson: Gson, matcherPath: () -> String, ignoredInterfaces: () -> List<String>, tunInterfacesFromConfig: (String) -> List<String>): String", 1)
    for old, new in (("addProperty(\"schemaVersion\", SCHEMA)", "addProperty(\"schemaVersion\", schema)"), ("addProperty(\"owner\", OWNER)", "addProperty(\"owner\", owner)"), ("matcherBinary.absolutePath", "matcherPath()")):
        moved = moved.replace(old, new, 1)
    cidrs = original(r"(?ms)^    private val DEFAULT_BYPASS_CIDRS = listOf\(\n.*?^    \)\n")
    strings = original(r"(?m)^    private fun strings\(list: List<String>\).*\n")
    ints = original(r"(?m)^    private fun ints\(list: List<Int>\).*\n")
    expected = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.Gson\nimport com.google.gson.JsonArray\nimport com.google.gson.JsonNull\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.bg.root.RootDaemon.TUN_DEVICE\nimport com.niefigger.hub.bg.root.RootDaemon.HEV_TUN_DEVICE\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.ktx.Logs\n\n/** Native supervisor schema serialization. Runtime ownership and lazy private inputs stay in RootDaemon. */\n" + moved + "\n\n" + cidrs + "\n\n" + strings + "\n" + ints + "\n"
    expected = apply_logging_root_imports(expected, "bg/root/RootSupervisorConfig.kt")
    if sources.get(SOURCE + "bg/root/RootSupervisorConfig.kt", "") != expected:
        raise SystemExit("ROOT supervisor schema serialization changed")
    if "    fun buildConfig(mode: Mode, corePath: String, tproxyPort: Int, ipv6: Boolean, singBoxConfig: String, flowToken: String? = null, matcher: Boolean = false, downstreams: List<String>? = null, downstreamIpv6: List<String> = emptyList(), serviceControl: JsonObject = ServiceControl.toJson(), tetherDnsHijack: Boolean = false, gatewayDnsPort: Int? = null): String =\n        buildSupervisorConfig(mode, corePath, tproxyPort, ipv6, singBoxConfig, flowToken, matcher,\n            downstreams, downstreamIpv6, serviceControl, tetherDnsHijack, gatewayDnsPort, SCHEMA, OWNER, gson,\n            { matcherBinary.absolutePath }, ::ignoredInterfaces, ::tunInterfacesFromConfig)\n" not in daemon:
        raise SystemExit("ROOT supervisor config facade or lazy inputs changed")
    if "    private val DEFAULT_BYPASS_CIDRS" in daemon or "    private fun ints(" in daemon:
        raise SystemExit("Duplicate supervisor config helper")
    print("Root supervisor config verified: schema fields/order, CIDRs, native helpers and lazy inputs")



def verify_root_native_control(sources):
    """Preserve envelope parsing and shell transport without changing the lifecycle."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "6a4a675256658264161ed3da9d55a6faace1a557:" + path)
    daemon = sources[path]
    def original(pattern):
        match = re.search(pattern, baseline)
        if match is None:
            raise SystemExit("Missing native control checkpoint: " + pattern)
        return "\n".join(line[4:] for line in match.group(0).rstrip().splitlines())
    parser = original(r"(?ms)^    private fun parseControlResult\(raw: String, command: String\): JsonObject\? = runCatching \{\n.*?^    \}\.getOrNull\(\)\n")
    parser = parser.replace("private fun parseControlResult(raw: String, command: String): JsonObject?", "internal fun parseRootControlResult(raw: String, command: String): JsonObject?", 1)
    if sources.get(SOURCE + "bg/root/RootControlProtocol.kt", "") != "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\n\n/** Decode the existing native protocol envelope without interpreting health or ownership. */\n" + parser + "\n":
        raise SystemExit("ROOT protocol envelope parsing changed")
    status = original(r"(?m)^    fun status\(\): String = .+\n").replace("fun status(): String", "internal fun rootNativeStatus(controlBinary: File): String", 1)
    control = original(r"(?ms)^    private fun control\(command: String, timeout: Long, telemetry: Boolean = false\): JsonObject\? \{\n.*?^    \}\n")
    control = control.replace("private fun control(command: String, timeout: Long, telemetry: Boolean = false): JsonObject?", "internal fun rootNativeControl(controlBinary: File, command: String, timeout: Long, telemetry: Boolean): JsonObject?", 1)
    control = control.replace("parseControlResult(response.out, command)", "parseRootControlResult(response.out, command)", 1)
    if sources.get(SOURCE + "bg/root/RootNativeControl.kt", "") != "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport java.io.File\n\n/** Native command transport; lifecycle ordering and synchronization remain in RootDaemon. */\n" + status + "\n\n" + control + "\n":
        raise SystemExit("ROOT native shell transport changed")
    for forwarding in ("    fun status(): String = rootNativeStatus(controlBinary)\n", "    private fun control(command: String, timeout: Long, telemetry: Boolean = false): JsonObject? =\n        rootNativeControl(controlBinary, command, timeout, telemetry)\n", "    private fun parseControlResult(raw: String, command: String): JsonObject? = parseRootControlResult(raw, command)\n"):
        if forwarding not in daemon:
            raise SystemExit("ROOT native control forwarding changed")
    print("Root native control verified: protocol envelope, request matching, shell path and exit codes")



def verify_root_native_queries(sources):
    """Preserve native health, PID ownership and cleanup evidence reads."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "f51914580201d444ff43c47ca0116f78c3377a38:" + path)
    bodies = []
    patterns = {
        "line": r" = .+\n",
        "catch": r" = runCatching \{\n.*?^    \}\.getOrNull\(\)\n",
        "multi": r" =\n.*?(?=\n\n)",
        "block": r" \{\n.*?^    \}\n",
    }
    for signature, moved_signature, forwarding, kind in (
        ("internal fun health(): RootHealth", "internal fun readRootHealth(owner: String, control: (String, Long, Boolean) -> JsonObject?): RootHealth", "    internal fun health(): RootHealth = readRootHealth(OWNER, ::control)\n", "line"),
        ("internal fun recoveryCorePid(pid: Int, mode: String): Int?", "internal fun readRootRecoveryCorePid(pid: Int, mode: String, owner: String, control: (String, Long, Boolean) -> JsonObject?): Int?", "    internal fun recoveryCorePid(pid: Int, mode: String): Int? = readRootRecoveryCorePid(pid, mode, OWNER, ::control)\n", "catch"),
        ("internal fun sessionHealth(pid: Int, mode: String): RootHealth", "internal fun readRootSessionHealth(pid: Int, mode: String, owner: String, control: (String, Long, Boolean) -> JsonObject?): RootHealth", "    internal fun sessionHealth(pid: Int, mode: String): RootHealth = readRootSessionHealth(pid, mode, OWNER, ::control)\n", "multi"),
        ("internal fun memoryCoreProcess(): RootMemoryPolicy.Process?", "internal fun readRootMemoryCoreProcess(owner: String, control: (String, Long, Boolean) -> JsonObject?): RootMemoryPolicy.Process?", "    internal fun memoryCoreProcess(): RootMemoryPolicy.Process? = readRootMemoryCoreProcess(OWNER, ::control)\n", "multi"),
        ("fun phase(): String?", "internal fun readRootPhase(owner: String, control: (String, Long, Boolean) -> JsonObject?): String?", "    fun phase(): String? = readRootPhase(OWNER, ::control)\n", "catch"),
        ("internal fun cleanupEvidence(file: String = statePath): RootCleanupEvidence", "internal fun readRootCleanupEvidence(file: String, owner: String): RootCleanupEvidence", "    internal fun cleanupEvidence(file: String = statePath): RootCleanupEvidence = readRootCleanupEvidence(file, OWNER)\n", "block"),
        ("internal fun ownedSupervisorPid(bootOnly: Boolean = false): Int?", "internal fun RootDaemon.readOwnedSupervisorPid(bootOnly: Boolean, owner: String, control: (String, Long, Boolean) -> JsonObject?): Int?", "    internal fun ownedSupervisorPid(bootOnly: Boolean = false): Int? = readOwnedSupervisorPid(bootOnly, OWNER, ::control)\n", "catch"),
    ):
        # DOTALL only for multi-line bodies; single-line expression must not eat following methods.
        flags = re.M if kind == "line" else re.M | re.S
        match = re.search(r"^    " + re.escape(signature) + patterns[kind], baseline, flags)
        if match is None:
            raise SystemExit("Missing ROOT native query checkpoint: " + signature)
        moved = "\n".join(line[4:] for line in match.group(0).rstrip().splitlines()).replace(signature, moved_signature, 1)
        for old, new in (("OWNER", "owner"), ("telemetry = true", "true"), ("control(\"status\", 5000)", "control(\"status\", 5000, false)")):
            moved = moved.replace(old, new)
        bodies.append(moved)
        if forwarding not in sources[path]:
            raise SystemExit("ROOT native query forwarding changed: " + signature)
    expected = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\n\n/** Native read-only queries; the existing RootDaemon owns all lifecycle transitions and locks. */\n" + "\n\n".join(bodies) + "\n"
    if sources.get(SOURCE + "bg/root/RootNativeQueries.kt", "") != expected:
        raise SystemExit("ROOT native query semantics changed")
    print("Root native queries verified: health, phase, recovery PID, memory, ownership and cleanup evidence")



def verify_root_diagnostic_workers(sources):
    """Worker extraction must preserve RootDaemon's original monitor and thread lifetime."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "f09e5c04ca02a502ed2951072e71498d71a95ea9:" + path)
    for field, thread, filename, signature, header, forwarding in (
        ("tunDiagnostics", "root-tun-diagnostics", "RootTunDiagnosticsWorker.kt", "internal fun createRootTunDiagnostics(names: List<String>, ipv6: Boolean, isCurrent: (Thread) -> Boolean): Thread =", "package com.niefigger.hub.bg.root\n\nimport com.niefigger.hub.bg.root.RootDaemon.TUN_DEVICE\nimport com.niefigger.hub.ktx.Logs\n\n/** Build the existing bounded diagnostic worker; RootDaemon retains its thread handle. */\n", "        tunDiagnostics = createRootTunDiagnostics(names, ipv6) { tunDiagnostics === it }\n"),
        ("tailer", "root-log-forward", "RootLogForwardWorker.kt", "internal fun createRootLogForwarder(files: List<String>, wakeup: RootLogWakeup, isCurrent: (Thread) -> Boolean): Thread =", "package com.niefigger.hub.bg.root\n\nimport com.niefigger.hub.ktx.Logs\nimport libcore.Libcore\n\n/** Build the existing native log reader; RootDaemon retains its thread and observer handles. */\n", "        tailer = createRootLogForwarder(files, wakeup) { tailer === it }\n"),
    ):
        start = baseline.index("        " + field + " = Thread({\n")
        marker = '        }, "' + thread + '").apply { isDaemon = true }\n'
        stop = baseline.index(marker, start) + len(marker)
        original = baseline[start:stop]
        moved = "\n".join(line[4:] for line in original.rstrip().splitlines())
        moved = moved.replace("    " + field + " = Thread({", "    Thread({", 1)
        moved = moved.replace(field + " === self", "isCurrent(self)", 1)
        moved = moved.replace("com.niefigger.hub.ktx.LogRedactor", "com.niefigger.hub.util.logging.LogRedactor")
        if sources.get(SOURCE + "bg/root/" + filename, "") != apply_logging_root_b2(header + signature + "\n" + moved + "\n", "bg/root/" + filename):
            raise SystemExit("ROOT diagnostic worker changed: " + filename)
        baseline = baseline.replace(original, forwarding, 1)
    expected = baseline.replace("import libcore.Libcore\n", "", 1)
    # Compare only the worker ownership region; future lifecycle extraction is independent.
    start_marker = "    @Volatile private var tailer: Thread? = null"
    end_marker = "    /**\n     * Writes the configs"
    def owner_region(source):
        start = source.index(start_marker)
        return source[start:source.index(end_marker, start)]
    if owner_region(sources[path]) != owner_region(expected):
        raise SystemExit("ROOT diagnostic thread ownership/start/stop ordering changed")
    print("Root diagnostic workers verified: original worker bodies, volatile handles and synchronized lifetime")



def verify_root_diagnostics_checkpoint(sources):
    """Reader, event wakeup and redaction must stay unchanged at the worker checkpoint."""
    for filename in ("bg/root/RootLogReader.kt", "bg/root/RootLogWakeup.kt",
                     "bg/root/RootIdlePolling.kt", "ktx/LogRedactor.kt"):
        path = SOURCE + filename
        baseline = git("show", "f09e5c04ca02a502ed2951072e71498d71a95ea9:" + path)
        if filename == "ktx/LogRedactor.kt":
            path = SOURCE + "util/logging/LogRedactor.kt"
            baseline = baseline.replace("package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.logging\n", 1)
        if sources.get(path) != baseline:
            raise SystemExit("ROOT diagnostics dependency changed; review reader/wakeup/redaction contract: " + filename)
    print("Root diagnostics checkpoint verified: unchanged reader, wakeup, idle polling and redaction")



def verify_root_downstream_discovery(sources):
    """Preserve read-only discovery, reliable/empty results and original state owner."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "784ad968c030cc3c21e17b27c5b2b3760319622a:" + path)
    match = re.search(r"(?ms)^    internal fun resolveDownstreams\(\n.*?^    \}\n", baseline)
    if match is None:
        raise SystemExit("Missing downstream discovery checkpoint")
    moved = "\n".join(line[4:] for line in match.group(0).rstrip().splitlines())
    moved = moved.replace("internal fun resolveDownstreams(\n    mode: Mode, requireReliable: Boolean = false, ipv6: Boolean = false,\n    allowIdleFastPath: Boolean = false,\n    allowStartupEmptyFastPath: Boolean = false,\n): DownstreamSnapshot?", "internal fun RootDaemon.discoverRootDownstreams(\n    mode: Mode, requireReliable: Boolean, ipv6: Boolean,\n    allowIdleFastPath: Boolean, allowStartupEmptyFastPath: Boolean,\n    internalInterfaces: Set<String>, ignoredInterfaces: () -> List<String>,\n): DownstreamSnapshot?", 1)
    expected_discovery = apply_logging_root_imports("package com.niefigger.hub.bg.root\n\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.ktx.Logs\n\n/** Read-only downstream discovery. Applied state and refresh transactions remain in RootDaemon. */\n" + moved + "\n", "bg/root/RootDownstreamDiscovery.kt")
    if sources.get(SOURCE + "bg/root/RootDownstreamDiscovery.kt", "") != expected_discovery:
        raise SystemExit("ROOT downstream discovery changed beyond reviewed extraction")
    expected = baseline.replace(match.group(0), "    internal fun resolveDownstreams(\n        mode: Mode, requireReliable: Boolean = false, ipv6: Boolean = false,\n        allowIdleFastPath: Boolean = false,\n        allowStartupEmptyFastPath: Boolean = false,\n    ): DownstreamSnapshot? =\n        discoverRootDownstreams(mode, requireReliable, ipv6, allowIdleFastPath, allowStartupEmptyFastPath,\n            internalInterfaces, ::ignoredInterfaces)\n", 1)
    def discovery_region(source):
        start = source.index("    internal data class DownstreamSnapshot(")
        end = source.index("    // The native mailbox", start)
        return source[start:end]
    if discovery_region(sources[path]) != discovery_region(expected):
        raise SystemExit("ROOT downstream snapshot or discovery facade changed")
    print("Root downstream discovery verified: original route/link/IPv6 reads, reliability semantics and unchanged owner")



def verify_root_tether_mailbox(sources):
    """Keep mailbox transport inside the original synchronized admission/publication boundary."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "4106deacf76fce791f071935a0b297a44f944120:" + path)
    start = baseline.index("        val token = newFlowToken()", baseline.index("    internal fun tryRefreshTether("))
    end = baseline.index("\n    }\n", start)
    original = baseline[start:end]
    body = "\n".join(line[4:] for line in original.splitlines())
    for old, new in (("    val token = newFlowToken()\n", ""), ("control(\"status\", 5000, telemetry = true)", "control(\"status\", 5000, true)"), ("                appliedDownstreams = observed\n                Logs.i(\"ROOT ${mode.wire}: downstream rules refreshed without restarting core\")", "                onApplied()"), ("RootHealth.parse(status, OWNER, pid, mode.wire)", "RootHealth.parse(status, owner, pid, mode.wire)"), ("if (hotTetherServiceControl) 500L else 250L", "if (serviceControlEnabled()) 500L else 250L")):
        body = body.replace(old, new, 1)
    expected = "package com.niefigger.hub.bg.root\n\nimport android.os.SystemClock\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.bg.root.RootDaemon.TetherRefreshResult\n\n/** Execute the mailbox while the caller retains RootDaemon's existing monitor. */\ninternal fun RootDaemon.executeRootTetherMailbox(\n    mode: Mode, pid: Int, cycle: List<String>, entries: List<String>,\n    failure: TetherRefreshResult, owner: String, token: String,\n    control: (String, Long, Boolean) -> JsonObject?, serviceControlEnabled: () -> Boolean,\n    onApplied: () -> Unit,\n): TetherRefreshResult {\n" + body + "\n}\n"
    if sources.get(SOURCE + "bg/root/RootTetherMailbox.kt", "") != expected:
        raise SystemExit("ROOT tether mailbox changed beyond reviewed extraction")
    expected_owner = baseline.replace(original, "        return executeRootTetherMailbox(mode, pid, cycle, entries, failure, OWNER, newFlowToken(),\n            ::control, { hotTetherServiceControl }) {\n            appliedDownstreams = observed\n            Logs.i(\"ROOT ${mode.wire}: downstream rules refreshed without restarting core\")\n        }", 1)
    def mailbox_region(source):
        start = source.index("    // The native mailbox")
        end = source.index("    internal fun isRunning()", start)
        return source[start:end]
    if mailbox_region(sources[path]) != mailbox_region(expected_owner):
        raise SystemExit("ROOT tether admission, synchronized publication or runtime fields changed")
    print("Root tether mailbox verified: unchanged admission, nonce-bound ACK, cleanup and state publication")



def verify_root_tether_reconciliation(sources):
    """Preserve app-owned rule repair and cleanup under existing session admission."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "99cf9dbce0cbdafde729af041fcb9699218bef45:" + path)
    method = baseline.index("    internal fun reconcileTetherRules(")
    start = baseline.index("        if (applied.blockIpv6) {", method)
    end = baseline.index("\n    }\n", start)
    original = baseline[start:end]
    clear = re.search(r"(?ms)^    private fun clearAppTetherRules\(\): Boolean \{\n.*?^    \}\n", baseline)
    if clear is None:
        raise SystemExit("Missing app tether cleanup checkpoint")
    def dedent(value):
        return "\n".join(line[4:] for line in value.rstrip().splitlines())
    expected = "package com.niefigger.hub.bg.root\n\nimport com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot\nimport com.niefigger.hub.ktx.Logs\n\n/** App-owned tether rules. Caller retains the original session monitor and ownership checks. */\ninternal fun reconcileRootTetherRules(applied: DownstreamSnapshot, observed: DownstreamSnapshot?, repairForward: Boolean) {\n" + dedent(original) + "\n}\n\n"
    expected += dedent(clear.group(0)).replace("private fun clearAppTetherRules()", "internal fun clearRootTetherRules()", 1) + "\n"
    expected = apply_logging_root_imports(expected, "bg/root/RootTetherReconciliation.kt")
    if sources.get(SOURCE + "bg/root/RootTetherReconciliation.kt", "") != expected:
        raise SystemExit("ROOT tether reconciliation or dual cleanup changed")
    expected_owner = baseline.replace(original, "        reconcileRootTetherRules(applied, observed, repairForward)", 1)
    def reconciliation_region(source):
        start = source.index("    // Use the same lock as shutdown")
        end = source.index("    private fun managedTunInbound", start)
        return source[start:end]
    if reconciliation_region(sources[path]) != reconciliation_region(expected_owner):
        raise SystemExit("ROOT tether repair admission or monitor changed")
    if "    private fun clearAppTetherRules(): Boolean = clearRootTetherRules()\n" not in sources[path]:
        raise SystemExit("ROOT tether cleanup forwarding changed")
    for name in ("RootTunForwarding.kt", "RootTetherIpv6Guard.kt"):
        dependency = SOURCE + "bg/root/" + name
        expected_dependency = apply_logging_root_b3(git("show", "99cf9dbce0cbdafde729af041fcb9699218bef45:" + dependency), "bg/root/" + name)
        if sources.get(dependency) != expected_dependency:
            raise SystemExit("ROOT tether rule implementation changed: " + name)
    print("Root tether reconciliation verified: fresh owned-session admission, original repair order and both cleanup attempts")



def verify_root_boot_read_boundary(sources):
    """Keep autonomous-session proofs and adoption publication equivalent."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "9a1848a5996b70be65e19bbf0ac73b8b97312f37:" + path)
    expected_owner = baseline
    bodies = []
    for signature, moved_signature, forwarding, replacements in (
        ("internal fun bootSnapshotRevision(profileId: Long): String?", "internal fun readRootBootSnapshotRevision(profileId: Long): String?", "    internal fun bootSnapshotRevision(profileId: Long): String? = readRootBootSnapshotRevision(profileId)\n", ()),
        ("internal fun bootSession(profileId: Long): BootSession?", "internal fun RootDaemon.readRootBootSession(profileId: Long, owner: String, control: (String, Long, Boolean) -> JsonObject?): BootSession?", "    internal fun bootSession(profileId: Long): BootSession? = readRootBootSession(profileId, OWNER, ::control)\n", (("OWNER", "owner"), ("control(\"status\", 5000, telemetry = true)", "control(\"status\", 5000, true)"),)),
        ("private fun adoptedGeneralUnderlay(live: BootSession, daemon: com.google.gson.JsonObject): Boolean", "internal fun RootDaemon.readAdoptedGeneralUnderlay(live: BootSession, daemon: com.google.gson.JsonObject): Boolean", "    private fun adoptedGeneralUnderlay(live: BootSession, daemon: com.google.gson.JsonObject): Boolean = readAdoptedGeneralUnderlay(live, daemon)\n", ()),
    ):
        match = re.search(r"(?ms)^    " + re.escape(signature) + r" = runCatching \{\n.*?^    \}\.getOr(?:Null\(\)|Default\(false\))\n", baseline)
        if match is None:
            raise SystemExit("Missing ROOT boot read checkpoint: " + signature)
        moved = "\n".join(line[4:] for line in match.group(0).rstrip().splitlines()).replace(signature, moved_signature, 1)
        for old, new in replacements:
            moved = moved.replace(old, new)
        bodies.append(moved)
        expected_owner = expected_owner.replace(match.group(0), forwarding, 1)
    expected = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.BootSession\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.database.DataStore\nimport java.io.File\n\n/** Read-only autonomous boot verification; adoption and state publication remain in RootDaemon. */\n" + "\n\n".join(bodies) + "\n"
    if sources.get(SOURCE + "bg/root/RootBootSessionQueries.kt", "") != expected:
        raise SystemExit("ROOT boot session verification changed")
    preparation_start = expected_owner.index("        val config = RootShell.read(\"cat ${RootShell.q(live.configPath)}\", timeoutMs = 3000)\n")
    preparation_end = expected_owner.index("        hotTetherEnabled = false\n", preparation_start)
    preparation_body = expected_owner[preparation_start:preparation_end]
    expected_preparation = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.BootSession\nimport com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\n\ninternal data class PreparedRootBootAdoption(val session: BootSession, val downstreams: DownstreamSnapshot?)\n\n/** Called synchronously after monitor quiescence and session revalidation, under RootDaemon's monitor. */\ninternal fun RootDaemon.prepareRootBootAdoption(\n    live: BootSession, managed: Boolean,\n    adoptedGeneralUnderlay: (BootSession, JsonObject) -> Boolean,\n): PreparedRootBootAdoption? {\n" + "\n".join(line[4:] if line else line for line in preparation_body.split("\n")) + "    return PreparedRootBootAdoption(adopted, initial)\n}\n"
    if sources.get(SOURCE + "bg/root/RootBootAdoptionPreparation.kt", "") != expected_preparation:
        raise SystemExit("ROOT boot adoption preparation changed")
    expected_owner = expected_owner[:preparation_start] + "        val prepared = prepareRootBootAdoption(live, managed, ::adoptedGeneralUnderlay) ?: return null\n        val adopted = prepared.session\n        val initial = prepared.downstreams\n" + expected_owner[preparation_end:]
    def boot_region(source):
        start = source.index("    internal data class BootSession(")
        end = source.index("    // Read-only PID hint", start)
        return source[start:end]
    if boot_region(sources[path]) != boot_region(expected_owner):
        raise SystemExit("ROOT boot adoption or query facade changed")
    print("Root boot reads verified: revision, owner/cmdline, bundled executable, exact preparation and unchanged adoption publication")


def verify_root_boot_lifecycle_checkpoint(sources):
    """Preserve the reviewed boot entry points and revision dependencies until deliberately refactored."""
    checkpoint = "b992f2700bae218495406478e3e7857445b4dc00"
    for relative in (
        "BootReceiver.kt",
        "bg/RootService.kt",
        "bg/proto/RootProxyInstance.kt",
        "bg/ServiceSessionLifecycle.kt",
        "bg/root/RootBootInputs.kt",
        "bg/root/RootBootAdoptionPolicy.kt",
    ):
        path = SOURCE + relative
        expected = git("show", checkpoint + ":" + path)
        if relative == "bg/proto/RootProxyInstance.kt":
            expected = reconstruct_root_proxy_recovery(expected, sources)
        expected = reconstruct_order_only_dao(expected, path)
        expected = apply_coroutine_lifecycle_imports(expected, relative)
        expected = apply_logging_service_c1(expected, relative)
        expected = apply_logging_service_c2(expected, relative)
        expected = apply_logging_wildcard_d2(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        if sources.get(path, "") != expected:
            raise SystemExit("ROOT boot lifecycle dependency changed beyond checkpoint: " + relative)
    print("Root boot lifecycle checkpoint verified: receiver, service adoption callers and revision/policy dependencies")


def verify_root_daemon_lifecycle_checkpoint(sources):
    """Keep the unextracted lifecycle boundaries exact until each reviewed move."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    checkpoint = git("show", "59d3e3a7c6cba4d5b68d4559c333707430218c19:" + path)
    def region(source, begin, end=None):
        start = source.index(begin)
        return source[start:source.index(end, start)] if end is not None else source[start:]
    apk_block = region(checkpoint, "        // Validate APK files, not copies under /data/adb which the app UID cannot stat.\n", "\n        preparePrivateRuntime()?.let { return it }")
    port_block = region(checkpoint, "    private fun portConflict(mode: Mode): String? {\n", "    private val controlBinary")
    def dedent_admission(value):
        return "\n".join(line[4:] if line else line for line in value.split("\n"))
    apk_body = dedent_admission(apk_block).replace("File(libDir,", "File(libDir(),")
    port_body = dedent_admission(port_block).replace("private fun portConflict(mode: Mode): String?", "internal fun rootPortConflict(mode: Mode): String?", 1).rstrip() + "\n"
    expected_admission = "package com.niefigger.hub.bg.root\n\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\nimport com.niefigger.hub.database.DataStore\nimport java.io.File\n\n/** Read-only startup admission; no process or runtime ownership changes. */\ninternal fun validateRootApkLibraries(mode: Mode, libDir: () -> String): String? {\n" + apk_body + "    return null\n}\n\n" + port_body
    if sources.get(SOURCE + "bg/root/RootStartupAdmission.kt", "") != expected_admission:
        raise SystemExit("ROOT startup admission changed beyond reviewed extraction")
    if region(sources[path], "    private fun portConflict(", "    private val controlBinary") != "    private fun portConflict(mode: Mode): String? = rootPortConflict(mode)\n\n":
        raise SystemExit("ROOT port admission facade changed")
    for label, begin, end in (
        ("native absence probe", "    private fun alive()", "    private fun control("),
        ("private runtime preparation", "    internal fun preparePrivateRuntime()", "    @Synchronized\n    private fun shutdownVerified("),
    ):
        if region(sources[path], begin, end) != region(checkpoint, begin, end):
            raise SystemExit("ROOT lifecycle checkpoint changed: " + label)
    shutdown_tail = region(checkpoint, "    @Synchronized\n    private fun shutdownVerified(")
    shutdown_start = shutdown_tail.index("        val evidencePath = statePath\n")
    shutdown_end = shutdown_tail.index("    }\n\n    /** Read-only discovery of a live process independent of profile/snapshot freshness.", shutdown_start)
    shutdown_body = "\n".join(line[4:] if line else line for line in shutdown_tail[shutdown_start:shutdown_end].split("\n")).replace("!= OWNER", "!= owner")
    expected_shutdown = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.ktx.Logs\n\n/** Called synchronously under RootDaemon's shutdown monitor, after boot fencing and worker teardown. */\ninternal fun RootDaemon.verifyRootSupervisorShutdown(\n    forStartup: Boolean, bootOnly: Boolean, expectedSupervisorPid: Int?,\n    expectedMode: String?, handoff: ((JsonObject) -> Unit)?, owner: String,\n    control: (String, Long) -> JsonObject?, clearAppTetherRules: () -> Boolean,\n): Boolean {\n" + shutdown_body + "}\n"
    if sources.get(SOURCE + "bg/root/RootVerifiedShutdown.kt", "") != apply_logging_root_b2(expected_shutdown, "bg/root/RootVerifiedShutdown.kt"):
        raise SystemExit("ROOT verified native shutdown changed beyond reviewed extraction")
    expected_tail = shutdown_tail[:shutdown_start] + "        return verifyRootSupervisorShutdown(forStartup, bootOnly, expectedSupervisorPid,\n            expectedMode, handoff, OWNER, { command, timeout -> control(command, timeout) }, ::clearAppTetherRules)\n" + shutdown_tail[shutdown_end:]
    retry_start = expected_tail.index("        val pid = expectedPid ?: ownedSupervisorPid(bootOnly)\n", expected_tail.index("    private fun shutdownWithRetry("))
    retry_end = expected_tail.index("    }\n\n    /** User-confirmed recovery, with no dependency on selected profile or boot revision. */", retry_start)
    retry_body = "\n".join(line[4:] if line else line for line in expected_tail[retry_start:retry_end].split("\n"))
    old_attempt = "    fun attempt(): Boolean = runCatching {\n        shutdownVerified(monitorAlreadyQuiesced = true, bootOnly = bootOnly,\n            expectedSupervisorPid = pid, expectedMode = expectedMode, handoff = handoff)\n    }.getOrElse { Logs.w(it); false }\n"
    if retry_body.count(old_attempt) != 1:
        raise SystemExit("Missing ROOT retry attempt checkpoint")
    expected_retry = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.ktx.Logs\n\n/** Bounded retry under the caller's existing shutdown monitor, after boot fencing. */\ninternal fun RootDaemon.retryRootSupervisorShutdown(\n    bootOnly: Boolean, expectedPid: Int?, control: (String, Long) -> JsonObject?,\n    shutdown: (Int?) -> Boolean,\n): Boolean {\n" + retry_body.replace(old_attempt, "    fun attempt(): Boolean = runCatching {\n        shutdown(pid)\n    }.getOrElse { Logs.w(it); false }\n", 1) + "}\n"
    if sources.get(SOURCE + "bg/root/RootShutdownRetry.kt", "") != apply_logging_root_b2(expected_retry, "bg/root/RootShutdownRetry.kt"):
        raise SystemExit("ROOT bounded shutdown retry changed beyond reviewed extraction")
    expected_tail = expected_tail[:retry_start] + "        return retryRootSupervisorShutdown(bootOnly, expectedPid, { command, timeout -> control(command, timeout) }) { pid ->\n            shutdownVerified(monitorAlreadyQuiesced = true, bootOnly = bootOnly,\n                expectedSupervisorPid = pid, expectedMode = expectedMode, handoff = handoff)\n        }\n" + expected_tail[retry_end:]
    for relative in ("bg/root/RootShutdownHandoff.kt", "bg/root/RootShutdownPolicy.kt"):
        policy_path = SOURCE + relative
        if sources.get(policy_path, "") != git("show", "59d3e3a7c6cba4d5b68d4559c333707430218c19:" + policy_path):
            raise SystemExit("ROOT shutdown policy/handoff changed beyond checkpoint: " + relative)
    pending_start = expected_tail.index("        if (before.get(\"code\")?.asString != \"ok\") return failed\n", expected_tail.index("    internal fun stopPendingBoot()"))
    pending_end = expected_tail.index("        var waiting: Boolean? = null\n", pending_start)
    pending_body = "\n".join(line[4:] if line else line for line in expected_tail[pending_start:pending_end].split("\n")).replace("return failed", "return null").replace("!= OWNER", "!= owner")
    expected_pending = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.bg.root.RootDaemon.Mode\n\ninternal data class PendingRootBootOwner(val pid: Int, val mode: String, val policy: Boolean?)\n\n/** Read-only cancellation preparation, independent of selected profile and boot revision. */\ninternal fun readPendingRootBootOwner(before: JsonObject, owner: String): PendingRootBootOwner? {\n" + pending_body + "    return PendingRootBootOwner(pid, mode, policy)\n}\n"
    if sources.get(SOURCE + "bg/root/RootPendingBootOwner.kt", "") != expected_pending:
        raise SystemExit("ROOT pending boot ownership/policy read changed beyond reviewed extraction")
    expected_tail = expected_tail[:pending_start] + "        val pending = readPendingRootBootOwner(before, OWNER) ?: return failed\n        val pid = pending.pid\n        val mode = pending.mode\n        val policy = pending.policy\n" + expected_tail[pending_end:]
    if region(sources[path], "    @Synchronized\n    private fun shutdownVerified(") != expected_tail:
        raise SystemExit("ROOT synchronized shutdown, retry, recovery, restore or handoff boundary changed")
    print("Root daemon lifecycle checkpoint verified: admission, runtime preparation, exact native stop/retry, pending boot preparation and unchanged recovery ownership")


def verify_root_lifecycle_call_ownership(sources):
    """Lexical fence: lifecycle transport helpers must not acquire independent callers."""
    daemon = SOURCE + "bg/root/RootDaemon.kt"
    helpers = (
        ("validateRootApkLibraries", "RootStartupAdmission.kt"),
        ("stageRootConfiguration", "RootConfigurationStaging.kt"),
        ("launchRootSupervisor", "RootSupervisorLaunch.kt"),
        ("awaitRootSupervisorReadiness", "RootSupervisorReadiness.kt"),
        ("verifyRootSupervisorShutdown", "RootVerifiedShutdown.kt"),
        ("retryRootSupervisorShutdown", "RootShutdownRetry.kt"),
        ("readPendingRootBootOwner", "RootPendingBootOwner.kt"),
    )
    for name, filename in helpers:
        pattern = re.compile(r"\b" + re.escape(name) + r"\b")
        helper = SOURCE + "bg/root/" + filename
        # Exact token inventory also detects direct imports and callable references.
        # Deliberately lexical (comments/strings count); review future intentional changes.
        actual = {path: count for path, source in sources.items()
                  if (count := len(pattern.findall(source)))}
        if actual != {daemon: 1, helper: 1}:
            raise SystemExit("ROOT lifecycle helper escaped its owner: " + name + ": " + str(actual))
    # Keep the tested start declaration unsynchronized and the private publication
    # method inside the existing owner. The existing exact-body and monitor
    # inventory guards separately prove their reviewed implementation/order.
    if len(re.findall(r"(?m)^    fun start\(mode: Mode,", sources[daemon])) != 1:
        raise SystemExit("ROOT start facade changed")
    if len(re.findall(r"\bpublishStartedSession\b", sources[daemon])) != 2:
        raise SystemExit("ROOT started-session publication call count changed")
    if any(re.search(r"\bpublishStartedSession\b", source)
           for path, source in sources.items() if path != daemon):
        raise SystemExit("ROOT started-session publication escaped RootDaemon")
    print("ROOT lifecycle call ownership verified: seven dedicated helpers and private state publication")


def verify_root_daemon_facade(sources):
    """Preserve visible Kotlin declaration contracts after the RootDaemon extraction."""
    path = SOURCE + "bg/root/RootDaemon.kt"
    baseline = git("show", "8366b3fdad2e22bdbe7e73852d12d9e433efde6a:" + path)
    current = sources[path]
    # Lexical signature check, including the current single-level nested
    # default calls and multiline parameters. Reject unrecognized declarations.
    signature = re.compile(r"(?m)^    ((?:internal )?fun \w+\((?:[^()\n]|\([^()\n]*\)|\n[ \t]+)*\)(?:[ \t]*:[ \t]*[\w.<>?]+)?)(?= [={]|\n)")
    declaration = re.compile(r"(?m)^    (?:internal )?fun \w+\(")
    properties = re.compile(r"(?m)^    (?:@Volatile )?(?:internal )?(?:const val |val |var )[^\n]+$")
    before = signature.findall(baseline)
    after = signature.findall(current)
    if len(before) != len(declaration.findall(baseline)) or len(after) != len(declaration.findall(current)) or before != after:
        raise SystemExit("ROOT visible method signatures or defaults changed")
    if properties.findall(baseline) != properties.findall(current):
        raise SystemExit("ROOT visible runtime fields or path declarations changed")
    print("ROOT facade verified:", len(after), "visible method signatures and", len(properties.findall(current)), "property declarations")


def reconstruct_root_proxy_recovery(source, sources):
    """Exact reviewed power/underlay delivery moves, shared by boot and recovery checkpoints."""
    power_start = source.index("                val current = withContext(Dispatchers.Main.immediate) {\n", source.index("    internal fun onRecoveryPowerChanged"))
    power_end = source.index("            }\n        }\n    }\n    private var observer:", power_start)
    block = source[power_start:power_end]
    predicate = "                    started && owner.data.proxy === this@RootProxyInstance && !owner.data.destroyed &&\n                        owner.data.state == BaseService.State.Connected && owner.data.rootHealth == RootHealth.RUNNING &&\n                        owner.data.selectorSessionId == session && recoveryPowerSequence == sequence\n"
    if block.count(predicate) != 2:
        raise SystemExit("ROOT recovery power identity checkpoints missing")
    moved = block.replace(predicate, "                    isCurrent()\n")
    moved = "\n".join(line[12:] if line else line for line in moved.split("\n"))
    moved = moved.replace("return@withLock", "return").replace("RootDaemon.recoveryCorePid(supervisorPid, supervisorMode)", "corePid()")
    expected = "package com.niefigger.hub.bg.proto\n\nimport com.niefigger.hub.ktx.Logs\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.withContext\n\n/** Delivery only; the caller owns the observer scope, power mutex and live session state. */\ninternal suspend fun deliverRootRecoveryPowerHint(\n    sequence: Long, idle: Boolean, refill: Boolean,\n    isCurrent: () -> Boolean, corePid: () -> Int?,\n) {\n" + moved + "}\n"
    expected = apply_logging_service_c2(expected, "bg/proto/RootRecoveryPowerDelivery.kt")
    if sources.get(SOURCE + "bg/proto/RootRecoveryPowerDelivery.kt", "") != expected:
        raise SystemExit("ROOT recovery power delivery changed beyond reviewed extraction")
    source = source[:power_start] + "                deliverRootRecoveryPowerHint(sequence, idle, refill,\n                    isCurrent = {\n                        started && owner.data.proxy === this@RootProxyInstance && !owner.data.destroyed &&\n                            owner.data.state == BaseService.State.Connected && owner.data.rootHealth == RootHealth.RUNNING &&\n                            owner.data.selectorSessionId == session && recoveryPowerSequence == sequence\n                    },\n                    corePid = { RootDaemon.recoveryCorePid(supervisorPid, supervisorMode) })\n" + source[power_end:]
    underlay_start = source.index("                    val observer = com.niefigger.hub.bg.root.RootUnderlayObserver\n", source.index("    internal fun startMonitoring()"))
    underlay_end = source.index("                }\n            }\n        }\n        rootLooper =", underlay_start)
    block = source[underlay_start:underlay_end]
    first = "                            if (rootScope === scope && started && owner.data.proxy === this@RootProxyInstance &&\n                                !owner.data.destroyed && owner.data.state == BaseService.State.Connected &&\n                                owner.data.rootHealth == RootHealth.RUNNING) owner.data.selectorSessionId else null\n"
    second = "                                rootScope === scope && started && owner.data.proxy === this@RootProxyInstance &&\n                                    !owner.data.destroyed && owner.data.state == BaseService.State.Connected &&\n                                    owner.data.rootHealth == RootHealth.RUNNING && owner.data.selectorSessionId == session\n"
    if block.count(first) != 1 or block.count(second) != 1:
        raise SystemExit("ROOT underlay scope/session checkpoints missing")
    moved = block.replace(first, "                            currentSession()\n").replace(second, "                                currentSession() == session\n")
    moved = moved.replace("RootDaemon.recoveryCorePid(supervisorPid, supervisorMode)", "corePid()")
    moved = "\n".join(line[16:] if line else line for line in moved.split("\n"))
    expected = "package com.niefigger.hub.bg.proto\n\nimport com.niefigger.hub.bg.root.RootUnderlayAdmission\nimport com.niefigger.hub.bg.root.RootUnderlayIdentity\nimport com.niefigger.hub.ktx.Logs\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.withContext\n\n/** Serial delivery in the caller's existing underlay observer coroutine. */\ninternal suspend fun deliverRootUnderlayRecoveryHint(\n    change: RootUnderlayIdentity.Change, underlay: RootUnderlayAdmission.Observation,\n    currentSession: () -> Long?, corePid: () -> Int?,\n) {\n" + moved + "}\n"
    expected = apply_logging_service_c2(expected, "bg/proto/RootUnderlayRecoveryDelivery.kt")
    if sources.get(SOURCE + "bg/proto/RootUnderlayRecoveryDelivery.kt", "") != expected:
        raise SystemExit("ROOT underlay recovery delivery changed beyond reviewed extraction")
    source = source[:underlay_start] + "                    deliverRootUnderlayRecoveryHint(change, underlay,\n                        currentSession = {\n                            if (rootScope === scope && started && owner.data.proxy === this@RootProxyInstance &&\n                                !owner.data.destroyed && owner.data.state == BaseService.State.Connected &&\n                                owner.data.rootHealth == RootHealth.RUNNING) owner.data.selectorSessionId else null\n                        },\n                        corePid = { RootDaemon.recoveryCorePid(supervisorPid, supervisorMode) })\n" + source[underlay_end:]
    for before, after in (
        ("import com.niefigger.hub.bg.root.RootHealth\n", "import com.niefigger.hub.bg.root.RootHealth\nimport com.niefigger.hub.bg.root.RootLifecyclePolicy\n"),
        ("        if ((state == RootHealth.INACTIVE || state == RootHealth.CYCLE_FAILED) &&\n            owner.data.state == BaseService.State.Connected) {", "        val transition = RootLifecyclePolicy.observedTransition(owner.data.state, state)\n        if (transition == BaseService.State.Waiting) {"),
        ("        } else if (state == RootHealth.RUNNING && owner.data.state == BaseService.State.Waiting) {", "        } else if (transition == BaseService.State.Connected) {"),
    ):
        if source.count(before) != 1:
            raise SystemExit("ROOT observed policy projection boundary missing")
        source = source.replace(before, after)
    return source


def verify_recovery_architecture_checkpoint(sources):
    """Freeze the reviewed entry baseline until each recovery responsibility is extracted."""
    checkpoint = "99fe32600f0ea5c895e259b9b300c5b33d02d256"
    for relative in (
        "bg/proto/RootProxyInstance.kt",
        "bg/proto/RootRecoveryPower.kt",
        "bg/root/RootServiceObserver.kt",
        "bg/root/RootWatch.kt",
        "bg/root/RootHealth.kt",
        "bg/root/RootUnderlayObserver.kt",
        "bg/root/RootTunNetworkMonitor.kt",
        "bg/root/RootTetherHealthGate.kt",
        "bg/root/TetherNetworkMonitor.kt",
        "bg/root/TetherVpn.kt",
        "bg/root/TetherCrashWatchdog.kt",
        "bg/root/TetherResourceJournal.kt",
        "bg/root/TetherLeakGuard.kt",
        "bg/root/ServiceControl.kt",
        "bg/root/ServiceControlValidation.kt",
        "bg/root/RootServiceControlCyclePolicy.kt",
        "bg/root/RootLifecyclePolicy.kt",
        "bg/ServiceBinderQueries.kt",
        "bg/ServiceProfileSelection.kt",
        "bg/ServiceNetworkMonitor.kt",
        "bg/UpstreamDnsSnapshot.kt",
        "bg/VpnDnsCacheNetwork.kt",
        "utils/DefaultNetworkListener.kt",
        "bg/root/RootUnderlayIdentity.kt",
        "bg/ServiceEvents.kt",
        "bg/ActiveCoreConnections.kt",
        "bg/root/RootUnderlayAdmission.kt",
        "bg/ServiceSessionLifecycle.kt",
        "bg/RootService.kt",
        "bg/VpnService.kt",
    ):
        path = SOURCE + relative
        expected = git("show", checkpoint + ":" + path)
        if relative == "bg/proto/RootProxyInstance.kt":
            expected = reconstruct_root_proxy_recovery(expected, sources)
        elif relative == "bg/root/RootLifecyclePolicy.kt":
            if not expected.endswith("}\n"):
                raise SystemExit("ROOT lifecycle projection boundary missing")
            expected = expected[:-2] + "\n    /** Android projection of an already armed policy; never starts/stops the native core. */\n    fun observedTransition(current: BaseService.State, health: RootHealth): BaseService.State? = when {\n        (health == RootHealth.INACTIVE || health == RootHealth.CYCLE_FAILED) &&\n            current == BaseService.State.Connected -> BaseService.State.Waiting\n        health == RootHealth.RUNNING && current == BaseService.State.Waiting -> BaseService.State.Connected\n        else -> null\n    }\n" + "}\n"
        elif relative == "bg/root/ServiceControl.kt":
            start = expected.index("    fun hasStartRule(config: JsonObject): Boolean {")
            middle = expected.index("    fun toJson(): JsonObject", start)
            build = expected.index("    internal fun buildJson(", middle)
            if not expected.endswith("}\n") or expected.count("    val WIFI_RULES = listOf(\"connectStart\", \"connectStop\", \"disconnectStart\", \"disconnectStop\")\n") != 1:
                raise SystemExit("Service Control builder boundary missing")
            policy = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonArray\nimport com.google.gson.JsonObject\n\n/** Native schema 7 policy construction and effective start admission, independent of Android settings. */\ninternal object ServiceControlPolicyBuilder {\n" + "    val WIFI_RULES = listOf(\"connectStart\", \"connectStop\", \"disconnectStart\", \"disconnectStop\")\n" + "\n" + expected[start:middle] + expected[build:-2] + "}\n"
            if sources.get(SOURCE + "bg/root/ServiceControlPolicyBuilder.kt", "") != policy:
                raise SystemExit("Service Control policy builder changed beyond reviewed extraction")
            expected = (expected[:start] + "    fun hasStartRule(config: JsonObject): Boolean = ServiceControlPolicyBuilder.hasStartRule(config)\n\n" + expected[middle:build] + "    internal fun buildJson(b: (String) -> Boolean, t: (String) -> String, sdk: Int, warn: (String) -> Unit = {}): JsonObject =\n        ServiceControlPolicyBuilder.buildJson(b, t, sdk, warn)\n" + "}\n")
            expected = expected.replace("    val WIFI_RULES = listOf(\"connectStart\", \"connectStop\", \"disconnectStart\", \"disconnectStop\")\n", "    val WIFI_RULES = ServiceControlPolicyBuilder.WIFI_RULES\n").replace("import com.google.gson.JsonArray\n", "")
        elif relative == "bg/ServiceNetworkMonitor.kt":
            expected = reconstruct_network_transition_policy(expected, sources)
            expected = reconstruct_vpn_network_refresh_policy(expected, sources)
            expected = reconstruct_network_refresh_fence(expected)
        elif relative == "bg/root/TetherCrashWatchdog.kt":
            record_start = expected.index("    fun route(family: Int, boot: String, suffix: String, table: Int, pref: Int,\n")
            record_end = expected.index("    /** Old watcher holds this lock for its whole lifetime. Do not race it. */", record_start)
            record = "package com.niefigger.hub.bg.root\n\n/** Canonical recovery record encoding; the shell executor remains the validator. */\ninternal object TetherRecoveryRecord {\n" + expected[record_start:record_end].rstrip() + "\n}\n"
            if sources.get(SOURCE + "bg/root/TetherRecoveryRecord.kt", "") != record:
                raise SystemExit("VPN tether recovery record encoding changed beyond reviewed extraction")
            expected = expected[:record_start] + "    fun route(family: Int, boot: String, suffix: String, table: Int, pref: Int,\n              up: String, down: List<Pair<String, String>>): String =\n        TetherRecoveryRecord.route(family, boot, suffix, table, pref, up, down)\n\n    fun guard(tag: String, before: String, names: Collection<String>): String =\n        TetherRecoveryRecord.guard(tag, before, names)\n\n" + expected[record_end:]
        elif relative == "bg/root/RootTunNetworkMonitor.kt":
            for before, after in (
                ("    private var candidate: RootDaemon.DownstreamSnapshot? = null\n    private var candidateSince = 0L\n", "    private val confirmation = RootDownstreamConfirmation<RootDaemon.DownstreamSnapshot>(CONFIRM_MS)\n"),
                ("    private var candidateEpoch = -1L\n", ""),
                ("        if (candidateEpoch != epoch) {\n            candidate = null\n            candidateEpoch = epoch\n        }\n", "        confirmation.enterEpoch(epoch)\n"),
                ("        if (candidate?.requiresRestart(mode, observed) != false) {\n            // A transient interface/address change must not cause a restart.\n            candidate = observed\n            candidateSince = SystemClock.elapsedRealtime()\n            request(\"confirm downstream change\", CONFIRM_MS)\n            return\n        }\n        val remaining = CONFIRM_MS - (SystemClock.elapsedRealtime() - candidateSince)\n        if (remaining > 0) {\n            request(\"confirm downstream change\", remaining)\n            return\n        }\n        candidate = null\n", "        val remaining = confirmation.remaining(observed, { candidate, next ->\n            candidate.requiresRestart(mode, next)\n        }, SystemClock::elapsedRealtime)\n        if (remaining != null) {\n            request(\"confirm downstream change\", remaining)\n            return\n        }\n"),
            ):
                if expected.count(before) != 1:
                    raise SystemExit("ROOT downstream confirmation boundary missing")
                expected = expected.replace(before, after)
            if expected.count("candidate = null") != 4:
                raise SystemExit("ROOT downstream confirmation reset boundary changed")
            expected = expected.replace("candidate = null", "confirmation.reset()")
            if sources.get(SOURCE + "bg/root/RootDownstreamConfirmation.kt", "") != "package com.niefigger.hub.bg.root\n\n/** Worker-owned stable downstream confirmation; no scheduling, ROOT I/O or lifecycle mutation. */\ninternal class RootDownstreamConfirmation<T : Any>(private val confirmMs: Long) {\n    private var candidate: T? = null\n    private var candidateSince = 0L\n    private var candidateEpoch = -1L\n\n    fun enterEpoch(epoch: Long) {\n        if (candidateEpoch != epoch) {\n            reset()\n            candidateEpoch = epoch\n        }\n    }\n\n    fun reset() {\n        candidate = null\n    }\n\n    /** Positive delay until another observation; null means confirmed. */\n    fun remaining(observed: T, requiresRestart: (T, T) -> Boolean, now: () -> Long): Long? {\n        if (candidate?.let { requiresRestart(it, observed) } != false) {\n            // A transient interface/address change must not cause a restart.\n            candidate = observed\n            candidateSince = now()\n            return confirmMs\n        }\n        val remaining = confirmMs - (now() - candidateSince)\n        if (remaining > 0) return remaining\n        reset()\n        return null\n    }\n}\n":
                raise SystemExit("ROOT downstream confirmation changed beyond reviewed extraction")
        elif relative == "bg/root/RootServiceObserver.kt":
            start = "            var received = false\n            val watchStarted = SystemClock.elapsedRealtime()\n"
            begin = expected.index(start)
            finish = expected.index("            val duration = SystemClock.elapsedRealtime() - watchStarted\n", begin)
            block = expected[begin:finish]
            moved = "\n".join(line[8:] if line else line for line in block[len(start):].split("\n"))
            subscription = "package com.niefigger.hub.bg.root\n\nimport kotlinx.coroutines.coroutineScope\nimport kotlinx.coroutines.flow.produceIn\nimport kotlinx.coroutines.withTimeoutOrNull\nimport java.io.File\n\n/** Consume a single watch subscription within the caller's existing observer job. */\ninternal suspend fun consumeRootWatchSubscription(\n    binary: File, pid: Int, mode: String, serviceControlArmed: Boolean,\n    confirmation: RootHealthConfirmation, publish: suspend (RootHealth) -> Unit,\n): Boolean {\n    var received = false\n" + moved + "    return received\n}\n"
            if sources.get(SOURCE + "bg/root/RootWatchSubscription.kt", "") != subscription:
                raise SystemExit("ROOT watch subscription changed beyond reviewed extraction")
            expected = expected[:begin] + "            val watchStarted = SystemClock.elapsedRealtime()\n            val received = consumeRootWatchSubscription(binary, pid, mode, serviceControlArmed,\n                confirmation, ::publish)\n" + expected[finish:]
            expected = expected.replace("import kotlinx.coroutines.coroutineScope\n", "")
            expected = expected.replace("import kotlinx.coroutines.flow.produceIn\n", "")
            expected = expected.replace("import kotlinx.coroutines.withTimeoutOrNull\n", "")
        elif relative == "bg/root/RootWatch.kt":
            decoder_start = expected.index("/** asteriskd v2.3.2, control protocol 2.")
            policy_start = expected.index("/** Retry policy: an initial snapshot alone")
            transport_start = expected.index("/** An isolated stream, never queued")
            decoder = "package com.niefigger.hub.bg.root\n\nimport com.google.gson.JsonObject\nimport com.google.gson.JsonParser\n\n" + expected[decoder_start:policy_start].rstrip() + "\n"
            policy = "package com.niefigger.hub.bg.root\n\n" + expected[policy_start:transport_start].rstrip() + "\n"
            if sources.get(SOURCE + "bg/root/RootWatchDecoder.kt", "") != decoder:
                raise SystemExit("ROOT watch decoder changed beyond reviewed extraction")
            if sources.get(SOURCE + "bg/root/RootWatchRetryPolicy.kt", "") != policy:
                raise SystemExit("ROOT watch retry policy changed beyond reviewed extraction")
            expected = expected[:decoder_start].replace("import com.google.gson.JsonObject\nimport com.google.gson.JsonParser\n", "") + expected[transport_start:]
            line_start = expected.index("                        val line = StringBuilder()\n")
            line_end = expected.index("                        // Bounded channel backpressure, not an unbounded queue", line_start)
            line_block = expected[line_start:line_end]
            decode = "                        val health = decoder.accept(line.toString()) ?: break\n"
            if not line_block.endswith(decode):
                raise SystemExit("ROOT watch line framing boundary missing")
            moved = "\n".join(line[20:] if line else line for line in line_block[:-len(decode)].split("\n"))
            moved = moved.replace("return@launch", "return null")
            line_reader = "package com.niefigger.hub.bg.root\n\nimport java.io.Reader\n\n/** Read one bounded newline-terminated watch frame; EOF or overflow ends the stream. */\ninternal fun readRootWatchLine(input: Reader): String? {\n" + moved + "    return line.toString()\n}\n"
            if sources.get(SOURCE + "bg/root/RootWatchLineReader.kt", "") != line_reader:
                raise SystemExit("ROOT watch line reader changed beyond reviewed extraction")
            expected = expected[:line_start] + "                        val line = readRootWatchLine(input) ?: return@launch\n                        val health = decoder.accept(line) ?: break\n" + expected[line_end:]
        expected = apply_coroutine_lifecycle_imports(expected, relative)
        expected = apply_logging_root_b2(expected, relative)
        expected = apply_logging_root_b3(expected, relative)
        expected = apply_logging_service_c1(expected, relative)
        expected = apply_logging_service_c2(expected, relative)
        expected = apply_logging_infra_c3(expected, relative)
        expected = apply_logging_wildcard_d2(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        if sources.get(layout_path(path), "") != expected:
            raise SystemExit("Recovery architecture checkpoint changed without reviewed extraction: " + relative)
    for path in (
        "app/src/main/assets/root/tether-crash-watchdog.sh",
        "app/src/main/assets/root/tether-crash-recovery.sh",
    ):
        if (ROOT / path).read_bytes() != subprocess.check_output(["git", "-C", str(ROOT), "show", checkpoint + ":" + path]):
            raise SystemExit("Recovery watchdog/executor checkpoint changed: " + path)
    print("Recovery architecture checkpoint verified: thirty app sources and two native cleanup scripts")


def verify_root_recovery_delivery_ownership(sources):
    """Reject independent production callers of the reviewed recovery delivery helpers."""
    owner = SOURCE + "bg/proto/RootProxyInstance.kt"
    for name, filename in (
        ("deliverRootRecoveryPowerHint", "RootRecoveryPowerDelivery.kt"),
        ("deliverRootUnderlayRecoveryHint", "RootUnderlayRecoveryDelivery.kt"),
    ):
        helper = SOURCE + "bg/proto/" + filename
        pattern = re.compile(r"\b" + re.escape(name) + r"\b")
        actual = {path: count for path, source in sources.items()
                  if (count := len(pattern.findall(source)))}
        if actual != {owner: 1, helper: 1}:
            raise SystemExit("ROOT recovery delivery escaped its session owner: " + name + ": " + str(actual))
    print("ROOT recovery delivery ownership verified: independent power and underlay paths, sole session caller")


def verify_root_watch_ownership(sources):
    """Preserve the single observer subscription and transport call chain."""
    root = SOURCE + "bg/root/"
    for name, owner, helper in (
        ("consumeRootWatchSubscription", "RootServiceObserver.kt", "RootWatchSubscription.kt"),
        ("readRootWatchLine", "RootWatch.kt", "RootWatchLineReader.kt"),
    ):
        pattern = re.compile(r"\b" + re.escape(name) + r"\b")
        actual = {path: count for path, source in sources.items()
                  if (count := len(pattern.findall(source)))}
        if actual != {root + owner: 1, root + helper: 1}:
            raise SystemExit("ROOT watch helper escaped its reviewed owner: " + name + ": " + str(actual))
    calls = {path: count for path, source in sources.items()
             if (count := len(re.findall(r"\bRootWatch\s*\.\s*events\s*\(", source)))}
    if calls != {root + "RootWatchSubscription.kt": 1}:
        raise SystemExit("ROOT watch transport escaped its subscription: " + str(calls))
    print("ROOT watch ownership verified: sole observer subscription, transport and frame reader")


def verify_tether_watchdog_ownership(sources):
    """Keep downstream confirmation and recovery record encoding within their reviewed owners."""
    root = SOURCE + "bg/root/"
    for name, expected in (
        ("RootDownstreamConfirmation", {
            root + "RootTunNetworkMonitor.kt": 1,
            root + "RootDownstreamConfirmation.kt": 1,
        }),
        ("TetherRecoveryRecord", {
            root + "TetherCrashWatchdog.kt": 2,
            root + "TetherRecoveryRecord.kt": 1,
        }),
    ):
        pattern = re.compile(r"\b" + re.escape(name) + r"\b")
        actual = {path: count for path, source in sources.items()
                  if (count := len(pattern.findall(source)))}
        if actual != expected:
            raise SystemExit("Tether watchdog component escaped reviewed owner: " + name + ": " + str(actual))
    print("Tether watchdog ownership verified: sole downstream monitor and recovery record facade")


def verify_network_handover_ownership(sources):
    """Keep handover admission and session fences within the reviewed observer."""
    bg = SOURCE + "bg/"
    owner = bg + "ServiceNetworkMonitor.kt"
    for name, expected in (
        ("NetworkTransitionPolicy", {owner: 3, bg + "NetworkTransitionPolicy.kt": 1}),
        ("VpnNetworkRefreshPolicy", {owner: 3, bg + "VpnNetworkRefreshPolicy.kt": 1}),
        ("refreshStillCurrent", {owner: 4}),
    ):
        pattern = re.compile(r"\b" + re.escape(name) + r"\b")
        actual = {path: count for path, source in sources.items()
                  if (count := len(pattern.findall(source)))}
        if actual != expected:
            raise SystemExit("Network handover boundary escaped reviewed owner: " + name + ": " + str(actual))
    print("Network handover ownership verified: transition policy, refresh admission and three session fences")


def verify_service_control_ownership(sources):
    """Keep policy construction and observed projection within their reviewed owners."""
    root = SOURCE + "bg/root/"
    proxy = SOURCE + "bg/proto/RootProxyInstance.kt"
    for name, expected in (
        ("ServiceControlPolicyBuilder", {
            root + "ServiceControl.kt": 3,
            root + "ServiceControlPolicyBuilder.kt": 1,
        }),
        ("observedTransition", {
            proxy: 1,
            root + "RootLifecyclePolicy.kt": 1,
        }),
    ):
        pattern = re.compile(r"\b" + re.escape(name) + r"\b")
        actual = {path: count for path, source in sources.items()
                  if (count := len(pattern.findall(source)))}
        if actual != expected:
            raise SystemExit("Service Control boundary escaped reviewed owner: " + name + ": " + str(actual))
    print("Service Control ownership verified: sole policy facade and observed-state projection caller")


def verify_recovery_regression_registration():
    """Keep the combined policy regressions in the isolated JVM CI path."""
    gradle = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for name in (
        "RootTetherHealthGateTest",
        "RootShutdownHandoffTest",
        "RootWatchDecoderTest",
        "RootServiceControlCyclePolicyTest",
    ):
        relative = "com/niefigger/hub/bg/root/" + name + ".kt"
        if not (ROOT / "app/src/test/java" / relative).is_file():
            raise SystemExit("Missing recovery regression: " + name)
        if 'kotlin.include("' + relative + '")' not in gradle:
            raise SystemExit("Recovery regression missing from JVM sources: " + name)
        if 'includeTestsMatching("com.niefigger.hub.bg.root.' + name + '")' not in gradle:
            raise SystemExit("Recovery regression missing from JVM filter: " + name)
        if "- app/src/test/java/" + relative not in workflow:
            raise SystemExit("Recovery regression missing from CI paths: " + name)
    if "bash gradlew -p buildScript/test/transport-jvm test --no-daemon" not in workflow:
        raise SystemExit("Missing isolated JVM regression invocation")
    print("Recovery regression registration verified: four combined policy test classes")


def verify_config_builder_entry(sources, historical=None):
    """Freeze the entry generator until a reviewed scoped extraction replaces this guard."""
    path = SOURCE + "fmt/ConfigBuilder.kt"
    expected = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + path)
    if historical is not None and not source_matches(historical, expected, path + " (pre-extraction namespace baseline)"):
        raise SystemExit("ConfigBuilder historical input differs from extraction checkpoint")
    # 12.7c1: move only the original selector name allocation into its existing policy.
    begin = expected.index("    fun selectorName(")
    end = expected.index("    fun ProxyEntity.resolveChain(", begin)
    original = expected[begin:end]
    moved = original.rstrip().replace(
        "fun selectorName(name_: String): String",
        "fun allocateName(name_: String, selectorNames: MutableList<String>, reservedTags: Set<String>): String",
        1).replace("name in setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK)", "name in reservedTags", 1) + "\n\n"
    policy_path = SOURCE + "fmt/SelectorRoutingPolicy.kt"
    policy = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + policy_path)
    policy = policy.replace("internal object SelectorRoutingPolicy {\n",
                            "internal object SelectorRoutingPolicy {\n" + moved, 1)
    policy = policy.replace("    // Share only internal ingress hops; the logical entry identifies a member.\n",
                            "    /** Selector entries override the ordinary main tag and generated hop tags. */\n    fun proposedHopTag(\n        chainId: Long, index: Int, lastIndex: Int, profileId: Long,\n        selector: Boolean, selectorName: () -> String,\n    ): String = when {\n        selector && index == 0 -> selectorName()\n        chainId == 0L && index == 0 -> \"proxy\"\n        index == lastIndex -> \"g-$profileId\"\n        else -> \"c-$chainId-$index-$profileId\"\n    }\n\n" + "    // Share only internal ingress hops; the logical entry identifies a member.\n", 1)
    if sources.get(policy_path) != policy:
        raise SystemExit("Selector name policy differs from reviewed extraction")
    old_call = "tagOut = selectorName(entity.displayName())"
    new_call = "tagOut = SelectorRoutingPolicy.allocateName(entity.displayName(), selectorNames,\n                        setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK))"
    if expected.count(old_call) != 1:
        raise SystemExit("Selector name allocation call missing")
    expected = expected[:begin] + expected[end:]
    expected = expected.replace(old_call, new_call, 1)
    # 12.7c2: preserve pre-allocation validation and its original evaluation order.
    begin = expected.index("            require(profileList.none { it.type == ProxyEntity.TYPE_NEKO })")
    end = expected.index("            val chainTrafficSet", begin)
    original = expected[begin:end]
    moved = "\n".join(line[8:] if line else line for line in original.split("\n"))
    description_path = SOURCE + "fmt/ProxyChainTransportDescription.kt"
    description = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + description_path)
    description += "\n/** Validate the expanded dial order before allocating any chain resources. */\ninternal fun validateBuildChain(profileList: List<ProxyEntity>) {\n" + moved + "}\n"
    if sources.get(description_path) != description:
        raise SystemExit("Chain build validation differs from reviewed extraction")
    expected = expected[:begin] + "            validateBuildChain(profileList)\n" + expected[end:]
    # 12.7c3: extract native protocol dispatch, preserving subtype order and flags.
    begin = expected.index("                    currentOutbound = when (bean) {")
    end = expected.index("                    // internal mux", begin)
    original = expected[begin:end]
    moved = "\n".join(line[16:] if line else line for line in original.rstrip().split("\n"))
    moved = moved.replace("currentOutbound = when (bean) {", "return when (bean) {", 1) + "\n"
    protocol_path = SOURCE + "fmt/ManagedProtocolOptions.kt"
    protocol = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.BuildConfig\nimport com.niefigger.hub.SingBoxOptions.SingBoxOption\nimport com.niefigger.hub.SingBoxOptions.CustomSingBoxOption\nimport com.niefigger.hub.fmt.hysteria.HysteriaBean\nimport com.niefigger.hub.fmt.hysteria.buildSingBoxOutboundHysteriaBean\nimport com.niefigger.hub.fmt.mieru.MieruBean\nimport com.niefigger.hub.fmt.mieru.buildSingBoxOutboundMieruBean\nimport com.niefigger.hub.fmt.naive.NaiveBean\nimport com.niefigger.hub.fmt.naive.buildNativeNaiveOutbound\nimport com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean\nimport com.niefigger.hub.fmt.shadowsocks.buildSingBoxOutboundShadowsocksBean\nimport com.niefigger.hub.fmt.socks.SOCKSBean\nimport com.niefigger.hub.fmt.socks.buildSingBoxOutboundSocksBean\nimport com.niefigger.hub.fmt.ssh.SSHBean\nimport com.niefigger.hub.fmt.ssh.buildSingBoxOutboundSSHBean\nimport com.niefigger.hub.fmt.trojan_go.TrojanGoBean\nimport com.niefigger.hub.fmt.trojan_go.buildNativeTrojanGoOutbound\nimport com.niefigger.hub.fmt.tuic.TuicBean\nimport com.niefigger.hub.fmt.tuic.buildSingBoxOutboundTuicBean\nimport com.niefigger.hub.fmt.v2ray.StandardV2RayBean\nimport com.niefigger.hub.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean\nimport com.niefigger.hub.fmt.wireguard.WireGuardBean\nimport com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean\nimport com.niefigger.hub.fmt.anytls.AnyTLSBean\nimport com.niefigger.hub.fmt.anytls.buildSingBoxOutboundAnyTLSBean\nimport com.niefigger.hub.fmt.config.ConfigBean\nimport com.niefigger.hub.fmt.shadowtls.ShadowTLSBean\nimport com.niefigger.hub.fmt.shadowtls.buildSingBoxOutboundShadowTLSBean\n\n/** Build native protocol options; chain topology and runtime resources stay with the caller. */\ninternal fun buildManagedProtocolOptions(bean: AbstractBean, forExport: Boolean): SingBoxOption {\n" + moved + "}\n"
    if sources.get(protocol_path) != protocol:
        raise SystemExit("Managed protocol dispatch differs from reviewed extraction")
    expected = expected[:begin] + "                    currentOutbound = buildManagedProtocolOptions(bean, forExport)\n\n" + expected[end:]
    for unused_import in ["import com.niefigger.hub.fmt.hysteria.buildSingBoxOutboundHysteriaBean","import com.niefigger.hub.fmt.mieru.MieruBean","import com.niefigger.hub.fmt.mieru.buildSingBoxOutboundMieruBean","import com.niefigger.hub.fmt.naive.buildNativeNaiveOutbound","import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean","import com.niefigger.hub.fmt.shadowsocks.buildSingBoxOutboundShadowsocksBean","import com.niefigger.hub.fmt.socks.buildSingBoxOutboundSocksBean","import com.niefigger.hub.fmt.ssh.SSHBean","import com.niefigger.hub.fmt.ssh.buildSingBoxOutboundSSHBean","import com.niefigger.hub.fmt.trojan_go.TrojanGoBean","import com.niefigger.hub.fmt.trojan_go.buildNativeTrojanGoOutbound","import com.niefigger.hub.fmt.tuic.TuicBean","import com.niefigger.hub.fmt.tuic.buildSingBoxOutboundTuicBean","import com.niefigger.hub.fmt.v2ray.StandardV2RayBean","import com.niefigger.hub.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean","import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean","import com.niefigger.hub.fmt.anytls.AnyTLSBean","import com.niefigger.hub.fmt.anytls.buildSingBoxOutboundAnyTLSBean","import com.niefigger.hub.fmt.shadowtls.ShadowTLSBean","import com.niefigger.hub.fmt.shadowtls.buildSingBoxOutboundShadowTLSBean"]:
        if expected.count(unused_import + "\n") != 1:
            raise SystemExit("Protocol import boundary changed: " + unused_import)
        expected = expected.replace(unused_import + "\n", "", 1)
    # 12.7c4: move physical/group chain resolution without changing DAO call order.
    begin = expected.index("    fun ProxyEntity.resolvePhysicalChain()")
    end = expected.index("    // Keep one service-mode decision", begin)
    original = expected[begin:end]
    marker = "    fun ProxyEntity.resolveChain(): MutableList<ProxyEntity> {\n"
    local, inner = original.split(marker)
    inner = inner.rstrip()
    if not inner.endswith("\n    }"):
        raise SystemExit("Unexpected chain resolution boundary")
    body = "\n".join(line[4:] if line else line for line in inner[:-6].split("\n"))
    resolution = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.database.HubDatabase\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.fmt.internal.ChainBean\n\n/** Resolve one build's physical chain and record the actual profile/group dependencies. */\ninternal fun ProxyEntity.resolveBuildChain(\n    dependencyIds: MutableSet<Long>, dependencyGroups: MutableSet<Long>,\n): MutableList<ProxyEntity> {\n" + local + body + "\n}\n"
    if sources.get(SOURCE + "fmt/ProxyChainResolution.kt") != resolution:
        raise SystemExit("Chain resolution differs from reviewed extraction")
    expected = expected[:begin] + expected[end:]
    for old_call, new_call in [["entity.resolveChain()","entity.resolveBuildChain(dependencyIds, dependencyGroups)"],["it.resolveChain()","it.resolveBuildChain(dependencyIds, dependencyGroups)"]]:
        if expected.count(old_call) != 1:
            raise SystemExit("Chain resolution call changed: " + old_call)
        expected = expected.replace(old_call, new_call, 1)
    # 12.7c5: preserve hop tag precedence, DNS ingress registration and reuse ordering.
    old = "                // tagOut: v2ray outbound tag for a profile\n                // profile2 (in) (global)   tag g-(id)\n                // profile1                 tag (chainTag)-(id)\n                // profile0 (out)           tag (chainTag)-(id) / single: \"proxy\"\n                var tagOut = \"$chainTag-$index-${proxyEntity.id}\"\n\n                // needGlobal: can only contain one?\n                var needGlobal = false\n\n                // first profile set as global\n                if (index == profileList.lastIndex) {\n                    // Each selector member needs its own logical entry/counter,\n                    // even if it resolves to the same single physical hop.\n                    needGlobal = SelectorRoutingPolicy.shareIngress(buildSelector, index, profileList.lastIndex)\n                    tagOut = \"g-\" + proxyEntity.id\n                    bypassDNSBeans += proxyEntity.requireBean()\n                }\n\n                // last profile set as \"proxy\"\n                if (chainId == 0L && index == 0) {\n                    tagOut = TAG_PROXY\n                }\n\n                // selector human readable name\n                if (buildSelector && index == 0) {\n                    tagOut = SelectorRoutingPolicy.allocateName(entity.displayName(), selectorNames,\n                        setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK))\n                }\n\n\n                // A shared first hop may already have a different tag (for example\n                // \"proxy\" or a selector name). Link to the actual existing tag.\n                val reusedTag = if (needGlobal) globalOutbounds[proxyEntity.id] else null\n                tagOut = ServerResolverPolicy.effectiveHopTag(tagOut, reusedTag)\n\n"
    if expected.count(old) != 1 or 'const val TAG_PROXY = "proxy"' not in expected:
        raise SystemExit("Chain hop tag boundary changed")
    expected = expected.replace(old, "                val needGlobal = SelectorRoutingPolicy.shareIngress(buildSelector, index, profileList.lastIndex)\n                if (index == profileList.lastIndex) {\n                    bypassDNSBeans += proxyEntity.requireBean()\n                }\n                val proposedTag = SelectorRoutingPolicy.proposedHopTag(\n                    chainId, index, profileList.lastIndex, proxyEntity.id, buildSelector\n                ) {\n                    SelectorRoutingPolicy.allocateName(entity.displayName(), selectorNames,\n                        setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK))\n                }\n\n                // A shared first hop may already have a different tag (for example\n                // \"proxy\" or a selector name). Link to the actual existing tag.\n                val reusedTag = if (needGlobal) globalOutbounds[proxyEntity.id] else null\n                val tagOut = ServerResolverPolicy.effectiveHopTag(proposedTag, reusedTag)\n\n", 1)
    # 12.7c6: preserve hop recording order and lazy external inbound lookup.
    old = "                if (collectChainTraffic) {\n                    // Record the effective tag even when an ingress is reused\n                    // and the generation loop will skip creating its outbound.\n                    if (index > 0) {\n                        val previous = dialHops.last()\n                        dialHops[dialHops.lastIndex] = previous.copy(\n                            linkToIngress = ChainTrafficLink(tagOut,\n                                if (previous.external) pastInboundTag else null))\n                    }\n                    dialHops += ChainTrafficMappingPolicy.DialHop(\n                        proxyEntity.id, tagOut, proxyEntity.displayName().take(200),\n                        proxyEntity.displayType().take(100), proxyEntity.needExternal())\n                }\n\n"
    if expected.count(old) != 1:
        raise SystemExit("Chain traffic recording boundary changed")
    expected = expected.replace(old, "                if (collectChainTraffic) {\n                    // Record the effective tag even when an ingress is reused\n                    // and the generation loop will skip creating its outbound.\n                    ChainTrafficMappingPolicy.recordHop(\n                        dialHops, index, tagOut, { pastInboundTag }\n                    ) {\n                        ChainTrafficMappingPolicy.DialHop(\n                            proxyEntity.id, tagOut, proxyEntity.displayName().take(200),\n                            proxyEntity.displayType().take(100), proxyEntity.needExternal())\n                    }\n                }\n\n", 1)
    mapping_path = SOURCE + "fmt/ChainTrafficMapping.kt"
    mapping = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + mapping_path)
    marker = "    /** Count all generated paths, including single-hop and ineligible paths.\n"
    if mapping.count(marker) != 1:
        raise SystemExit("Chain traffic policy boundary changed")
    mapping = mapping.replace(marker, "    /** Link the preceding dial hop before capturing the next one's metadata. */\n    fun recordHop(\n        dialHops: MutableList<DialHop>, index: Int, tagOut: String,\n        pastInboundTag: () -> String, next: () -> DialHop,\n    ) {\n        if (index > 0) {\n            val previous = dialHops.last()\n            dialHops[dialHops.lastIndex] = previous.copy(\n                linkToIngress = ChainTrafficLink(tagOut,\n                    if (previous.external) pastInboundTag() else null))\n        }\n        dialHops += next()\n    }\n\n" + marker, 1)
    if sources.get(mapping_path) != mapping:
        raise SystemExit("Chain traffic recording differs from reviewed extraction")
    # 12.7d2: preserve global DNS strategy selection and explicit override semantics.
    old = "        fun autoDnsDomainStrategy(s: String): String? {\n            if (s.isNotEmpty()) {\n                return s\n            }\n            return when (ipv6Mode) {\n                IPv6Mode.DISABLE -> \"ipv4_only\"\n                IPv6Mode.ENABLE -> \"prefer_ipv4\"\n                IPv6Mode.PREFER -> \"prefer_ipv6\"\n                IPv6Mode.ONLY -> \"ipv6_only\"\n                else -> null\n            }\n        }\n\n        val defaultDnsStrategy = autoDnsDomainStrategy(\n            DataStore.dnsGlobalStrategy.takeUnless { it == \"auto\" }.orEmpty()\n        )\n"
    if expected.count(old) != 1:
        raise SystemExit("Global DNS strategy boundary changed")
    expected = expected.replace(old, "        val defaultDnsStrategy = DnsRuleStrategy.globalStrategy(DataStore.dnsGlobalStrategy, ipv6Mode)\n", 1)
    dns_path = SOURCE + "fmt/DnsRuleStrategy.kt"
    dns_policy = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + dns_path)
    dns_policy = dns_policy.replace("package com.niefigger.hub.fmt\n", "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.IPv6Mode\n", 1)
    dns_policy = dns_policy.replace("/** FakeIP policy for the managed Modern DNS engine. No Legacy overrides. */", "/** Global DNS strategy and FakeIP policy for the managed Modern DNS engine. No Legacy overrides. */", 1)
    dns_policy = dns_policy.replace("internal object DnsRuleStrategy {\n", "internal object DnsRuleStrategy {\n" + "    /** Explicit settings take precedence; unknown automatic modes inherit core defaults. */\n    fun globalStrategy(configured: String, ipv6Mode: Int): String? {\n        val s = configured.takeUnless { it == \"auto\" }.orEmpty()\n        if (s.isNotEmpty()) {\n            return s\n        }\n        return when (ipv6Mode) {\n            IPv6Mode.DISABLE -> \"ipv4_only\"\n            IPv6Mode.ENABLE -> \"prefer_ipv4\"\n            IPv6Mode.PREFER -> \"prefer_ipv6\"\n            IPv6Mode.ONLY -> \"ipv6_only\"\n            else -> null\n        }\n    }\n\n", 1)
    if sources.get(layout_path(dns_path)) != apply_parent_moves(dns_policy, dns_path):
        raise SystemExit("Global DNS strategy differs from reviewed extraction")
    # 12.7d3: move typed DNS server assembly without changing dependency order.
    begin = expected.index("        // ---- DNS servers:")
    end = expected.index("        dns.final_ = dnsRouting.finalServer", begin)
    original = expected[begin:end]
    moved = "\n".join(line[4:] if line else line for line in original.rstrip().split("\n")) + "\n"
    server_path = SOURCE + "fmt/DnsServerFmt.kt"
    server_fmt = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + server_path)
    server_fmt = server_fmt.replace("import com.niefigger.hub.SingBoxOptions.DNSServerOptions\n", "import com.niefigger.hub.SingBoxOptions.DNSServerOptions\nimport com.niefigger.hub.SingBoxOptions.DNSOptions\n", 1)
    server_fmt += "\n/** Append typed Modern DNS servers in dependency order; no settings or network reads. */\ninternal fun appendManagedDnsServers(\n    dns: DNSOptions, dnsServers: DnsRoutingPolicy.Servers, bootstrap: BootstrapDnsPolicy.Server?,\n) {\n" + moved + "}\n"
    if sources.get(server_path) != apply_parent_moves(server_fmt, server_path):
        raise SystemExit("Managed DNS server assembly differs from reviewed extraction")
    expected = expected[:begin] + "        appendManagedDnsServers(dns, dnsServers, bootstrap)\n\n" + expected[end:]
    # 12.7d4: preserve the existing bootstrap-domain collection call order and IP predicate.
    for old, new in [["                    // domain_strategy\n                    pastEntity?.requireBean()?.apply {\n                        // don't loopback\n                        if (defaultServerDomainStrategy != \"\" && !serverAddress.isIpAddress()) {\n                            domainListDNSDirectForce.add(\"full:$serverAddress\")\n                        }\n                    }\n","                    BootstrapDnsPolicy.appendPreviousHopDomain(\n                        domainListDNSDirectForce, pastEntity?.requireBean(), defaultServerDomainStrategy\n                    )\n"],["        // Bypass Lookup for the first profile\n        bypassDNSBeans.forEach {\n            var serverAddr = it.serverAddress\n\n            if (it is ConfigBean) {\n                var config = mutableMapOf<String, Any>()\n                config = gson.fromJson(it.config, config.javaClass)\n                config[\"server\"]?.apply {\n                    serverAddr = toString()\n                }\n            }\n\n            if (!serverAddr.isIpAddress()) {\n                domainListDNSDirectForce.add(\"full:${serverAddr}\")\n            }\n        }\n\n        // Only the configured Remote transport needs its hostname resolved\n        // through Direct DNS. Unused lines must never alter query routing.\n        dnsServers.remoteHostname?.let { domainListDNSDirectForce.add(\"full:$it\") }\n\n","        BootstrapDnsPolicy.appendIngressDomains(domainListDNSDirectForce, bypassDNSBeans, dnsServers)\n\n"]]:
        if expected.count(old) != 1:
            raise SystemExit("Bootstrap domain collection boundary changed")
        expected = expected.replace(old, new, 1)
    expected = expected.replace("import com.niefigger.hub.ktx.isIpAddress\n", "", 1)
    bootstrap_path = SOURCE + "fmt/BootstrapDnsPolicy.kt"
    bootstrap_policy = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + bootstrap_path)
    bootstrap_policy = bootstrap_policy.replace("import com.niefigger.hub.SingBoxOptions.DNSServerOptions\n", "import com.niefigger.hub.SingBoxOptions.DNSServerOptions\nimport com.niefigger.hub.fmt.config.ConfigBean\nimport com.niefigger.hub.ktx.isIpAddress\nimport com.niefigger.hub.utils.JavaUtil.gson\n", 1)
    marker = "    fun options(bootstrap: Server): DNSServerOptions = DNSServerOptions().apply {\n"
    bootstrap_policy = bootstrap_policy.replace(marker, "    /** Keep the existing strategy gate for previous chain hops. */\n    fun appendPreviousHopDomain(\n        domainListDNSDirectForce: MutableList<String>, previousBean: AbstractBean?, defaultServerDomainStrategy: String,\n    ) {\n        previousBean?.apply {\n            // don't loopback\n            if (defaultServerDomainStrategy != \"\" && !serverAddress.isIpAddress()) {\n                domainListDNSDirectForce.add(\"full:$serverAddress\")\n            }\n        }\n    }\n\n    /** Collect physical ingress and active Remote hostnames before server assembly. */\n    fun appendIngressDomains(\n        domainListDNSDirectForce: MutableList<String>, bypassDNSBeans: Set<AbstractBean>, dnsServers: DnsRoutingPolicy.Servers,\n    ) {\n        // Bypass Lookup for the first profile\n        bypassDNSBeans.forEach {\n            var serverAddr = it.serverAddress\n\n            if (it is ConfigBean) {\n                var config = mutableMapOf<String, Any>()\n                config = gson.fromJson(it.config, config.javaClass)\n                config[\"server\"]?.apply {\n                    serverAddr = toString()\n                }\n            }\n\n            if (!serverAddr.isIpAddress()) {\n                domainListDNSDirectForce.add(\"full:${serverAddr}\")\n            }\n        }\n\n        // Only the configured Remote transport needs its hostname resolved\n        // through Direct DNS. Unused lines must never alter query routing.\n        dnsServers.remoteHostname?.let { domainListDNSDirectForce.add(\"full:$it\") }\n    }\n\n" + marker, 1)
    bootstrap_policy = apply_network_explicit_d1(bootstrap_policy, "fmt/BootstrapDnsPolicy.kt")
    if sources.get(layout_path(bootstrap_path)) != apply_parent_moves(bootstrap_policy, bootstrap_path):
        raise SystemExit("Bootstrap domain collection differs from reviewed extraction")
    # 12.7d5: move explicit DNS compilation and missing asset registration.
    old = "            val managedRules = ManagedDnsRules.decode(routingInputs?.dnsRulesJson ?: \"[]\")\n            val bootstrapAvailable = bootstrap != null\n            val plan = ManagedDnsRules.plan(managedRules, dnsRouting.useRemote, bootstrapAvailable)\n            plan.paused.forEach { (id, reason) -> Logs.w(\"Pausing managed DNS rule $id: ${reason.message}\") }\n            val dnsRuleSets = plan.active.flatMap { ManagedDnsRules.assetRuleSets(it) }.distinct()\n            val missingTags = dnsRuleSets.filterNot { tag -> route.rule_set.any { it.tag == tag } }\n            if (missingTags.isNotEmpty()) {\n                val additions = mutableListOf<RuleSet>()\n                generateRuleSet(missingTags, additions)\n                route.rule_set = route.rule_set + additions\n            }\n            dns.rules.addAll(ManagedDnsRules.options(plan))"
    if expected.count(old) != 1:
        raise SystemExit("Managed DNS rules boundary changed")
    expected = expected.replace(old, "            ManagedDnsRules.appendTo(\n                dns, route, routingInputs?.dnsRulesJson ?: \"[]\", dnsRouting.useRemote, bootstrap != null,\n                ::generateRuleSet\n            ) { id, reason -> Logs.w(\"Pausing managed DNS rule $id: ${reason.message}\") }", 1)
    rules_path = SOURCE + "fmt/ManagedDnsRules.kt"
    rules_policy = git("show", "2612d068d15231db42d8996ceeb087f5293ac78b:" + rules_path)
    rules_policy = rules_policy.replace("import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions\n", "import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions\nimport com.niefigger.hub.SingBoxOptions.DNSOptions\nimport com.niefigger.hub.SingBoxOptions.RouteOptions\nimport com.niefigger.hub.SingBoxOptions.RuleSet\n", 1)
    marker = "    fun effective(rules: List<Rule>, remoteAvailable: Boolean, bootstrapAvailable: Boolean = false): List<Rule> =\n"
    rules_policy = rules_policy.replace(marker, "    /** Register only active DNS assets before appending the ordered explicit rules. */\n    fun appendTo(\n        dns: DNSOptions, route: RouteOptions, json: String, remoteAvailable: Boolean,\n        bootstrapAvailable: Boolean, registerRuleSets: (List<String>, MutableList<RuleSet>) -> Unit,\n        onPaused: (String, Pause) -> Unit,\n    ) {\n        val managedRules = decode(json)\n        val plan = plan(managedRules, remoteAvailable, bootstrapAvailable)\n        plan.paused.forEach { (id, reason) -> onPaused(id, reason) }\n        val dnsRuleSets = plan.active.flatMap { assetRuleSets(it) }.distinct()\n        val missingTags = dnsRuleSets.filterNot { tag -> route.rule_set.any { it.tag == tag } }\n        if (missingTags.isNotEmpty()) {\n            val additions = mutableListOf<RuleSet>()\n            registerRuleSets(missingTags, additions)\n            route.rule_set = route.rule_set + additions\n        }\n        dns.rules.addAll(options(plan))\n    }\n\n" + marker, 1)
    if sources.get(rules_path) != apply_parent_moves(rules_policy, rules_path):
        raise SystemExit("Explicit DNS rule assembly differs from reviewed extraction")
    # 12.7d6: move only the final FakeIP and forced Direct rule block.
    begin = expected.index("            // FakeDNS obj\n")
    end = expected.index("\n        }\n\n        if (!forTest) _hack_custom_config", begin)
    original = expected[begin:end]
    moved = "\n".join(line[8:] if line.startswith("        ") else line for line in original.split("\n"))
    finalization = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.SingBoxOptions.DNSOptions\nimport com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions\nimport com.niefigger.hub.SingBoxOptions.DNSServerOptions\nimport com.niefigger.hub.makeSingBoxRule\n\n/** Complete non-test DNS rules without reordering the already assembled entries. */\ninternal fun finishManagedDnsRules(\n    dns: DNSOptions, useFakeDns: Boolean, domainListDNSDirectForce: List<String>,\n) {\n" + moved + "\n}\n"
    finalization_path = SOURCE + "fmt/ManagedDnsFinalization.kt"
    if sources.get(finalization_path) != apply_parent_moves(finalization, finalization_path):
        raise SystemExit("Final DNS rule assembly differs from reviewed extraction")
    expected = expected[:begin] + "            finishManagedDnsRules(dns, useFakeDns, domainListDNSDirectForce)" + expected[end:]
    # The complete generator comparison below also fences route-derived DNS order,
    # URL Test clearing, sniff/hijack/resolve order and post-merge prefix validation.
    # 12.7e2: move typed traffic conditions, keeping UID loading and DNS derivation in place.
    begin = expected.index("                var domainList: List<String>? = null\n")
    end = expected.index("\n                fun makeDnsRuleObj()", begin)
    original = expected[begin:end].rstrip()
    moved = "\n".join(line[12:] if line.startswith("            ") else line for line in original.split("\n"))
    route_conditions = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions\nimport com.niefigger.hub.database.RuleEntity\nimport com.niefigger.hub.makeSingBoxRule\nimport com.niefigger.hub.utils.listByLineOrComma\n\n/** Populate typed traffic conditions and return the original domain match for DNS derivation. */\ninternal fun Rule_DefaultOptions.applyManagedRouteConditions(\n    rule: RuleEntity, conditions: RouteConditionValidation.Conditions,\n): List<String>? {\n" + moved + "\n    return domainList\n}\n"
    route_conditions_path = SOURCE + "fmt/ManagedRouteConditions.kt"
    if sources.get(route_conditions_path) != apply_parent_moves(route_conditions, route_conditions_path):
        raise SystemExit("Typed route conditions differ from reviewed extraction")
    expected = expected[:begin] + "                val domainList = applyManagedRouteConditions(rule, conditions)\n" + expected[end:]
    expected = expected.replace("import com.niefigger.hub.utils.listByLineOrComma\n", "", 1)
    # 12.7e3: extract route-derived DNS staging, not acceptance or publication.
    begin = expected.index("                fun makeDnsRuleObj(): DNSRule_DefaultOptions {")
    end = expected.index("\n                outbound = resolvedOutboundTag", begin)
    original = expected[begin:end].rstrip()
    moved = "\n".join(line[12:] if line.startswith("            ") else line for line in original.split("\n"))
    moved = moved.replace("bootstrap != null", "bootstrapAvailable", 1)
    moved = moved.replace("Logs.w(\"Pausing DNS target for routing rule ${rule.id}: ${RouteDnsChoice.pauseMessage(decision.pause)}\")", "onPaused(decision.pause)", 1)
    route_dns = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions\nimport com.niefigger.hub.database.RuleEntity\nimport com.niefigger.hub.makeSingBoxRule\n\n/** Stage DNS entries for a traffic rule; the caller owns acceptance and publication. */\ninternal fun appendRouteDerivedDnsRules(\n    pendingDnsRules: MutableList<DNSRule_DefaultOptions>, rule: RuleEntity,\n    uidList: List<Int>, domainList: List<String>?, isVPN: Boolean,\n    dnsRouting: DnsRoutingPolicy.Plan, bootstrapAvailable: Boolean,\n    enableDnsRouting: Boolean, useFakeDns: Boolean, resolvedOutboundTag: String,\n    onPaused: (RouteDnsChoice.Pause) -> Unit,\n) {\n" + moved + "\n}\n"
    route_dns_path = SOURCE + "fmt/RouteDerivedDnsRules.kt"
    if sources.get(route_dns_path) != apply_parent_moves(route_dns, route_dns_path):
        raise SystemExit("Route-derived DNS staging differs from reviewed extraction")
    expected = expected[:begin] + "                appendRouteDerivedDnsRules(\n                    pendingDnsRules, rule, uidList, domainList, isVPN, dnsRouting, bootstrap != null,\n                    enableDnsRouting, useFakeDns, resolvedOutboundTag,\n                ) { pause ->\n                    Logs.w(\"Pausing DNS target for routing rule ${rule.id}: ${RouteDnsChoice.pauseMessage(pause)}\")\n                }\n" + expected[end:]
    # 12.7e4: move effective rule admission, SRS staging and publication as one unit.
    begin = expected.index("            if (logicalMode.isNotEmpty() || !ruleObj.checkEmpty()) {")
    end = expected.index("\n        }\n\n        // ROOT TUN kernel bypass", begin)
    original = expected[begin:end]
    moved = "\n".join(line[8:] if line.startswith("        ") else line for line in original.split("\n"))
    moved = moved.replace("generateRuleSet(localTags, ruleSets)", "registerRuleSets(localTags, ruleSets)", 1)
    route_compilation = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions\nimport com.niefigger.hub.SingBoxOptions.RouteOptions\nimport com.niefigger.hub.SingBoxOptions.RuleSet\nimport com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions\nimport com.niefigger.hub.checkEmpty\nimport com.niefigger.hub.database.RuleEntity\n\n/** Publish an accepted effective route and its local SRS and DNS entries in existing order. */\ninternal fun appendCompiledRouteRule(\n    route: RouteOptions, userDNSRuleList: MutableList<DNSRule_DefaultOptions>,\n    rule: RuleEntity, ruleObj: Rule_DefaultOptions, logicalMode: String,\n    resolvedOutboundTag: String, pendingDnsRules: List<DNSRule_DefaultOptions>,\n    registerRuleSets: (List<String>, MutableList<RuleSet>) -> Unit,\n) {\n    val ruleSets = mutableListOf<RuleSet>()\n" + moved + "\n}\n"
    if sources.get(SOURCE + "fmt/ManagedRouteCompilation.kt") != route_compilation:
        raise SystemExit("Managed route compilation differs from reviewed extraction")
    expected = expected[:begin] + "            appendCompiledRouteRule(\n                route, userDNSRuleList, rule, ruleObj, logicalMode, resolvedOutboundTag,\n                pendingDnsRules, ::generateRuleSet,\n            )" + expected[end:]
    expected = expected.replace("            val ruleSets = mutableListOf<RuleSet>()\n", "", 1)
    # 12.7e5: preserve ROOT TUN bypass registration and subsequent first-tag deduplication.
    begin = expected.index("        // ROOT TUN kernel bypass must register its SRS even when no ordinary route rule uses it.")
    end = expected.index("\n\n        // WireGuard/AmneziaWG are endpoints", begin)
    original = expected[begin:end]
    moved = "\n".join(line[4:] if line.startswith("    ") else line for line in original.split("\n"))
    moved = moved.replace("generateRuleSet(tags.distinct(), route.rule_set)", "registerRuleSets(tags.distinct(), route.rule_set)", 1)
    moved = moved.replace("    // 对 rule_set tag 去重", "    // Deduplicate by tag, keeping the first registration.", 1)
    route_srs = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.SingBoxOptions.Inbound\nimport com.niefigger.hub.SingBoxOptions.Inbound_TunOptions\nimport com.niefigger.hub.SingBoxOptions.RouteOptions\nimport com.niefigger.hub.SingBoxOptions.RuleSet\n\n/** Register kernel bypass assets before deduplicating route SRS in first-occurrence order. */\ninternal fun finalizeManagedRouteSrs(\n    route: RouteOptions, inbounds: List<Inbound>, isRootTun: Boolean,\n    registerRuleSets: (List<String>, MutableList<RuleSet>) -> Unit,\n) {\n" + moved + "\n}\n"
    if sources.get(SOURCE + "fmt/ManagedRouteSrs.kt") != route_srs:
        raise SystemExit("ROOT TUN bypass SRS finalization differs from reviewed extraction")
    expected = expected[:begin] + "        finalizeManagedRouteSrs(route, inbounds, isRootTun, ::generateRuleSet)" + expected[end:]
    # 12.7e6: move the built-in head/tail without moving the non-test gate or post-merge check.
    begin = expected.index("            // built-in route rules. sing-box >= 1.13: sniff / resolve / hijack-dns")
    end = expected.index("\n            finishManagedDnsRules(dns, useFakeDns, domainListDNSDirectForce)", begin)
    original = expected[begin:end]
    moved = "\n".join(line[8:] if line.startswith("        ") else line for line in original.split("\n"))
    moved = moved.replace("    val entryInbounds = inboundPlan.entryTags\n", "", 1)
    moved = moved.replace("    val hijack = DnsHijackPolicy.plan(DataStore.hijackDns, needSniff)\n", "", 1)
    moved = moved.replace("if (DataStore.resolveDestination)", "if (resolveDestination())", 1)
    moved = moved.replace("strategy = genDomainStrategy(true)", "strategy = resolveStrategy()", 1)
    moved = moved.replace("if (DataStore.bypassLanInCore)", "if (bypassLan())", 1)
    built_in_routes = "package com.niefigger.hub.fmt\n\nimport com.google.gson.JsonArray\nimport com.niefigger.hub.SingBoxOptions.RouteOptions\nimport com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions\nimport com.niefigger.hub.utils.JavaUtil.gson\n\n/** Prepend managed route actions, append built-in tail, and capture only the DNS hijack prefix. */\ninternal fun appendManagedBuiltInRoutes(\n    route: RouteOptions, entryInbounds: List<String>, hijack: DnsHijackPolicy.Plan,\n    resolveDestination: () -> Boolean, resolveStrategy: () -> String, bypassLan: () -> Boolean,\n): JsonArray? {\n    var expectedDnsHijackHead: JsonArray? = null\n" + moved + "\n    return expectedDnsHijackHead\n}\n"
    built_in_routes_path = SOURCE + "fmt/ManagedBuiltInRoutes.kt"
    if sources.get(built_in_routes_path) != apply_parent_moves(built_in_routes, built_in_routes_path):
        raise SystemExit("Built-in route actions differ from reviewed extraction")
    expected = expected[:begin] + "            expectedDnsHijackHead = appendManagedBuiltInRoutes(\n                route, inboundPlan.entryTags, DnsHijackPolicy.plan(DataStore.hijackDns, needSniff),\n                { DataStore.resolveDestination }, { genDomainStrategy(true) }, { DataStore.bypassLanInCore },\n            ) ?: expectedDnsHijackHead" + expected[end:]
    # 12.7f1: move post-merge validation while preserving the platform SRS fence and warning at the caller.
    begin = expected.index("        if (!forTest && !forExport) {\n            ManagedInboundPolicy.validate(")
    end = expected.index("\n        ConfigBuildResult(", begin)
    original = expected[begin:end]
    moved = "\n".join(line[4:] if line.startswith("    ") else line for line in original.split("\n"))
    moved = moved.replace("        Logs.w(\"Custom JSON changed the generated DNS Hijacking rule prefix; interception may differ from settings\")", "        onHijackChanged()", 1)
    moved = moved.replace("        com.niefigger.hub.database.BackupAssets.withStableAssets {\n            ManagedSrsReferences.check(merged, NieFiggerHub.application.externalAssets)\n        }", "        checkSrs(merged)", 1)
    final_validation = "package com.niefigger.hub.fmt\n\nimport com.google.gson.JsonArray\nimport com.google.gson.JsonObject\nimport com.niefigger.hub.IPv6Mode\nimport com.niefigger.hub.bg.TunAddressPlan\n\n/** Validate the actual merged managed JSON in the original order, retaining purpose-specific gates. */\ninternal fun validateManagedConfig(\n    json: String, forTest: Boolean, forExport: Boolean, inboundPlan: ManagedInboundPolicy.Plan,\n    expectedDnsHijackHead: JsonArray, tunPlan: TunAddressPlan?, ipv6Mode: Int,\n    onHijackChanged: () -> Unit, checkSrs: (JsonObject) -> Unit,\n): JsonObject {\n" + moved + "\n    return merged\n}\n"
    if sources.get(SOURCE + "fmt/ManagedConfigValidation.kt") != final_validation:
        raise SystemExit("Final managed config validation differs from reviewed extraction")
    expected = expected[:begin] + "        val merged = validateManagedConfig(\n            json, forTest, forExport, inboundPlan, expectedDnsHijackHead, tunPlan, ipv6Mode,\n            { Logs.w(\"Custom JSON changed the generated DNS Hijacking rule prefix; interception may differ from settings\") },\n        ) { merged ->\n            com.niefigger.hub.database.BackupAssets.withStableAssets {\n                ManagedSrsReferences.check(merged, NieFiggerHub.application.externalAssets)\n            }\n        }" + expected[end:]
    # 12.7f2: extract serialization while retaining lazy per-profile access and explicit result construction.
    begin = expected.index("        val configMap = it.asMap()\n        Util.mergeJSON(configMap, proxy.requireBean().customConfigJson)\n        val json = gson.toJson(configMap)")
    original = expected[begin:begin + len("        val configMap = it.asMap()\n        Util.mergeJSON(configMap, proxy.requireBean().customConfigJson)\n        val json = gson.toJson(configMap)")]
    moved = "\n".join(line[4:] for line in original.split("\n"))
    moved = moved.replace("it.asMap()", "options.asMap()", 1)
    moved = moved.replace("proxy.requireBean().customConfigJson", "profileCustomJson()", 1)
    moved = moved.replace("val json = gson.toJson(configMap)", "return gson.toJson(configMap)", 1)
    serialization = "package com.niefigger.hub.fmt\n\nimport com.niefigger.hub.SingBoxOptions.MyOptions\nimport com.niefigger.hub.utils.JavaUtil.gson\nimport com.niefigger.hub.utils.Util\n\n/** Serialize generated options (including global Custom JSON), then apply the profile override. */\ninternal fun serializeManagedConfig(options: MyOptions, profileCustomJson: () -> String): String {\n" + moved + "\n}\n"
    serialization_path = SOURCE + "fmt/ManagedConfigSerialization.kt"
    if sources.get(serialization_path) != apply_parent_moves(serialization, serialization_path):
        raise SystemExit("Managed config serialization differs from reviewed extraction")
    expected = expected[:begin] + "        val json = serializeManagedConfig(it) { proxy.requireBean().customConfigJson }" + expected[begin + len(original):]
    expected = expected.replace("import com.niefigger.hub.utils.JavaUtil.gson\n", "", 1)
    expected = expected.replace("import com.niefigger.hub.utils.Util\n", "", 1)
    expected = apply_logging_infra_c3(expected, "fmt/ConfigBuilder.kt")
    expected = apply_network_explicit_d1(expected, "fmt/ConfigBuilder.kt")
    if sources.get(path) != apply_parent_moves(expected, path):
        raise SystemExit("ConfigBuilder entry changed without reviewed extraction")
    print("ConfigBuilder entry verified: reviewed selector allocation, chain validation, protocol dispatch, chain resolution, hop tag, traffic recording and global DNS strategy, server assembly, bootstrap domains, explicit DNS rule assembly final FakeIP/Direct rules typed route conditions route-derived DNS effective route compilation ROOT TUN SRS finalization built-in route actions post-merge validation and managed serialization extractions; remaining generator unchanged")


def verify_config_builder_purpose_entrypoints(sources):
    """Preserve the reviewed purpose selection at existing generator callers."""
    for relative, call in (
        ("bg/proto/BoxInstance.kt", "config = buildConfig(profile)"),
        ("bg/proto/ProxyInstance.kt", "if (notTmp) super.buildConfig() else config = buildConfig(profile, forSelectorCheck = true)"),
        ("bg/proto/TestInstance.kt", "config = buildConfig(profile, true)"),
        ("database/ProxyEntity.kt", "val config = buildConfig(this@ProxyEntity, forExport = true)"),
    ):
        if sources.get(SOURCE + relative, "").count(call) != 1:
            raise SystemExit("ConfigBuilder purpose entrypoint changed: " + relative)
    # Report additional explicit references for review, not a resolved call graph.
    for path, source in sorted(sources.items()):
        if re.search(r"\bcom\.niefigger\.hub\.fmt\.buildConfig\b", source):
            print("CONFIG_BUILDER_REFERENCE", path.removeprefix(SOURCE))
    print("ConfigBuilder purpose entrypoints verified: runtime, selector check, URL test, export")


def verify_config_chain_regression_registration():
    """Keep pure chain policies in host CI and preserve the app JVM gate."""
    gradle = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    preview = (ROOT / ".github/workflows/preview.yml").read_text(encoding="utf-8")
    for name in ("SelectorRoutingPolicy", "ChainTrafficMapping", "ProxyChainOrder", "ProxyChainTransportPolicy"):
        for kind, suffix in (("main", ""), ("test", "Test")):
            relative = "com/niefigger/hub/fmt/" + name + suffix + ".kt"
            path = "app/src/" + kind + "/java/" + relative
            if not (ROOT / path).is_file() or 'kotlin.include("' + relative + '")' not in gradle:
                raise SystemExit("Chain regression source missing: " + path)
            if "- " + path not in workflow:
                raise SystemExit("Chain regression trigger missing: " + path)
        if 'includeTestsMatching("com.niefigger.hub.fmt.' + name + 'Test")' not in gradle:
            raise SystemExit("Chain regression filter missing: " + name)
    for name in ("ManagedProtocolOptionsTest", "ProxyChainBuildValidationTest"):
        path = "app/src/test/java/com/niefigger/hub/fmt/" + name + ".kt"
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("App chain regression missing: " + name)
    if "app:testPreviewReleaseUnitTest --rerun" not in preview:
        raise SystemExit("Missing Android Preview JVM regression invocation")
    print("Config chain regression registration verified: four isolated policy classes and app JVM gate")


def verify_dns_regression_registration():
    """Distinguish isolated host policies from typed Android Preview tests."""
    gradle = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    preview = (ROOT / ".github/workflows/preview.yml").read_text(encoding="utf-8")
    for kind, name in (("main", "DnsRuleStrategy"), ("test", "DnsRuleStrategyTest"),
                       ("main", "DnsHijackPolicy"), ("test", "DnsHijackPolicyTest")):
        path = layout_path("app/src/" + kind + "/java/com/niefigger/hub/fmt/" + name + ".kt")
        relative = path.split("/java/", 1)[1]
        if not (ROOT / path).is_file() or 'kotlin.include("' + relative + '")' not in gradle:
            raise SystemExit("Isolated DNS regression source missing: " + path)
        if kind == "test" and 'includeTestsMatching("' + package_for(path) + '.' + name + '")' not in gradle:
            raise SystemExit("Isolated DNS regression filter missing: " + name)
        if name.startswith("DnsRuleStrategy") and "- " + path not in workflow:
            raise SystemExit("DNS strategy regression trigger missing: " + path)
    for kind, names in (
        ("main", ("DnsServerFmt", "BootstrapDnsPolicy", "ManagedDnsRules", "ManagedDnsFinalization")),
        ("test", ("DnsServerAddressTest", "BootstrapDnsPolicyTest", "ManagedDnsRulesTest", "ManagedDnsFinalizationTest")),
    ):
        for name in names:
            path = layout_path("app/src/" + kind + "/java/com/niefigger/hub/fmt/" + name + ".kt")
            relative = path.split("/java/", 1)[1]
            if not (ROOT / path).is_file() or "- " + path not in workflow:
                raise SystemExit("Typed DNS regression source or trigger missing: " + path)
            if 'kotlin.include("' + relative + '")' in gradle:
                raise SystemExit("Typed Android DNS source incorrectly assigned to host suite: " + path)
    if "app:testPreviewReleaseUnitTest --rerun" not in preview or "inputs.run_unit_tests" not in preview:
        raise SystemExit("Missing Android Preview DNS JVM regression invocation")
    print("DNS regression registration verified: isolated strategy/hijack and four typed Android test classes")


def verify_route_regression_registration():
    """Typed route compilation tests belong to the Android Preview JVM suite."""
    gradle = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    preview = (ROOT / ".github/workflows/preview.yml").read_text(encoding="utf-8")
    for kind, name in (("main", "ManagedRouteConditions"), ("test", "ManagedRouteConditionsTest"),
                       ("main", "RouteDerivedDnsRules"), ("test", "RouteDerivedDnsRulesTest"),
                       ("main", "ManagedRouteCompilation"), ("test", "ManagedRouteCompilationTest"),
                       ("main", "ManagedRouteSrs"), ("test", "ManagedRouteSrsTest"),
                       ("main", "ManagedBuiltInRoutes"), ("test", "ManagedBuiltInRoutesTest")):
        relative = "com/niefigger/hub/fmt/" + name + ".kt"
        path = "app/src/" + kind + "/java/" + relative
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Typed route regression source or trigger missing: " + path)
        if 'kotlin.include("' + relative + '")' in gradle:
            raise SystemExit("Typed Android route source incorrectly assigned to host suite: " + path)
    if "app:testPreviewReleaseUnitTest --rerun" not in preview or "inputs.run_unit_tests" not in preview:
        raise SystemExit("Missing Android Preview route JVM regression invocation")
    print("Typed route conditions, route-derived DNS effective route compilation ROOT TUN SRS and built-in route actions regression registration verified")


def verify_config_finalization_regression_registration():
    """Keep typed finalization tests in the Android Preview JVM suite."""
    gradle = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    preview = (ROOT / ".github/workflows/preview.yml").read_text(encoding="utf-8")
    for kind, name in (("main", "ManagedConfigValidation"), ("test", "ManagedConfigValidationTest"),
                       ("main", "ManagedConfigSerialization"), ("test", "ManagedConfigSerializationTest")):
        relative = "com/niefigger/hub/fmt/" + name + ".kt"
        path = "app/src/" + kind + "/java/" + relative
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Finalization regression source or trigger missing: " + path)
        if 'kotlin.include("' + relative + '")' in gradle:
            raise SystemExit("Typed finalization source incorrectly assigned to host suite: " + path)
    if "app:testPreviewReleaseUnitTest --rerun" not in preview or "inputs.run_unit_tests" not in preview:
        raise SystemExit("Missing Android Preview finalization JVM regression invocation")
    print("Managed config finalization regression registration verified")


def reconstruct_backup_preference_merge(expected, sources):
    # 12.8f2: move only preference preparation, keeping all snapshots and writes in place.
    start = "            val newSettings = if (changePreferences) {\n"
    stop = "\n\n            fun replaceDatabase("
    suffix = "\n            } else emptyList()"
    begin = expected.index(start)
    end = expected.index(stop, begin)
    original = expected[begin:end]
    if not original.endswith(suffix):
        raise SystemExit("Backup preference preparation boundary changed")
    moved = original[len(start):-len(suffix)]
    moved = moved.replace("HubDatabase.proxyDao.getAll()", "readProfiles()", 1)
    moved = moved.replace("HubDatabase.groupDao.allGroups()", "readGroups()", 1)
    moved = moved.replace("rows.values.toList()", "return rows.values.toList()", 1)
    moved = "\n".join(line[8:] if line.startswith("        ") else line for line in moved.split("\n"))
    preference_merge = "package com.niefigger.hub.database\n\nimport com.niefigger.hub.Key\nimport com.niefigger.hub.database.preference.KeyValuePair\n\n/** Prepare replacement preference rows before any destructive restore writes. */\ninternal object BackupPreferenceMerge {\n    fun prepare(\n        plan: BackupImportPlan,\n        oldSettings: List<KeyValuePair>,\n        replaceProfiles: Boolean,\n        readProfiles: () -> List<ProxyEntity>,\n        readGroups: () -> List<ProxyGroup>,\n    ): List<KeyValuePair> {\n" + moved + "\n    }\n}\n"
    if sources.get(SOURCE + "database/BackupPreferenceMerge.kt") != preference_merge:
        raise SystemExit("Backup preference merge differs from reviewed extraction")
    expected = expected[:begin] + "            val newSettings = if (changePreferences) {\n                BackupPreferenceMerge.prepare(plan, oldSettings, replaceProfiles,\n                    readProfiles = { HubDatabase.proxyDao.getAll() },\n                    readGroups = { HubDatabase.groupDao.allGroups() },\n                )\n            } else emptyList()" + expected[end:]
    expected = expected.replace("import com.niefigger.hub.Key\n", "", 1)
    return expected


def verify_subscription_storage_entry(sources):
    """Freeze the inventory until each subscription/storage extraction is reviewed."""
    ref = "0e0afe281743dca8c74ee35e2450123c1c3f8f29"
    for relative in (
        "group/RawUpdater.kt", "group/GroupUpdater.kt",
        "group/SubscriptionDependencyPolicy.kt", "group/SubscriptionRefreshLease.kt",
        "group/SubscriptionRefreshPolicy.kt", "group/SubscriptionSchedulePolicy.kt",
        "bg/SubscriptionUpdater.kt", "database/ProfileManager.kt",
        "database/GroupManager.kt", "database/ProxyRemovalGuard.kt",
        "database/ProxyEntity.kt", "database/ProxyGroup.kt",
        "database/SubscriptionBean.java", "database/HubDatabase.kt",
        "database/BackupRestore.kt",
    ):
        path = SOURCE + relative
        expected = git("show", ref + ":" + path)
        if relative == "group/RawUpdater.kt":
            # 12.8b1: preserve the public parser entry and the exact moved recursive body.
            begin = expected.index("    fun parseJSON(json: Any, fileName: String = \"\"): List<AbstractBean> {")
            original = expected[begin:-2]
            parser = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.fmt.AbstractBean\nimport com.niefigger.hub.fmt.ProfileJsonNames\nimport com.niefigger.hub.fmt.config.ConfigBean\nimport com.niefigger.hub.fmt.hysteria.parseHysteria1Json\nimport com.niefigger.hub.fmt.shadowsocks.parseShadowsocks\nimport com.niefigger.hub.fmt.trojan_go.parseTrojanGo\nimport com.niefigger.hub.fmt.v2ray.XrayJsonImport\nimport com.niefigger.hub.ktx.*\nimport org.json.JSONArray\nimport org.json.JSONObject\n\n/** JSON profile parsing independent of subscription download and persistence. */\ninternal object SubscriptionJsonParser {\n" + original + "}\n"
            parser = apply_format_defaults_caller(parser, "group/SubscriptionJsonParser.kt")
            parser = apply_format_json_caller(parser, "group/SubscriptionJsonParser.kt")
            if sources.get(layout_path(SOURCE + "group/SubscriptionJsonParser.kt")) != apply_utils_caller(parser, SOURCE + "group/SubscriptionJsonParser.kt"):
                raise SystemExit("Subscription JSON parser differs from reviewed extraction")
            expected = expected[:begin] + "    fun parseJSON(json: Any, fileName: String = \"\"): List<AbstractBean> =\n        SubscriptionJsonParser.parseJSON(json, fileName)\n" + "}\n"
            expected = expected.replace("import com.niefigger.hub.fmt.hysteria.parseHysteria1Json\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.shadowsocks.parseShadowsocks\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.trojan_go.parseTrojanGo\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.config.ConfigBean\n", "", 1)
            # 12.8b2: preserve the YAML catch and shared accumulator at the dispatch site.
            begin = expected.index("                val yaml = Yaml().apply {")
            end = expected.index("\n            } catch (e: YAMLException)", begin)
            original = expected[begin:end]
            moved = "\n".join(line[8:] if line.startswith("            ") else line for line in original.split("\n"))
            cipher_begin = expected.index("    fun clashCipher(cipher: String): String {")
            cipher_end = expected.index("\n\n    fun parseWireGuard", cipher_begin)
            cipher = expected[cipher_begin:cipher_end]
            clash = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.R\nimport com.niefigger.hub.fmt.AbstractBean\nimport com.niefigger.hub.fmt.http.HttpBean\nimport com.niefigger.hub.fmt.hysteria.HysteriaBean\nimport com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean\nimport com.niefigger.hub.fmt.socks.SOCKSBean\nimport com.niefigger.hub.fmt.trojan.TrojanBean\nimport com.niefigger.hub.fmt.tuic.TuicBean\nimport com.niefigger.hub.fmt.v2ray.StandardV2RayBean\nimport com.niefigger.hub.fmt.v2ray.VMessBean\nimport com.niefigger.hub.fmt.v2ray.isTLS\nimport com.niefigger.hub.fmt.v2ray.setTLS\nimport com.niefigger.hub.fmt.anytls.AnyTLSBean\nimport org.yaml.snakeyaml.TypeDescription\nimport org.yaml.snakeyaml.Yaml\nimport com.niefigger.hub.ktx.*\n\n/** Decode Clash YAML into the caller's existing list; format fallback stays in RawUpdater. */\ninternal object SubscriptionClashParser {\n    @Suppress(\"UNCHECKED_CAST\")\n    fun parse(text: String, proxies: MutableList<AbstractBean>): List<AbstractBean> {\n" + moved + "\n    }\n\n" + cipher + "\n}\n"
            clash = apply_network_wildcard_e2(clash, "group/SubscriptionClashParser.kt")
            if sources.get(layout_path(SOURCE + "group/SubscriptionClashParser.kt")) != apply_utils_caller(clash, SOURCE + "group/SubscriptionClashParser.kt"):
                raise SystemExit("Subscription Clash parser differs from reviewed extraction")
            expected = expected[:begin] + "                return SubscriptionClashParser.parse(text, proxies)" + expected[end:]
            expected = expected.replace(cipher, "    fun clashCipher(cipher: String): String = SubscriptionClashParser.clashCipher(cipher)", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.http.HttpBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.hysteria.HysteriaBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.socks.SOCKSBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.trojan.TrojanBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.tuic.TuicBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.v2ray.StandardV2RayBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.v2ray.VMessBean\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.v2ray.isTLS\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.v2ray.setTLS\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.anytls.AnyTLSBean\n", "", 1)
            expected = expected.replace("import org.yaml.snakeyaml.TypeDescription\n", "", 1)
            expected = expected.replace("import org.yaml.snakeyaml.Yaml\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.naive.NaiveBean\n", "", 1)
            # 12.8b3: move the format dispatch and WireGuard entry, keeping the public facade.
            begin = expected.index("    @Suppress(\"UNCHECKED_CAST\")\n    suspend fun parseRaw(")
            end = expected.index("\n\n    fun clashCipher", begin)
            original = expected[begin:end]
            moved = original.replace("parseJSON(jsonCandidate, fileName)", "SubscriptionJsonParser.parseJSON(jsonCandidate, fileName)", 1)
            wg_begin = expected.index("    fun parseWireGuard(conf: String): List<WireGuardBean> {")
            wg_end = expected.index("\n\n    fun parseJSON", wg_begin)
            wg = expected[wg_begin:wg_end]
            dispatch = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.fmt.AbstractBean\nimport com.niefigger.hub.fmt.v2ray.XrayJsonImport\nimport com.niefigger.hub.fmt.wireguard.WireGuardBean\nimport com.niefigger.hub.fmt.ProfileJsonNames\nimport com.niefigger.hub.fmt.v2ray.parseV2Ray\nimport org.json.JSONArray\nimport org.json.JSONObject\nimport org.json.JSONTokener\nimport org.yaml.snakeyaml.error.YAMLException\nimport com.niefigger.hub.ktx.*\n\n/** Format dispatch shared by subscription refresh and manual profile import. */\ninternal object SubscriptionFormatParser {\n" + moved + "\n\n" + wg + "\n}\n"
            dispatch = apply_logging_wildcard_d3(dispatch, "group/SubscriptionFormatParser.kt")
            dispatch = apply_format_base64_caller(dispatch, "group/SubscriptionFormatParser.kt")
            dispatch = apply_format_profile_caller(dispatch, "group/SubscriptionFormatParser.kt")
            if sources.get(layout_path(SOURCE + "group/SubscriptionFormatParser.kt")) != apply_utils_caller(dispatch, SOURCE + "group/SubscriptionFormatParser.kt"):
                raise SystemExit("Subscription format dispatch differs from reviewed extraction")
            expected = expected[:begin] + "    @Suppress(\"UNCHECKED_CAST\")\n    suspend fun parseRaw(text: String, fileName: String = \"\", onXrayChains: ((List<XrayJsonImport.ImportedChain>) -> Unit)? = null, onXrayProfiles: (() -> Unit)? = null): List<AbstractBean>? =\n        SubscriptionFormatParser.parseRaw(text, fileName, onXrayChains, onXrayProfiles)" + expected[end:]
            expected = expected.replace(wg, "    fun parseWireGuard(conf: String): List<WireGuardBean> = SubscriptionFormatParser.parseWireGuard(conf)", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.ProfileJsonNames\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.v2ray.parseV2Ray\n", "", 1)
            expected = expected.replace("import org.json.JSONArray\n", "", 1)
            expected = expected.replace("import org.json.JSONObject\n", "", 1)
            expected = expected.replace("import org.json.JSONTokener\n", "", 1)
            expected = expected.replace("import org.yaml.snakeyaml.error.YAMLException\n", "", 1)
            # 12.8c1: extract acquisition only; retain previous name/link capture, preparation and transaction.
            begin = expected.index("        var proxies: List<AbstractBean>\n")
            end = expected.index("\n\n        require(proxies.isNotEmpty())", begin)
            original = expected[begin:end]
            moved = original.replace("parseRaw(contentText)", "SubscriptionFormatParser.parseRaw(contentText)", 1)
            moved = moved.replace("parseRaw(Util.getStringBox(response.contentString))", "SubscriptionFormatParser.parseRaw(Util.getStringBox(response.contentString))", 1)
            acquisition = "package com.niefigger.hub.group\n\nimport android.annotation.SuppressLint\nimport androidx.core.net.toUri\nimport com.niefigger.hub.R\nimport com.niefigger.hub.database.DataStore\nimport com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.database.SubscriptionBean\nimport com.niefigger.hub.fmt.AbstractBean\nimport com.niefigger.hub.ktx.*\nimport com.niefigger.hub.utils.Util\nimport libcore.Libcore\n\n/** Acquire and parse subscription content before refresh preparation or persistence. */\ninternal object SubscriptionAcquisition {\n    @SuppressLint(\"Recycle\")\n    suspend fun load(\n        proxyGroup: ProxyGroup, subscription: SubscriptionBean, link: String,\n    ): List<AbstractBean> {\n" + moved + "\n        return proxies\n    }\n}\n"
            # 12.8c2: preserve lazy header reads and the original metadata mutation order.
            metadata_begin = acquisition.index("            subscription.subscriptionUserinfo =\n")
            metadata_end = acquisition.index("\n        }\n        return proxies", metadata_begin)
            metadata_original = acquisition[metadata_begin:metadata_end]
            metadata_body = "\n".join(line[4:] if line.startswith("            ") else line for line in metadata_original.split("\n"))
            metadata_body = metadata_body.replace("Util.getStringBox(response.getHeader(\"Subscription-Userinfo\"))", "readHeader(\"Subscription-Userinfo\")", 1)
            metadata_body = metadata_body.replace("Util.getStringBox(response.getHeader(\"content-disposition\"))", "readHeader(\"content-disposition\")", 1)
            metadata = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.database.SubscriptionBean\nimport com.niefigger.hub.utils.Util\n\n/** Apply HTTP metadata after parsing, reading optional headers only when needed. */\ninternal object SubscriptionResponseMetadata {\n    fun apply(\n        proxyGroup: ProxyGroup,\n        subscription: SubscriptionBean,\n        readHeader: (String) -> String,\n    ) {\n" + metadata_body + "\n    }\n}\n"
            metadata_path = SOURCE + "group/SubscriptionResponseMetadata.kt"
            if sources.get(layout_path(metadata_path)) != apply_parent_moves(metadata, metadata_path):
                raise SystemExit("Subscription response metadata differs from reviewed extraction")
            acquisition = acquisition[:metadata_begin] + "            SubscriptionResponseMetadata.apply(proxyGroup, subscription) { header ->\n                Util.getStringBox(response.getHeader(header))\n            }" + acquisition[metadata_end:]
            acquisition = apply_network_wildcard_e2(acquisition, "group/SubscriptionAcquisition.kt")
            if sources.get(layout_path(SOURCE + "group/SubscriptionAcquisition.kt")) != apply_utils_caller(acquisition, SOURCE + "group/SubscriptionAcquisition.kt"):
                raise SystemExit("Subscription acquisition differs from reviewed extraction")
            expected = expected[:begin] + "        val proxies = SubscriptionAcquisition.load(proxyGroup, subscription, link)" + expected[end:]
            expected = expected.replace("    @SuppressLint(\"Recycle\")\n", "", 1)
            expected = expected.replace("import android.annotation.SuppressLint\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.R\n", "", 1)
            expected = expected.replace("import libcore.Libcore\n", "", 1)
            expected = expected.replace("import com.niefigger.hub.utils.Util\n", "", 1)
            expected = expected.replace("import androidx.core.net.toUri\n", "", 1)
            # 12.8c3: move the pre-transaction preparation without changing the resolver owner.
            begin = expected.index("        require(proxies.isNotEmpty()) { \"Subscription contains no valid profiles\" }")
            end = expected.index("\n        val duplicate = prepared.duplicates", begin)
            original = expected[begin:end]
            preparation = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.database.SubscriptionBean\nimport com.niefigger.hub.fmt.AbstractBean\n\n/** Prepare parsed profiles before acquiring the persistence fences. */\ninternal object SubscriptionPreparation {\n    suspend fun prepare(\n        proxies: List<AbstractBean>,\n        proxyGroup: ProxyGroup,\n        subscription: SubscriptionBean,\n        forceResolve: suspend (List<AbstractBean>, Long?) -> Unit,\n    ): SubscriptionRefreshPolicy.Prepared {\n" + original.replace("val prepared = SubscriptionRefreshPolicy.prepare", "return SubscriptionRefreshPolicy.prepare", 1) + "\n    }\n}\n"
            policy_path = SOURCE + "group/SubscriptionPreparation.kt"
            if sources.get(layout_path(policy_path)) != apply_parent_moves(preparation, policy_path):
                raise SystemExit("Subscription preparation differs from reviewed extraction")
            expected = expected[:begin] + "        val prepared = SubscriptionPreparation.prepare(proxies, proxyGroup, subscription) { profiles, groupId ->\n            forceResolve(profiles, groupId)\n        }" + expected[end:]
            # 12.8d1: keep the DB read and cancellation checkpoint inside the original transaction.
            begin = expected.index("            val current = HubDatabase.groupDao.getById(proxyGroup.id)")
            end = expected.index("\n            val exists = HubDatabase.proxyDao.getByGroup(proxyGroup.id)", begin)
            original = expected[begin:end]
            moved = original.replace("val current = HubDatabase.groupDao.getById(proxyGroup.id)", "val current = freshGroup", 1)
            moved = moved.replace("ProcessRuntimeState.serviceState.connected", "isConnected()", 1)
            moved = "\n".join(line[4:] if line.startswith("    ") else line for line in moved.split("\n"))
            admission = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.database.SubscriptionBean\n\n/** Validate the freshly read subscription inside the caller's existing transaction. */\ninternal object SubscriptionRefreshAdmission {\n    fun requireCurrent(\n        freshGroup: ProxyGroup?,\n        subscription: SubscriptionBean,\n        link: String,\n        byUser: Boolean,\n        isConnected: () -> Boolean,\n    ): Pair<ProxyGroup, SubscriptionBean> {\n" + moved + "\n        return current to settings\n    }\n}\n"
            policy_path = SOURCE + "group/SubscriptionRefreshAdmission.kt"
            if sources.get(layout_path(policy_path)) != apply_parent_moves(admission, policy_path):
                raise SystemExit("Subscription refresh admission differs from reviewed extraction")
            expected = expected[:begin] + "            val (current, settings) = SubscriptionRefreshAdmission.requireCurrent(\n                HubDatabase.groupDao.getById(proxyGroup.id), subscription, link, byUser\n            ) { ProcessRuntimeState.serviceState.connected }" + expected[end:]
            # 12.8d2: retain lazy snapshots and dependency validation before the first write.
            begin = expected.index("            if (plan.removed.isNotEmpty()) {\n")
            end = expected.index("\n            val toUpdate = ArrayList<ProxyEntity>()", begin)
            original = expected[begin:end]
            moved = original
            moved = moved.replace("if (plan.removed.isNotEmpty())", "if (removed.isNotEmpty())", 1)
            moved = moved.replace("plan.removed, HubDatabase.proxyDao.getAll()", "removed, readProfiles()", 1)
            moved = moved.replace("                val routes = RouteProfiles.backupSnapshot()\n                val routeRules = routes.profiles.flatMap { snapshot ->\n                    snapshot.rules.map { snapshot.name to it }\n                }", "                val routeRules = readRouteRules()", 1)
            moved = moved.replace("HubDatabase.groupDao.allGroups()", "readGroups()", 1)
            moved = "\n".join(line[4:] if line.startswith("    ") else line for line in moved.split("\n"))
            removal = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.database.RuleEntity\n\n/** Validate removals before mutations, using snapshots read under the caller's fences. */\ninternal object SubscriptionRemovalValidation {\n    fun requireSafe(\n        removed: List<ProxyEntity>,\n        readRouteRules: () -> List<Pair<String, RuleEntity>>,\n        readProfiles: () -> List<ProxyEntity>,\n        readGroups: () -> List<ProxyGroup>,\n    ) {\n" + moved + "\n    }\n}\n"
            policy_path = SOURCE + "group/SubscriptionRemovalValidation.kt"
            if sources.get(layout_path(policy_path)) != apply_parent_moves(removal, policy_path):
                raise SystemExit("Subscription removal validation differs from reviewed extraction")
            expected = expected[:begin] + "            SubscriptionRemovalValidation.requireSafe(\n                plan.removed,\n                readRouteRules = {\n                    val routes = RouteProfiles.backupSnapshot()\n                    routes.profiles.flatMap { snapshot ->\n                        snapshot.rules.map { snapshot.name to it }\n                    }\n                },\n                readProfiles = { HubDatabase.proxyDao.getAll() },\n                readGroups = { HubDatabase.groupDao.allGroups() },\n            )" + expected[end:]
            # 12.8d3: keep one report per refresh and the same mutation sequence under Room.
            fields_begin = expected.index("        val added = mutableListOf<String>()")
            fields_end = expected.index("\n        // Route profiles and subscription removals", fields_begin)
            fields = expected[fields_begin:fields_end]
            begin = expected.index("            val toUpdate = ArrayList<ProxyEntity>()")
            end = expected.index("\n\n            // Keep user edits to group name", begin)
            original = expected[begin:end]
            moved = original
            moved = moved.replace("HubDatabase.proxyDao.addProxy(", "addProxy(", 1)
            moved = moved.replace("HubDatabase.proxyDao.updateProxy(toUpdate)", "updateProxy(toUpdate)", 1)
            moved = moved.replace("HubDatabase.proxyDao.deleteProxy(plan.removed)", "deleteProxy(plan.removed)", 1)
            moved = moved.replace("HubDatabase.proxyDao.countByGroup(proxyGroup.id)", "countByGroup(proxyGroup.id)", 1)
            moved = "\n".join(line[4:] if line.startswith("    ") else line for line in moved.split("\n"))
            fields = "\n".join(line[4:] if line.startswith("    ") else line for line in fields.split("\n"))
            mutation = "package com.niefigger.hub.group\n\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.database.ProxyGroup\n\n/** Apply an admitted refresh plan inside the caller's existing Room transaction.\n * One accumulator per refresh; the caller publishes results only after commit.\n */\ninternal class SubscriptionRefreshMutation {\n" + fields + "\n\n    fun apply(\n        proxyGroup: ProxyGroup,\n        plan: SubscriptionRefreshPolicy.Plan,\n        localChains: List<ProxyEntity>,\n        addProxy: (ProxyEntity) -> Long,\n        updateProxy: (List<ProxyEntity>) -> Unit,\n        deleteProxy: (List<ProxyEntity>) -> Unit,\n        countByGroup: (Long) -> Long,\n    ) {\n" + moved + "\n    }\n}\n"
            policy_path = SOURCE + "group/SubscriptionRefreshMutation.kt"
            if sources.get(layout_path(policy_path)) != apply_parent_moves(mutation, policy_path):
                raise SystemExit("Subscription refresh mutation differs from reviewed extraction")
            expected = expected[:begin] + "            mutation.apply(proxyGroup, plan, localChains,\n                addProxy = { HubDatabase.proxyDao.addProxy(it) },\n                updateProxy = { HubDatabase.proxyDao.updateProxy(it) },\n                deleteProxy = { HubDatabase.proxyDao.deleteProxy(it) },\n                countByGroup = { HubDatabase.proxyDao.countByGroup(it) },\n            )" + expected[end:]
            expected = expected[:fields_begin] + "        val mutation = SubscriptionRefreshMutation()" + expected[fields_end:]
            expected = expected.replace("if (DataStore.selectedProxy in deletedIds)", "if (DataStore.selectedProxy in mutation.deletedIds)", 1)
            expected = expected.replace("if (changed > 0 || reordered || previousGroupName != proxyGroup.name)", "if (mutation.changed > 0 || mutation.reordered || previousGroupName != proxyGroup.name)", 1)
            expected = expected.replace("NieFiggerHub.notifySelectorChanged(listOf(proxyGroup.id), changedIds,", "NieFiggerHub.notifySelectorChanged(listOf(proxyGroup.id), mutation.changedIds,", 1)
            expected = expected.replace("proxyGroup, changed, added, updated, deleted, duplicate, byUser", "proxyGroup, mutation.changed, mutation.added, mutation.updated, mutation.deleted, duplicate, byUser", 1)
        elif relative == "database/ProfileManager.kt":
            # 12.8e2: extract the exact comparison; preserve single/bulk call positions.
            begin = expected.index("    private fun configurationChanged(old: ProxyEntity?, updated: ProxyEntity): Boolean =")
            end = expected.index("\n\n    suspend fun updateProfile(profile: ProxyEntity)", begin)
            original = expected[begin:end]
            comparison = "package com.niefigger.hub.database\n\n/** Configuration-change detection independent of profile persistence and notifications. */\ninternal object ProfileConfigurationChange {\n" + original.replace("private fun configurationChanged", "fun configurationChanged", 1) + "\n}\n"
            if sources.get(SOURCE + "database/ProfileConfigurationChange.kt") != comparison:
                raise SystemExit("Profile configuration comparison differs from reviewed extraction")
            expected = expected[:begin] + expected[end + 2:]
            expected = expected.replace("if (configurationChanged(old, profile))", "if (ProfileConfigurationChange.configurationChanged(old, profile))", 1)
            expected = expected.replace("profiles.filter { configurationChanged(old[it.id], it) }", "profiles.filter { ProfileConfigurationChange.configurationChanged(old[it.id], it) }", 1)
            # 12.8e3: preserve identity-based insertion and caller-owned transaction.
            fields = "        val ids = java.util.IdentityHashMap<AbstractBean, Long>()\n        val created = ArrayList<ProxyEntity>()"
            begin = expected.index("                val group = HubDatabase.groupDao.getById(groupId) ?: error(\"Import group not found\")")
            end = expected.index("\n            }\n        }\n        NieFiggerHub.notifySelectorChanged(listOf(groupId), created.map { it.id })", begin)
            original = expected[begin:end]
            moved = original
            moved = moved.replace("HubDatabase.groupDao.getById(groupId)", "readGroup(groupId)", 1)
            moved = moved.replace("HubDatabase.proxyDao.nextOrder(groupId)", "nextOrder(groupId)", 1)
            moved = moved.replace("HubDatabase.proxyDao.addProxy(entity)", "addProxy(entity)", 1)
            moved = "\n".join(line[8:] if line.startswith("        ") else line for line in moved.split("\n"))
            import_fields = "\n".join(line[4:] if line.startswith("    ") else line for line in fields.split("\n")).replace("    val ids", "    private val ids", 1)
            imported = "package com.niefigger.hub.database\n\nimport com.niefigger.hub.fmt.AbstractBean\nimport com.niefigger.hub.fmt.internal.ChainBean\nimport com.niefigger.hub.fmt.v2ray.XrayJsonImport\nimport com.niefigger.hub.ktx.applyDefaultValues\n\n/** One import session; the caller owns the boot fence, Room transaction and notifications. */\ninternal class ImportedChainInsertion {\n" + import_fields + "\n\n    fun insertAll(\n        groupId: Long,\n        beans: List<AbstractBean>,\n        chains: List<XrayJsonImport.ImportedChain>,\n        readGroup: (Long) -> ProxyGroup?,\n        nextOrder: (Long) -> Long?,\n        addProxy: (ProxyEntity) -> Long,\n    ) {\n" + moved + "\n    }\n}\n"
            imported = apply_format_defaults_caller(imported, "database/ImportedChainInsertion.kt")
            if sources.get(SOURCE + "database/ImportedChainInsertion.kt") != imported:
                raise SystemExit("Imported chain insertion differs from reviewed extraction")
            expected = expected[:begin] + "                insertion.insertAll(groupId, beans, chains,\n                    readGroup = { HubDatabase.groupDao.getById(it) },\n                    nextOrder = { HubDatabase.proxyDao.nextOrder(it) },\n                    addProxy = { HubDatabase.proxyDao.addProxy(it) },\n                )" + expected[end:]
            expected = expected.replace("        val ids = java.util.IdentityHashMap<AbstractBean, Long>()\n        val created = ArrayList<ProxyEntity>()", "        val insertion = ImportedChainInsertion()", 1)
            expected = expected.replace("created.map { it.id }", "insertion.created.map { it.id }", 1)
            expected = expected.replace("for (entity in created) iterator { onAdd(entity) }", "for (entity in insertion.created) iterator { onAdd(entity) }", 1)
            expected = expected.replace("import com.niefigger.hub.fmt.internal.ChainBean\n", "", 1)
            # 12.8e4: move the exact protected deletion, retaining callback and commit boundaries.
            begin = expected.index("        val removed = RouteProfiles.withDependencyFence {\n")
            end = expected.index("\n        if (removed.isEmpty()) return removed", begin)
            original = expected[begin:end]
            body = original[len("        val removed = RouteProfiles.withDependencyFence {\n"):-len("\n        }")]
            tx_begin = body.index("                com.niefigger.hub.bg.root.RootBootInputs.change {")
            tx_end = body.index("\n            }\n            if (existing.any", tx_begin)
            tx = body[tx_begin:tx_end]
            count_begin = tx.index("                        check(HubDatabase.proxyDao.deleteProxy(existing) == existing.size) {")
            count_end = tx.index("\n                    }", count_begin)
            count_body = tx[count_begin:count_end]
            moved = body
            moved = moved.replace("HubDatabase.proxyDao.getEntities(ids.distinct())", "readProfiles(ids.distinct())", 1)
            moved = moved.replace("ProxyRemovalGuard.check(existing)", "checkDependencies(existing)", 1)
            moved = moved.replace(tx, "                deleteTransaction(existing)", 1)
            moved = moved.replace("if (existing.any { it.id == DataStore.selectedProxy }) DataStore.selectedProxy = 0L", "if (existing.any { it.id == selectedProxy() }) clearSelectedProxy()", 1)
            moved = moved.replace("\n            existing", "\n            return existing", 1)
            moved = "\n".join(line[4:] if line.startswith("    ") else line for line in moved.split("\n"))
            actual_tx = tx.replace(count_body, "                        requireDeletedCount(existing, HubDatabase.proxyDao.deleteProxy(existing))", 1)
            count_body = count_body.replace("HubDatabase.proxyDao.deleteProxy(existing)", "deleted", 1)
            count_body = "\n".join(line[16:] if line.startswith("                ") else line for line in count_body.split("\n"))
            removal = "package com.niefigger.hub.database\n\n/** Remove profiles under the original dependency and boot fences, without publishing events. */\ninternal object ProfileRemoval {\n    fun remove(ids: List<Long>): List<ProxyEntity> = RouteProfiles.withDependencyFence {\n        removeWithinFence(ids,\n            readProfiles = { HubDatabase.proxyDao.getEntities(it) },\n            checkDependencies = { ProxyRemovalGuard.check(it) },\n            deleteTransaction = { existing ->\n" + actual_tx + "\n            },\n            selectedProxy = { DataStore.selectedProxy },\n            clearSelectedProxy = { DataStore.selectedProxy = 0L },\n        )\n    }\n\n    /** Called while the dependency fence is held; deletion callback owns commit. */\n    internal fun removeWithinFence(\n        ids: List<Long>,\n        readProfiles: (List<Long>) -> List<ProxyEntity>,\n        checkDependencies: (List<ProxyEntity>) -> Unit,\n        deleteTransaction: (List<ProxyEntity>) -> Unit,\n        selectedProxy: () -> Long,\n        clearSelectedProxy: () -> Unit,\n    ): List<ProxyEntity> {\n" + moved + "\n    }\n\n    internal fun requireDeletedCount(existing: List<ProxyEntity>, deleted: Int) {\n" + count_body + "\n    }\n}\n"
            # 12.10f3b: keep the original bulk removal, add the confirmed editor target.
            anchor = "    /** Called while the dependency fence is held; deletion callback owns commit. */"
            if removal.count(anchor) != 1:
                raise SystemExit("Missing historical bound removal anchor")
            removal = removal.replace(anchor, "    /** Editor confirmation is bound to a particular profile and group at commit time. */\n    fun removeBound(profileId: Long, groupId: Long): List<ProxyEntity> = RouteProfiles.withDependencyFence {\n        val removed = com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {\n            HubDatabase.instance.runInTransaction(java.util.concurrent.Callable {\n                removeBoundWithinTransaction(profileId, groupId,\n                    read = { HubDatabase.proxyDao.getById(it) },\n                    checkDependencies = { ProxyRemovalGuard.check(it) },\n                    delete = { HubDatabase.proxyDao.deleteProxy(it) },\n                )\n            })\n        }\n        if (removed.any { it.id == DataStore.selectedProxy }) DataStore.selectedProxy = 0L\n        removed\n    }\n\n    /** Read, validate dependencies and delete while the same Room transaction is held. */\n    internal fun removeBoundWithinTransaction(\n        profileId: Long, groupId: Long,\n        read: (Long) -> ProxyEntity?,\n        checkDependencies: (List<ProxyEntity>) -> Unit,\n        delete: (List<ProxyEntity>) -> Int,\n    ): List<ProxyEntity> {\n        if (profileId == 0L) throw ProfileEditConflict()\n        val current = read(profileId) ?: throw ProfileEditConflict()\n        if (current.id != profileId || current.groupId != groupId) throw ProfileEditConflict()\n        val rows = listOf(current)\n        checkDependencies(rows)\n        if (delete(rows) != 1) throw ProfileEditConflict()\n        return rows\n    }\n\n" + anchor, 1)
            if sources.get(SOURCE + "database/ProfileRemoval.kt") != removal:
                raise SystemExit("Profile removal differs from reviewed extraction")
            expected = expected[:begin] + "        val removed = ProfileRemoval.remove(ids)" + expected[end:]
            # 12.8e6a: move rule mutations with original fence, transaction and event boundaries.
            parts = []
            for signature, stop, helper_signature, call in [["    suspend fun createRule(","\n        NieFiggerHub.notifyRoutingChanged()","create(rule: RuleEntity, expectedProfile: String?)","create(rule, expectedProfile)"],["    internal fun reorderRules(","\n    }\n\n    suspend fun updateRule","reorder(profileId: String, expected: List<RuleOrderPolicy.Entry>, desired: List<Long>)","reorder(profileId, expected, desired)"],["    suspend fun updateRule(","\n        NieFiggerHub.notifyRoutingChanged()","update(rule: RuleEntity, expectedProfile: String?, expectedRule: RuleEntity?)","update(rule, expectedProfile, expectedRule)"],["    suspend fun deleteRule(","\n        NieFiggerHub.notifyRoutingChanged()","delete(ruleId: Long, expectedProfile: String?, expectedRule: RuleEntity?)","delete(ruleId, expectedProfile, expectedRule)"],["    suspend fun deleteRules(","\n        NieFiggerHub.notifyRoutingChanged()","delete(rules: List<RuleEntity>)","delete(rules)"]]:
                begin = expected.index("        RouteProfiles.withDependencyFence", expected.index(signature))
                end = expected.index(stop, begin)
                original = expected[begin:end]
                moved = original
                for old, new in [["check(expectedProfile == null || expectedProfile == RouteProfiles.selectedId()) { \"Routing profile changed. Reopen rules.\" }","requireProfile(expectedProfile) { RouteProfiles.selectedId() }"],["check(RouteProfiles.selectedId() == profileId) { \"Routing profile changed. Reopen rules.\" }","requireProfile(profileId) { RouteProfiles.selectedId() }"],["check(expectedRule == null || HubDatabase.rulesDao.getById(rule.id) == expectedRule) { \"Routing rule changed. Reopen the editor.\" }","requireRule(expectedRule) { HubDatabase.rulesDao.getById(rule.id) }"],["check(expectedRule == null || HubDatabase.rulesDao.getById(ruleId) == expectedRule) { \"Routing rule changed. Reopen the editor.\" }","requireRule(expectedRule) { HubDatabase.rulesDao.getById(ruleId) }"]]:
                    moved = moved.replace(old, new, 1)
                parts.append("    fun " + helper_signature + " {\n" + moved + "\n    }")
                expected = expected[:begin] + "        RoutingRulePersistence." + call + expected[end:]
            rule_persistence = "package com.niefigger.hub.database\n\n/** Protected rule mutations; ProfileManager retains public API and event delivery. */\ninternal object RoutingRulePersistence {\n" + "\n\n".join(parts) + "\n\n    internal fun requireProfile(expectedProfile: String?, selectedId: () -> String) {\n        check(expectedProfile == null || expectedProfile == selectedId()) { \"Routing profile changed. Reopen rules.\" }\n    }\n\n    internal fun requireRule(expectedRule: RuleEntity?, readRule: () -> RuleEntity?) {\n        check(expectedRule == null || readRule() == expectedRule) { \"Routing rule changed. Reopen the editor.\" }\n    }\n}\n"
            # 12.10d2: exact reviewed methods added to the original persistence owner.
            anchor = "    internal fun requireProfile(expectedProfile: String?, selectedId: () -> String) {"
            if rule_persistence.count(anchor) != 1:
                raise SystemExit("Missing historical routing persistence insertion anchor")
            rule_persistence = rule_persistence.replace(anchor, "    /** Keep the active profile ID and its rows under the same dependency fence. */\n    fun loadActiveRules(): Pair<String, List<RuleEntity>> = RouteProfiles.withDependencyFence {\n        RouteProfiles.selectedId() to HubDatabase.rulesDao.allRules()\n    }\n\n    fun deleteBound(profile: String, rule: RuleEntity): Int = RouteProfiles.editActive(profile) {\n        deleteBoundRow(rule,\n            read = { HubDatabase.rulesDao.getById(it) },\n            delete = { HubDatabase.rulesDao.deleteById(it) })\n    }\n\n    /** The caller of these two operations already holds editActive's fence. */\n    fun setEnabledWithinFence(rule: RuleEntity, enabled: Boolean) {\n        setEnabledRow(rule, enabled,\n            read = { HubDatabase.rulesDao.getById(it) },\n            update = { id, checked -> HubDatabase.rulesDao.updateEnabled(id, checked) })\n    }\n\n    fun restoreDeletedWithinFence(actions: List<Pair<Int, RuleEntity>>) {\n        com.niefigger.hub.bg.root.RootBootInputs.change {\n            HubDatabase.instance.runInTransaction {\n                restoreDeletedRows(actions,\n                    validate = { item ->\n                        com.niefigger.hub.fmt.RouteOutboundPolicy.validateId(item.outbound) {\n                            HubDatabase.proxyDao.getById(it) != null\n                        }\n                    },\n                    insert = { HubDatabase.rulesDao.createRule(it) })\n            }\n        }\n    }\n\n    internal fun deleteBoundRow(rule: RuleEntity, read: (Long) -> RuleEntity?, delete: (Long) -> Int): Int {\n        check(read(rule.id) == rule) { \"Routing rule changed. Reopen rules.\" }\n        return delete(rule.id)\n    }\n\n    internal fun setEnabledRow(\n        rule: RuleEntity, enabled: Boolean,\n        read: (Long) -> RuleEntity?, update: (Long, Boolean) -> Int,\n    ) {\n        check(read(rule.id) == rule) { \"Routing rule changed. Reopen rules.\" }\n        check(update(rule.id, enabled) == 1) { \"Routing rule no longer exists\" }\n    }\n\n    internal fun restoreDeletedRows(\n        actions: List<Pair<Int, RuleEntity>>,\n        validate: (RuleEntity) -> Unit, insert: (RuleEntity) -> Unit,\n    ) {\n        for ((_, item) in actions) {\n            validate(item)\n            insert(item)\n        }\n    }\n\n" + anchor, 1)
            policy_path = SOURCE + "database/RoutingRulePersistence.kt"
            if sources.get(layout_path(policy_path)) != apply_parent_moves(rule_persistence, policy_path):
                raise SystemExit("Routing rule persistence differs from reviewed extraction")
            # 12.8e6b: keep the template marker, transaction and exact migration admission.
            begin = expected.index("    /** One-time replacement requested for the Default routing template. */")
            end = expected.index("\n    suspend fun getRules()", begin)
            original = expected[begin:end]
            defaults_begin = original.index("                val defaults = listOf(")
            defaults_end = original.index("\n                HubDatabase.rulesDao.insert(defaults)", defaults_begin)
            defaults = original[defaults_begin:defaults_end]
            defaults_helper = "\n".join(line[12:] for line in defaults.split("\n")).replace("    val defaults = listOf(", "    internal fun defaultRules(): List<RuleEntity> = listOf(", 1)
            migration_begin = original.index("        if (RouteProfiles.selectedId() != \"default\") return")
            migration_end = original.index("\n    }\n", migration_begin)
            migration = original[migration_begin:migration_end]
            moved_migration = migration
            moved_migration = moved_migration.replace("RouteProfiles.selectedId()", "selectedId()", 1)
            moved_migration = moved_migration.replace("HubDatabase.rulesDao.allRules()", "readRules()", 1)
            moved_migration = moved_migration.replace("HubDatabase.rulesDao.updateRule(rule)", "writeRule(rule)", 1)
            moved = original.replace(defaults, "                val defaults = defaultRules()", 1)
            moved = moved.replace(migration, "        migrateAnalysis(\n            selectedId = { RouteProfiles.selectedId() },\n            readRules = { HubDatabase.rulesDao.allRules() },\n            writeRule = { HubDatabase.rulesDao.updateRule(it) },\n        )", 1)
            template = "package com.niefigger.hub.database\n\n/** One-time default routing installation and narrow legacy Analysis migration. */\ninternal object DefaultRouteTemplate {\n" + moved + defaults_helper + "\n\n" + "    internal fun migrateAnalysis(\n        selectedId: () -> String,\n        readRules: () -> List<RuleEntity>,\n        writeRule: (RuleEntity) -> Unit,\n    ) {\n" + moved_migration + "\n    }\n}\n"
            if sources.get(SOURCE + "database/DefaultRouteTemplate.kt") != template:
                raise SystemExit("Default route template differs from reviewed extraction")
            expected = expected[:begin] + "    /** One-time replacement requested for the Default routing template. */\n    fun installDefaultRouteTemplate() {\n        DefaultRouteTemplate.installDefaultRouteTemplate()\n    }\n\n    /** Update existing Default Analysis rules without resetting user customizations. */\n    fun migrateDefaultAnalysisDomains() {\n        DefaultRouteTemplate.migrateDefaultAnalysisDomains()\n    }\n\n" + expected[end:]
            # 12.10f2b: one reviewed editor-specific manager entry point.
            anchor = "    suspend fun updateProfile(profiles: List<ProxyEntity>) {"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing profile editor manager anchor")
            expected = expected.replace(anchor, "    /** Profile editor writes retain fresh row metadata and reject stale configuration. */\n    internal suspend fun saveEditedProfile(baseline: ProfileEditorPersistence.Baseline, bean: AbstractBean) {\n        val (old, profile) = ProfileEditorPersistence.save(baseline, bean)\n        if (ProfileConfigurationChange.configurationChanged(old, profile))\n            NieFiggerHub.notifySelectorChanged(listOfNotNull(old.groupId, profile.groupId), listOf(profile.id))\n        iterator { onUpdated(profile, false) }\n    }\n\n" + anchor, 1)
            # 12.10f2c: guarded editor group move, same notification owner.
            anchor = "    suspend fun updateProfile(profiles: List<ProxyEntity>) {"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing profile editor move manager anchor")
            expected = expected.replace(anchor, "    internal suspend fun moveEditedProfile(profileId: Long, sourceGroupId: Long, targetGroupId: Long) {\n        val (old, profile) = ProfileEditorPersistence.move(profileId, sourceGroupId, targetGroupId)\n        NieFiggerHub.notifySelectorChanged(listOf(old.groupId, profile.groupId), listOf(profile.id))\n        iterator { onUpdated(profile, false) }\n    }\n\n" + anchor, 1)
            # 12.10f3b: preserve the common post-commit removal event order.
            old = "    suspend fun deleteProfiles(ids: List<Long>, notifyListeners: Boolean = true): List<ProxyEntity> {\n        val removed = ProfileRemoval.remove(ids)\n        if (removed.isEmpty()) return removed"
            if expected.count(old) != 1:
                raise SystemExit("Missing historical removal publication anchor")
            expected = expected.replace(old, "    suspend fun deleteProfiles(ids: List<Long>, notifyListeners: Boolean = true): List<ProxyEntity> {\n        return publishRemovedProfiles(ProfileRemoval.remove(ids), notifyListeners)\n    }\n\n    internal suspend fun deleteEditedProfile(groupId: Long, profileId: Long) {\n        publishRemovedProfiles(ProfileRemoval.removeBound(profileId, groupId), true)\n    }\n\n    private suspend fun publishRemovedProfiles(removed: List<ProxyEntity>, notifyListeners: Boolean): List<ProxyEntity> {\n        if (removed.isEmpty()) return removed", 1)
        elif relative == "database/GroupManager.kt":
            # 12.8e5a: move distinct clear/single/bulk mutation boundaries, retaining event ownership.
            selection = "            profiles.map { it.id }.also {\n                if (DataStore.selectedProxy in it) DataStore.selectedProxy = 0L\n            }"
            selection_call = "            removedIds(profiles, { DataStore.selectedProxy }, { DataStore.selectedProxy = 0L })"
            parts = []
            for signature, helper_signature, call in [["suspend fun clearGroup(groupId: Long)","clear(groupId: Long)","clear(groupId)"],["suspend fun deleteGroup(groupId: Long)","delete(groupId: Long)","delete(groupId)"],["suspend fun deleteGroup(group: List<ProxyGroup>)","delete(group: List<ProxyGroup>, groupIds: List<Long>)","delete(group, groupIds)"]]:
                begin = expected.index("        val removed = RouteProfiles.withDependencyFence {\n", expected.index(signature))
                end = expected.index("\n        NieFiggerHub.notifySelectorChanged(", begin)
                original = expected[begin:end]
                moved = original.replace(selection, selection_call, 1)
                moved = "\n".join(line[4:] if line.startswith("    ") else line for line in moved.split("\n"))
                parts.append(moved.replace("    val removed = RouteProfiles.withDependencyFence {", "    fun " + helper_signature + ": List<Long> = RouteProfiles.withDependencyFence {", 1))
                expected = expected[:begin] + "        val removed = GroupRemoval." + call + expected[end:]
            selection_body = "\n".join(line[4:] for line in selection.split("\n")).replace("if (DataStore.selectedProxy in it) DataStore.selectedProxy = 0L", "if (selectedProxy() in it) clearSelectedProxy()", 1)
            group_removal = "package com.niefigger.hub.database\n\n/** Guarded group mutations. The caller publishes events and updates subscription scheduling. */\ninternal object GroupRemoval {\n" + "\n\n".join(parts) + "\n" + "\n    /** The selection is read once after the deletion, including for an empty group. */\n    internal fun removedIds(\n        profiles: List<ProxyEntity>,\n        selectedProxy: () -> Long,\n        clearSelectedProxy: () -> Unit,\n    ): List<Long> =\n" + selection_body + "\n}\n"
            if sources.get(SOURCE + "database/GroupRemoval.kt") != group_removal:
                raise SystemExit("Group removal differs from reviewed extraction")
            # 12.8e5b: extract group persistence without moving selector/listener/schedule events.
            parts = []
            for start, stop, signature, replacements, call in [["        group.userOrder = HubDatabase.groupDao.nextOrder() ?: 1","\n        iterator { groupAdd(group) }","    fun create(\n        group: ProxyGroup,\n        nextOrder: () -> Long?,\n        insert: (ProxyGroup) -> Long,\n    ) {\n",[["HubDatabase.groupDao.nextOrder()","nextOrder()"],["HubDatabase.groupDao.createGroup(group.applyDefaultValues())","insert(group.applyDefaultValues())"]],"        GroupPersistence.create(group,\n            nextOrder = { HubDatabase.groupDao.nextOrder() },\n            insert = { HubDatabase.groupDao.createGroup(it) },\n        )"],["        val old = HubDatabase.groupDao.getById(group.id)","\n            NieFiggerHub.notifySelectorChanged(listOf(group.id))","    /** Return whether Selector must be notified, after the write. */\n    fun update(\n        group: ProxyGroup,\n        read: (Long) -> ProxyGroup?,\n        write: (ProxyGroup) -> Unit,\n    ): Boolean {\n",[["HubDatabase.groupDao.getById(group.id)","read(group.id)"],["HubDatabase.groupDao.updateGroup(group)","write(group)"],["        if (old == null","        return old == null"],["old.name != group.name)","old.name != group.name"]],"        if (GroupPersistence.update(group,\n                read = { HubDatabase.groupDao.getById(it) },\n                write = { HubDatabase.groupDao.updateGroup(it) },\n            ))"],["        val entities = HubDatabase.proxyDao.getByGroup(groupId)","\n    }\n\n    suspend fun postUpdate(group: ProxyGroup)","    fun rearrange(\n        groupId: Long,\n        read: (Long) -> List<ProxyEntity>,\n        write: (List<ProxyEntity>) -> Unit,\n    ) {\n",[["HubDatabase.proxyDao.getByGroup(groupId)","read(groupId)"],["HubDatabase.proxyDao.updateProxy(entities)","write(entities)"]],"        GroupPersistence.rearrange(groupId,\n            read = { HubDatabase.proxyDao.getByGroup(it) },\n            write = { HubDatabase.proxyDao.updateProxy(it) },\n        )"]]:
                begin = expected.index(start)
                end = expected.index(stop, begin)
                original = expected[begin:end]
                moved = original
                for old, new in replacements:
                    moved = moved.replace(old, new, 1)
                parts.append(signature + moved + "\n    }")
                expected = expected[:begin] + call + expected[end:]
            persistence = "package com.niefigger.hub.database\n\nimport com.niefigger.hub.ktx.applyDefaultValues\n\n/** Group persistence operations without selector, UI or scheduling side effects. */\ninternal object GroupPersistence {\n" + "\n\n".join(parts) + "\n}\n"
            persistence = apply_format_defaults_caller(persistence, "database/GroupPersistence.kt")
            policy_path = SOURCE + "database/GroupPersistence.kt"
            if sources.get(layout_path(policy_path)) != apply_parent_moves(persistence, policy_path):
                raise SystemExit("Group persistence differs from reviewed extraction")
            expected = expected.replace("import com.niefigger.hub.ktx.applyDefaultValues\n", "", 1)
        elif relative == "database/BackupRestore.kt":
            expected = reconstruct_backup_preference_merge(expected, sources)
        expected = reconstruct_order_only_dao(expected, path)
        expected = apply_coroutine_editor_imports(expected, relative)
        expected = apply_logging_service_c2(expected, relative)
        expected = apply_logging_infra_c3(expected, relative)
        expected = apply_logging_wildcard_d3(expected, relative)
        expected = apply_network_wildcard_e2(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_utils_caller(expected, path)
        if relative == "database/ProxyGroup.kt":
            expected = apply_reviewed_group_locale(expected)
        if sources.get(layout_path(path)) != expected:
            raise SystemExit("Subscription/storage entry changed without reviewed extraction: " + relative)
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    preview = (ROOT / ".github/workflows/preview.yml").read_text(encoding="utf-8")
    for path in ("app/src/main/java/com/niefigger/hub/group/RawUpdater.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionJsonParser.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionJsonParserTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionClashParser.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionClashParserTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionAcquisition.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionResponseMetadata.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionResponseMetadataTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionPreparation.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionPreparationTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionRefreshAdmission.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionRefreshAdmissionTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionRemovalValidation.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionRemovalValidationTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionRefreshMutation.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionRefreshMutationTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/ProfileManager.kt",
                 "app/src/main/java/com/niefigger/hub/database/ProfileConfigurationChange.kt",
                 "app/src/test/java/com/niefigger/hub/database/ProfileConfigurationChangeTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/ImportedChainInsertion.kt",
                 "app/src/test/java/com/niefigger/hub/database/ImportedChainInsertionTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/ProfileRemoval.kt",
                 "app/src/test/java/com/niefigger/hub/database/ProfileRemovalTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/GroupManager.kt",
                 "app/src/main/java/com/niefigger/hub/database/GroupRemoval.kt",
                 "app/src/test/java/com/niefigger/hub/database/GroupRemovalTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/GroupPersistence.kt",
                 "app/src/test/java/com/niefigger/hub/database/GroupPersistenceTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/RoutingRulePersistence.kt",
                 "app/src/test/java/com/niefigger/hub/database/RoutingRulePersistenceTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/DefaultRouteTemplate.kt",
                 "app/src/test/java/com/niefigger/hub/database/DefaultRouteTemplateTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/BackupRestore.kt",
                 "app/src/main/java/com/niefigger/hub/database/BackupPreferenceMerge.kt",
                 "app/src/test/java/com/niefigger/hub/database/BackupPreferenceMergeTest.kt",
                 "app/src/main/java/com/niefigger/hub/group/SubscriptionFormatParser.kt",
                 "app/src/test/java/com/niefigger/hub/group/SubscriptionFormatParserTest.kt"):
        path = layout_path(path)
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Subscription JSON regression source or trigger missing: " + path)
    if "app:testPreviewReleaseUnitTest --rerun" not in preview or "inputs.run_unit_tests" not in preview:
        raise SystemExit("Missing Android Preview subscription JVM regression invocation")
    print("Subscription/storage entry verified: 15 reviewed sources, extracted parsers, acquisition, preparation, admission, removal validation, mutation, profile comparison, imported chain insertion, profile removal, group removal, group persistence, rule persistence, default template and backup preference merge; Android JVM registration verified")


def verify_kryo_helper_layout(sources):
    """13.5a7: keep all nine helper bodies and the Java converter byte contract."""
    checkpoint = "cc492975886511d0437de6978618902d3b4266ad"
    old = SOURCE + "ktx/Kryos.kt"
    new = SOURCE + "util/serialization/Kryos.kt"
    converter = SOURCE + "fmt/KryoConverters.java"
    expected = git("show", checkpoint + ":" + old).replace(
        "package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.serialization\n", 1)
    if sources.get(new) != expected or (ROOT / old).exists():
        raise SystemExit("Kryo helper changed beyond package relocation")
    expected_converter = git("show", checkpoint + ":" + converter).replace(
        "import com.niefigger.hub.ktx.KryosKt;", "import com.niefigger.hub.util.serialization.KryosKt;", 1)
    expected_converter = apply_logging_java_import(expected_converter, converter)
    if sources.get(converter) != apply_parent_moves(expected_converter, converter):
        raise SystemExit("Kryo Java converter changed beyond reviewed facade import")
    # The two other marshall/unmarshall matches are Android Parcel members.
    parcel_members = {SOURCE + "database/BackupImportPlan.kt", SOURCE + "ui/BackupFragment.kt"}
    for path in parcel_members:
        expected_member = git("show", checkpoint + ":" + path)
        expected_member = apply_logging_wildcard_d4(expected_member, path.removeprefix(SOURCE))
        expected_member = apply_reviewed_localized_messages(apply_utils_caller(expected_member, path), path.removeprefix(SOURCE))
        if sources.get(path) != expected_member:
            raise SystemExit("Reviewed Parcel member caller changed: " + path)
    token = re.compile(r"\b(?:byteBuffer|readStringList|readStringSet|writeStringList|marshall|unmarshall|KryosKt)\b")
    stale = re.compile(r"com[./]niefigger[./]hub[./]ktx[./](?:byteBuffer|readStringList|readStringSet|writeStringList|marshall|unmarshall|KryosKt)\b")
    # Android Parcel.marshall in the synthetic 1.0.1 restore fixture.
    upgrade = "app/src/test/java/com/niefigger/hub/database/Release101UpgradeTest.kt"
    if (ROOT / upgrade).read_text(encoding="utf-8") != git("show", "10bc9d726df82036844fa1a94854e9d365144e16:" + upgrade):
        raise SystemExit("Reviewed upgrade Parcel fixture changed")
    allowed = {new, converter, upgrade} | parcel_members
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".pro")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if stale.search(value) or "ktx/Kryos.kt" in value or (token.search(value) and path not in allowed):
            unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed Kryo helper references: " + ", ".join(unexpected))
    print("Kryo helper layout verified: original helper bodies, Java facade import and native Parcel member callers")


def verify_backup_serialization_boundary(sources):
    """12.8f3a: freeze the reviewed binary codec sources, not just their version markers."""
    ref = "ba241ed0637d2835f7d9a5ba6d1e899ddc8d7cf9"
    paths = (
        "app/src/main/java/com/niefigger/hub/fmt/KryoConverters.java",
        "app/src/main/java/com/niefigger/hub/fmt/wireguard/WireGuardBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/v2ray/StandardV2RayBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/v2ray/VMessBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/trojan/TrojanBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/shadowsocks/ShadowsocksBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/hysteria/HysteriaBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/tuic/TuicBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/naive/NaiveBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/ssh/SSHBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/socks/SOCKSBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/http/HttpBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/shadowtls/ShadowTLSBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/anytls/AnyTLSBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/mieru/MieruBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/trojan_go/TrojanGoBean.java",
        "app/src/main/java/com/niefigger/hub/proxy/legacy/LegacyPluginBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/internal/InternalBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/UniversalFmt.kt",
        "app/src/main/java/com/niefigger/hub/fmt/TypeMap.kt",
        "app/src/main/java/com/niefigger/hub/fmt/Serializable.kt",
        "app/src/main/java/com/niefigger/hub/fmt/AbstractBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/internal/ChainBean.java",
        "app/src/main/java/com/niefigger/hub/fmt/config/ConfigBean.java",
        "app/src/main/java/com/niefigger/hub/ktx/Kryos.kt",
        "app/src/main/java/com/niefigger/hub/database/ProxyEntity.kt",
        "app/src/main/java/com/niefigger/hub/database/ProxyGroup.kt",
        "app/src/main/java/com/niefigger/hub/database/SubscriptionBean.java",
    )
    old_kryos = SOURCE + "ktx/Kryos.kt"
    new_kryos = SOURCE + "util/serialization/Kryos.kt"
    for path in paths:
        expected = reconstruct_order_only_dao(git("show", ref + ":" + path), path)
        current_path = path
        if path == old_kryos:
            current_path = new_kryos
            expected = expected.replace("package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.serialization\n", 1)
        elif path == SOURCE + "fmt/KryoConverters.java":
            old_import = "import com.niefigger.hub.ktx.KryosKt;"
            if expected.count(old_import) != 1:
                raise SystemExit("Missing reviewed Kryo facade import")
            expected = expected.replace(old_import, "import com.niefigger.hub.util.serialization.KryosKt;", 1)
        expected = apply_logging_java_import(expected, current_path)
        expected = apply_network_java_import(expected, current_path)
        expected = apply_format_defaults_caller(expected, current_path.removeprefix(SOURCE))
        expected = apply_utils_caller(expected, current_path)
        if current_path == SOURCE + "database/ProxyGroup.kt":
            expected = apply_reviewed_group_locale(expected)
        if sources.get(current_path) != expected:
            raise SystemExit("Backup serialization changed without compatibility review: " + current_path)
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if (ROOT / old_kryos).exists() or "- " + old_kryos in workflow:
        raise SystemExit("Legacy Kryos source or trigger remains")
    for path in tuple(new_kryos if path == old_kryos else path for path in paths) + ("app/src/test/java/com/niefigger/hub/database/BackupSerializationCompatibilityTest.kt",
                         "app/src/test/java/com/niefigger/hub/fmt/wireguard/WireGuardSnMigrationTest.kt",
                         "app/src/test/java/com/niefigger/hub/fmt/SnProfileFieldAuditTest.kt",
                         "app/src/test/java/com/niefigger/hub/fmt/v2ray/V2RayBackupMigrationTest.kt",
                         "app/src/test/java/com/niefigger/hub/fmt/RemainingBackupMigrationTest.kt"):
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Missing backup serialization regression source or trigger: " + path)
    print("Backup serialization baseline and Android JVM regression registration verified")


def verify_backup_storage_checkpoint(sources):
    """12.8f4: keep the reviewed backup preparation, graph, envelope and asset boundaries."""
    ref = "d2841135fb35ec754a6d91b519367095086baab1"
    paths = (
        "app/src/main/java/com/niefigger/hub/database/BackupImportPlan.kt",
        "app/src/main/java/com/niefigger/hub/database/BackupProfileGraph.kt",
        "app/src/main/java/com/niefigger/hub/database/BackupRoutePolicy.kt",
        "app/src/main/java/com/niefigger/hub/database/BackupRuntimePolicy.kt",
        "app/src/main/java/com/niefigger/hub/database/BackupAssets.kt",
        "app/src/main/java/com/niefigger/hub/database/BackupBoundedWriter.kt",
    )
    for path in paths:
        expected = apply_logging_final_d5(git("show", ref + ":" + path), path.removeprefix(SOURCE))
        if sources.get(path) != apply_parent_moves(expected, path):
            raise SystemExit("Backup storage boundary changed without review: " + path)
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in paths + (
        "app/src/test/java/com/niefigger/hub/database/BackupAssetsTest.kt",
        "app/src/test/java/com/niefigger/hub/database/BackupBoundedWriterTest.kt",
        "app/src/test/java/com/niefigger/hub/database/BackupImportPlanTest.kt",
        "app/src/test/java/com/niefigger/hub/database/BackupProfileGraphTest.kt",
        "app/src/test/java/com/niefigger/hub/database/BackupRoutePolicyTest.kt",
        "app/src/test/java/com/niefigger/hub/database/BackupRuntimePolicyTest.kt",
        "app/src/test/java/com/niefigger/hub/database/RestoreTransactionTest.kt",
        "app/src/test/java/com/niefigger/hub/database/RouteProfilesBackupTest.kt",
    ):
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Missing backup storage regression source or trigger: " + path)
    print("Backup storage checkpoint: 6 unchanged policy/asset sources and 8 existing JVM regression classes registered")


def reconstruct_preference_observers(expected, sources):
    start = expected.index("    private val revision = mutableStateOf(0L)")
    end = expected.index("    fun reset()", start)
    tail = expected.index("    private val listeners = HashSet<OnPreferenceDataStoreChangeListener>()", end)
    moved = expected[start:end] + expected[tail:-2]
    for old, new in (
        ("private inline fun <T> observed(read: () -> T): T {", "fun observeRead() {"),
        ("        return read()\n", ""),
        ("private fun invalidate()", "fun invalidate()"),
        ("private fun fireChangeListener(key: String)", "fun fireChangeListener(store: PreferenceDataStore, key: String)"),
        ("onPreferenceDataStoreChanged(this, key)", "onPreferenceDataStoreChanged(store, key)"),
    ):
        if old not in moved:
            raise SystemExit("Missing historical preference observer anchor: " + old)
        moved = moved.replace(old, new, 1)
    helper = "package com.niefigger.hub.database.preference\n\nimport androidx.preference.PreferenceDataStore\nimport androidx.compose.runtime.mutableStateOf\nimport androidx.compose.runtime.snapshots.Snapshot\n\n/** Compose observation and synchronous listener delivery for one preference store. */\ninternal class PreferenceStoreObservers(private val observable: Boolean) {\n" + moved + "}\n"
    if sources.get("app/src/main/java/com/niefigger/hub/database/preference/PreferenceStoreObservers.kt") != helper:
        raise SystemExit("Preference observers differ from exact reviewed extraction")
    expected = expected[:start] + "    private val observers = PreferenceStoreObservers(observable)\n\n    val observableRevision: Long get() = observers.observableRevision\n\n    private inline fun <T> observed(read: () -> T): T {\n        observers.observeRead()\n        return read()\n    }\n\n    private fun invalidate() = observers.invalidate()\n\n" + expected[end:tail] + "    private fun fireChangeListener(key: String) = observers.fireChangeListener(this, key)\n\n    fun registerChangeListener(listener: OnPreferenceDataStoreChangeListener) =\n        observers.registerChangeListener(listener)\n\n    fun unregisterChangeListener(listener: OnPreferenceDataStoreChangeListener) =\n        observers.unregisterChangeListener(listener)\n" + "}\n"
    for old in ("import androidx.compose.runtime.mutableStateOf\n", "import androidx.compose.runtime.snapshots.Snapshot\n"):
        expected = expected.replace(old, "", 1)
    return expected


def report_string_set_consumers(sources):
    """Diagnostic lexical inventory; reflective/framework calls may not be visible."""
    pattern = re.compile(r"\b(?:putStringSet|getStringSet|stringSet|TYPE_STRING_SET|MultiSelectListPreference)\b")
    matches = 0
    for path, source in sorted(sources.items()):
        for number, line in enumerate(source.splitlines(), 1):
            if pattern.search(line):
                matches += 1
                print("STRING_SET_REFERENCE", path, number, line.strip())
    for path in sorted((ROOT / "app/src/main/res").rglob("*.xml")):
        for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if pattern.search(line):
                matches += 1
                print("STRING_SET_REFERENCE", path.relative_to(ROOT), number, line.strip())
    print("StringSet lexical inventory:", matches, "references; not a resolved call graph")


def verify_dao_ownership(sources):
    """Check raw DAO access and wrapper coverage; report direct call ownership lexically."""
    ref = "31372a5c23920ebd73946cfffe4d9f87afa8c5e5"
    # Include declarations and wrapper construction as well as call sites.
    raw = re.compile(r"\b(groupDao|proxyDao|rulesDao|keyValuePairDao)\s*\(")
    direct = re.compile(r"\b(groupDao|proxyDao|rulesDao|kvPairDao|profileCacheDao)\s*\.\s*(\w+)\s*\(")
    tx = re.compile(r"\b(?:runInTransaction|withTransaction|beginTransaction|setTransactionSuccessful|endTransaction)\s*(?:\(|\{)")
    def inventory(mapping, pattern):
        return collections.Counter((path, match.group(0).split("(")[0].strip())
                                   for path, source in mapping.items()
                                   for match in pattern.finditer(source))
    # Fetch only the historical sources containing relevant lexical tokens.
    candidates = git("grep", "-l", "-E", "groupDao|proxyDao|rulesDao|keyValuePairDao|kvPairDao|profileCacheDao|runInTransaction|withTransaction|beginTransaction|setTransactionSuccessful|endTransaction", ref, "--", SOURCE).splitlines()
    historical = {}
    for entry in candidates:
        path = entry.removeprefix(ref + ":")
        if path.endswith((".kt", ".java")):
            historical[path] = git("show", ref + ":" + path)
    # Audit the current storage boundary, including the reviewed v8 owner and declaration.
    selection_owner = SOURCE + "database/UserAutoSelectStore.kt"
    current = read_sources(raw=True)
    sources = dict(sources)
    sources[selection_owner] = current[selection_owner]
    old_raw = inventory(historical, raw)
    new_raw = inventory(sources, raw)
    if new_raw != old_raw:
        raise SystemExit("Raw DAO access inventory changed: " + repr(dict(new_raw - old_raw)) +
                         "; removed: " + repr(dict(old_raw - new_raw)))
    # Compare reviewed write signatures with each corresponding wrapper block.
    root_path = SOURCE + "bg/root/RootBootInputs.kt"
    root = sources[root_path]
    for owner, source_path, excluded in (
        ("preferences", "database/preference/KeyValuePair.kt", set()),
        ("rules", "database/RuleEntity.kt", set()),
        ("profiles", "database/ProxyEntity.kt", {"updateTestResult", "addTraffic"}),
        ("groups", "database/ProxyGroup.kt", set()),
    ):
        entity = sources[SOURCE + source_path]
        dao_start = entity.index("interface Dao {")
        dao_end = entity.index("\n    }", dao_start)
        dao = entity[dao_start:dao_end]
        mutations = collections.Counter()
        for match in re.finditer(r'(?m)^\s*@(?:Insert|Update|Delete|Query)\b[^\n]*\n\s*fun\s+(\w+)\s*\(', dao):
            annotation = match.group(0)
            if "@Query" in annotation and not re.search(r'@Query\("(?:DELETE|UPDATE|INSERT)\b', annotation, re.I):
                continue
            mutations[match.group(1)] += 1
        block_start = root.index("    fun " + owner + "(delegate:")
        block_end = root.index("\n        }", block_start)
        wrapped = collections.Counter(re.findall(r"\boverride fun (\w+)\s*\(", root[block_start:block_end]))
        expected = collections.Counter({name: count for name, count in mutations.items() if name not in excluded})
        if wrapped != expected or not excluded.issubset(mutations):
            raise SystemExit("DAO mutation wrapper coverage changed: " + owner + ": " +
                             repr(dict(expected)) + " vs " + repr(dict(wrapped)))
        print("DAO_WRAPPER_COVERAGE", owner, sum(wrapped.values()), "metadata exceptions", sorted(excluded))
    for path, source in sorted(sources.items()):
        methods = collections.Counter((m.group(1) + "." + m.group(2)) for m in direct.finditer(source))
        transactions = len(list(tx.finditer(source)))
        if methods or transactions:
            print("DAO_OWNER", path.removeprefix(SOURCE), dict(sorted(methods.items())), "transactions", transactions)
    # A change in explicit transaction ownership needs review, not a generic repository shim.
    expected_transactions = inventory({layout_path(path): value for path, value in historical.items()}, tx)
    # 12.10d2: one undo transaction moved from UI into RoutingRulePersistence;
    # the exact bodies/fences are verified by the storage and UI reconstruction checks.
    old_owner = (SOURCE + "ui/RouteFragment.kt", "runInTransaction {")
    new_owner = (layout_path(SOURCE + "database/RoutingRulePersistence.kt"), "runInTransaction {")
    if expected_transactions[old_owner] < 1:
        raise SystemExit("Missing historical route undo transaction")
    expected_transactions[old_owner] -= 1
    expected_transactions[new_owner] += 1
    # 12.10e4a: move exactly one URL test metadata transaction to storage.
    old_test_owner = (SOURCE + "ui/ConfigurationFragment.kt", "runInTransaction")
    new_test_owner = (SOURCE + "database/ProfileTestResultPersistence.kt", "runInTransaction")
    if expected_transactions[old_test_owner] < 1:
        raise SystemExit("Missing historical URL test transaction")
    expected_transactions[old_test_owner] -= 1
    expected_transactions[new_test_owner] += 1
    # 12.10f2b: fresh-row edit merge under an outer boot lease.
    expected_transactions[(SOURCE + "database/ProfileEditorPersistence.kt", "runInTransaction")] += 2  # save and move
    # 12.10f3b: one additional editor-bound deletion transaction.
    expected_transactions[(SOURCE + "database/ProfileRemoval.kt", "runInTransaction")] += 1
    # 6I: one fenced write entry and one transactional snapshot reader. All existing
    # group/profile lookups still go through their boot-aware accessors.
    expected_transactions[(selection_owner, "runInTransaction")] += 2
    user_access = inventory(current, re.compile(r"\buserAutoSelectDao\s*\("))
    if user_access != collections.Counter({(selection_owner, "userAutoSelectDao"): 1,
                                           (SOURCE + "database/HubDatabase.kt", "userAutoSelectDao"): 1}):
        raise SystemExit("Unexpected user selection DAO consumer")
    if inventory(sources, tx) != expected_transactions:
        raise SystemExit("Explicit Room transaction ownership changed; review the fence and write order")
    print("DAO ownership verified: raw accessor and transaction inventory, mutation wrapper coverage; lexical, not a resolved call graph")


def verify_data_access_entry(sources):
    """12.9a: freeze preference/storage entry until each extraction is reviewed."""
    ref = "94fa670de18ef4a75423bd7b5ab93612ffb8d5c8"
    paths = (
        "app/src/main/java/com/niefigger/hub/database/DataStore.kt",
        "app/src/main/java/com/niefigger/hub/database/preference/RoomPreferenceDataStore.kt",
        "app/src/main/java/com/niefigger/hub/database/preference/KeyValuePair.kt",
        "app/src/main/java/com/niefigger/hub/database/preference/PublicDatabase.kt",
        "app/src/main/java/com/niefigger/hub/TempDatabase.kt",
        "app/src/main/java/com/niefigger/hub/ktx/Preferences.kt",
    )
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in paths:
        expected = git("show", ref + ":" + path)
        if path == "app/src/main/java/com/niefigger/hub/database/DataStore.kt":
            expected = reconstruct_group_selection(expected, sources)
            expected = reconstruct_global_settings(expected, sources)
            expected = apply_preference_delegate_imports(expected)
        elif path == "app/src/main/java/com/niefigger/hub/database/preference/RoomPreferenceDataStore.kt":
            expected = reconstruct_preference_observers(expected, sources)
        elif path == "app/src/main/java/com/niefigger/hub/database/preference/KeyValuePair.kt":
            # 12.9f1: the only approved codec change is the UTF-8 length prefix.
            old = "            intBuffer.rewind()\n            stream.write(intBuffer.putInt(v.length).array())\n            stream.write(v.toByteArray())"
            new = "            val bytes = v.toByteArray()\n            intBuffer.rewind()\n            stream.write(intBuffer.putInt(bytes.size).array())\n            stream.write(bytes)"
            if expected.count(old) != 1:
                raise SystemExit("Missing historical StringSet writer anchor")
            expected = expected.replace(old, new, 1)
        expected = apply_coroutine_caller_imports(expected, path.removeprefix(SOURCE))
        if path == SOURCE + "ktx/Preferences.kt":
            expected = expected.replace("package " + PREFIX + ".ktx\n", "package " + PREFIX + ".database.preference\n", 1)
            if (ROOT / path).exists():
                raise SystemExit("Retired preference delegate source remains")
            path = SOURCE + "database/preference/Preferences.kt"
        if sources.get(path) != apply_parent_moves(expected, path):
            raise SystemExit("Data access entry changed without review: " + path)
        if "- " + path not in workflow:
            raise SystemExit("Missing data access regression trigger: " + path)
    for path in ("app/src/main/java/com/niefigger/hub/database/GroupSelectionPolicy.kt", "app/src/test/java/com/niefigger/hub/database/GroupSelectionPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/GlobalSettingsPolicy.kt", "app/src/test/java/com/niefigger/hub/database/GlobalSettingsPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/preference/PreferenceStoreObservers.kt", "app/src/test/java/com/niefigger/hub/database/preference/RoomPreferenceDataStoreTest.kt",
                 "app/src/test/java/com/niefigger/hub/database/preference/KeyValuePairCompatibilityTest.kt"):
        path = layout_path(path)
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Missing group selection regression source or trigger: " + path)
    print("Data access entry verified: six reviewed preference/storage sources and exact group/global settings/observer extraction")


def verify_data_access_checkpoint(sources):
    """12.9g: record the reviewed JVM fixture inventory and unchanged database owners."""
    ref = "0f8bce00ff19d5df9a13721c2d56b7dd971dfb43"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path, count in (
        ("app/src/test/java/com/niefigger/hub/database/GroupSelectionPolicyTest.kt", 7),
        ("app/src/test/java/com/niefigger/hub/database/GlobalSettingsPolicyTest.kt", 7),
        ("app/src/test/java/com/niefigger/hub/database/preference/RoomPreferenceDataStoreTest.kt", 10),
        ("app/src/test/java/com/niefigger/hub/database/preference/KeyValuePairCompatibilityTest.kt", 8),
    ):
        current = (ROOT / layout_path(path)).read_text(encoding="utf-8")
        expected = apply_parent_moves(git("show", ref + ":" + path), path)
        if path.endswith("/RoomPreferenceDataStoreTest.kt"):
            expected = expected.replace("import " + PREFIX + ".ktx.*\n", "", 1)
        if current != expected:
            raise SystemExit("Data access checkpoint fixture changed without review: " + path)
        if len(re.findall(r"@Test\b", current)) != count or "- " + layout_path(path) not in workflow:
            raise SystemExit("Data access checkpoint test registration changed: " + path)
    for relative in ("database/HubDatabase.kt", "database/preference/PublicDatabase.kt",
                     "TempDatabase.kt", "bg/root/RootBootInputs.kt"):
        path = SOURCE + relative
        expected = reconstruct_order_only_dao(git("show", "94fa670de18ef4a75423bd7b5ab93612ffb8d5c8:" + path), path)
        expected = apply_coroutine_caller_imports(expected, relative)
        if sources[path] != expected:
            raise SystemExit("Database owner or boot wrapper changed during data access refactor: " + path)
    print("Data access checkpoint verified: 32 JVM fixture declarations in four classes, database owners and reviewed order-only boot wrapper additions verified")


def reconstruct_connection_reducer(expected, sources):
    marker = "        mutableState.update {\n"
    end_marker = "\n        }\n    }"
    parts = []
    for method, signature, call, replacements in (
        ("    fun updateServiceState(", "    fun serviceState(it: ConnectionUiState, value: com.niefigger.hub.bg.BaseService.State, sessionId: Long): ConnectionUiState {", "ConnectionStateReducer.serviceState(it, value, sessionId)", (("if (!DashboardTrafficHistory.sameSession", "return if (!DashboardTrafficHistory.sameSession"),)),
        ("    fun restoreTrafficHistory(", "    fun restoreHistory(it: ConnectionUiState, sessionId: Long, packed: LongArray, now: Long): ConnectionUiState {", "ConnectionStateReducer.restoreHistory(it, sessionId, packed, now)", (("if (!it.serviceState.connected", "return if (!it.serviceState.connected"),)),
        ("    fun expireSpeed(", "    fun expireSpeed(it: ConnectionUiState, sessionId: Long, cutoff: Long): ConnectionUiState {", "ConnectionStateReducer.expireSpeed(it, sessionId, cutoff)", (("if (it.trafficSessionId", "return if (it.trafficSessionId"),)),
        ("    fun updateSpeed(", "    fun speed(\n        it: ConnectionUiState, tx: String, rx: String, txBytes: Long, rxBytes: Long,\n        sessionId: Long, sampledAtMs: Long, rateValid: Boolean,\n    ): ConnectionUiState {", "ConnectionStateReducer.speed(it, tx, rx, txBytes, rxBytes, sessionId, sampledAtMs, rateValid)", (("if (!it.serviceState.connected", "return if (!it.serviceState.connected"), ("return@update", "return"),)),
    ):
        start = expected.index(method)
        begin = expected.index(marker, start)
        end = expected.index(end_marker, begin)
        body = "\n".join(line[4:] for line in expected[begin + len(marker):end].split("\n"))
        for old, new in replacements:
            if old not in body:
                raise SystemExit("Missing historical connection reducer anchor: " + old)
            body = body.replace(old, new, 1)
        parts.append(signature + "\n" + body + "\n    }")
        expected = expected[:begin] + "        mutableState.update { " + call + " }" + expected[end + len("\n        }"):]
    helper = "package com.niefigger.hub.ui.compose\n\nimport com.niefigger.hub.bg.traffic.DashboardTrafficHistory\n\n/** Pure state transitions; ViewModel retains flow, clock and dashboard cache ownership. */\ninternal object ConnectionStateReducer {\n" + "\n\n".join(parts) + "\n}\n"
    path = SOURCE + "ui/compose/ConnectionStateReducer.kt"
    if sources.get(path) != apply_parent_moves(helper, path):
        raise SystemExit("Connection reducer differs from exact reviewed extraction")
    return expected.replace("import com.niefigger.hub.bg.traffic.DashboardTrafficHistory\n", "", 1)


def reconstruct_settings_visibility(expected, sources):
    begin = expected.index("private val rootOnlySettings = setOf(")
    body = expected[begin:].rstrip()
    for old, new in (
        ("internal fun settingVisible(key: String?, mode: String, access: Access = Access.UNKNOWN): Boolean {", "fun visible(\n    key: String?,\n    mode: String,\n    access: Access,\n    dnsBootstrapPreset: () -> String,\n    dnsMain: () -> String,\n    tunAddressMode: () -> String,\n    ipv6Mode: () -> Int,\n): Boolean {"),
        ("DataStore.dnsBootstrapPreset", "dnsBootstrapPreset()"),
        ("DataStore.dnsMain", "dnsMain()"),
        ("DataStore.tunAddressMode", "tunAddressMode()"),
        ("DataStore.ipv6Mode", "ipv6Mode()"),
    ):
        if old not in body:
            raise SystemExit("Missing historical settings visibility anchor: " + old)
        body = body.replace(old, new)
    helper = "package com.niefigger.hub.ui.compose\n\nimport com.niefigger.hub.IPv6Mode\nimport com.niefigger.hub.bg.root.RootShell.Access\n\n/** Visibility rules with lazy preference reads, preserving short-circuit evaluation. */\ninternal object SettingsVisibilityPolicy {\n" + "\n".join("    " + line if line else line for line in body.split("\n")) + "\n}\n"
    if sources.get("app/src/main/java/com/niefigger/hub/ui/compose/SettingsVisibilityPolicy.kt") != helper:
        raise SystemExit("Settings visibility policy differs from exact reviewed extraction")
    expected = expected[:begin] + "internal fun settingVisible(key: String?, mode: String, access: Access = Access.UNKNOWN): Boolean =\n    SettingsVisibilityPolicy.visible(\n        key, mode, access,\n        dnsBootstrapPreset = { DataStore.dnsBootstrapPreset },\n        dnsMain = { DataStore.dnsMain },\n        tunAddressMode = { DataStore.tunAddressMode },\n        ipv6Mode = { DataStore.ipv6Mode },\n    )\n"
    return expected.replace("import com.niefigger.hub.IPv6Mode\n", "", 1)


def reconstruct_route_reset(expected, sources):
    for old, new in (
        ("            R.id.action_reset_route -> {\n                MaterialAlertDialogBuilder(activity).setTitle(R.string.confirm)\n                    .setMessage(R.string.clear_profiles_message)\n                    .setPositiveButton(R.string.yes) { _, _ ->\n                        runOnDefaultDispatcher {\n                            HubDatabase.rulesDao.reset()\n                            DataStore.rulesFirstCreate = false\n                            ruleAdapter.reload()\n                        }\n                    }\n                    .setNegativeButton(R.string.no, null)\n                    .show()\n            }", "            R.id.action_reset_route -> {\n                val expectedProfile = try {\n                    if (showingRules) ruleAdapter.boundProfileId() else RouteProfiles.selectedId()\n                } catch (e: Exception) {\n                    MaterialAlertDialogBuilder(activity)\n                        .setMessage(e.message ?: \"Unable to read routing profile\")\n                        .setPositiveButton(android.R.string.ok, null).show()\n                    return true\n                }\n                if (expectedProfile == null) {\n                    MaterialAlertDialogBuilder(activity)\n                        .setMessage(\"Routing profile changed. Reopen rules.\")\n                        .setPositiveButton(android.R.string.ok, null).show()\n                    return true\n                }\n                MaterialAlertDialogBuilder(activity).setTitle(R.string.confirm)\n                    .setMessage(R.string.clear_profiles_message)\n                    .setPositiveButton(R.string.yes) { _, _ ->\n                        runOnDefaultDispatcher {\n                            try {\n                                RouteRuleReset.reset(expectedProfile)\n                            } catch (e: kotlinx.coroutines.CancellationException) {\n                                throw e\n                            } catch (e: Exception) {\n                                onMainDispatcher {\n                                    if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                                        .setMessage(e.message ?: \"Unable to reset routing rules\")\n                                        .setPositiveButton(android.R.string.ok, null).show()\n                                }\n                            }\n                            ruleAdapter.reload()\n                        }\n                    }\n                    .setNegativeButton(R.string.no, null)\n                    .show()\n            }"),
        ("        fun deleteBoundRule(rule: RuleEntity): Int {", "        fun boundProfileId(): String? = loadedProfileId\n\n        fun deleteBoundRule(rule: RuleEntity): Int {"),
        ("import com.niefigger.hub.database.RouteProfiles\n", "import com.niefigger.hub.database.RouteProfiles\nimport com.niefigger.hub.database.RouteRuleReset\n"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical route reset anchor: " + old)
        expected = expected.replace(old, new, 1)
    helper = "package com.niefigger.hub.database\n\n/** Reset only the routing profile for which the user confirmed the operation. */\ninternal object RouteRuleReset {\n    fun reset(expectedProfile: String) = RouteProfiles.withDependencyFence {\n        resetWithinFence(\n            expectedProfile,\n            selectedId = { RouteProfiles.selectedId() },\n            resetRules = { HubDatabase.rulesDao.reset() },\n            markRulesNotCreated = { DataStore.rulesFirstCreate = false },\n        )\n    }\n\n    /** The caller holds the dependency fence through both writes. */\n    internal fun resetWithinFence(\n        expectedProfile: String,\n        selectedId: () -> String,\n        resetRules: () -> Unit,\n        markRulesNotCreated: () -> Unit,\n    ) {\n        RoutingRulePersistence.requireProfile(expectedProfile, selectedId)\n        resetRules()\n        markRulesNotCreated()\n    }\n}\n"
    path = SOURCE + "database/RouteRuleReset.kt"
    if sources.get(path) != apply_parent_moves(helper, path):
        raise SystemExit("Route reset protection differs from reviewed implementation")
    return expected


def reconstruct_bound_rule_mutations(expected):
    for old, new in (
        ("                RouteProfiles.editActive(profile) {\n                    check(HubDatabase.rulesDao.getById(rule.id) == rule) { \"Routing rule changed. Reopen rules.\" }\n                    HubDatabase.rulesDao.deleteById(rule.id)\n                }.also { if (it > 0) undoOwners[rule.id] = profile }", "                RoutingRulePersistence.deleteBound(profile, rule)\n                    .also { if (it > 0) undoOwners[rule.id] = profile }"),
        ("                com.niefigger.hub.bg.root.RootBootInputs.change {\n                    HubDatabase.instance.runInTransaction {\n                        for ((_, item) in actions) {\n                            com.niefigger.hub.fmt.RouteOutboundPolicy.validateId(item.outbound) {\n                                HubDatabase.proxyDao.getById(it) != null\n                            }\n                            HubDatabase.rulesDao.createRule(item)\n                        }\n                    }\n                }", "                RoutingRulePersistence.restoreDeletedWithinFence(actions)"),
        ("                                    check(HubDatabase.rulesDao.getById(ruleEntity.id) == ruleEntity) { \"Routing rule changed. Reopen rules.\" }\n                                    check(HubDatabase.rulesDao.updateEnabled(ruleEntity.id, checked) == 1) { \"Routing rule no longer exists\" }", "                                    RoutingRulePersistence.setEnabledWithinFence(ruleEntity, checked)"),
        ("            val (profileId, rules) = RouteProfiles.withDependencyFence {\n                RouteProfiles.selectedId() to HubDatabase.rulesDao.allRules()\n            }", "            val (profileId, rules) = RoutingRulePersistence.loadActiveRules()"),
        ("import com.niefigger.hub.database.HubDatabase\n", "import com.niefigger.hub.database.RoutingRulePersistence\n"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical bound rule anchor: " + old)
        expected = expected.replace(old, new, 1)
    return expected


def reconstruct_profile_group_list_persistence(expected, relative, sources):
    if relative == "ui/ConfigurationFragment.kt":
        mappings = (
            ("import com.niefigger.hub.database.ProfileManager\n", "import com.niefigger.hub.database.ProfileManager\nimport com.niefigger.hub.database.ProfileGroupListPersistence\n"),
            ("                updated.forEach { HubDatabase.proxyDao.updateProxy(it) }\n                updated.clear()", "                ProfileGroupListPersistence.saveProfileOrder(updated)"),
            ("                    // вернуть удалённые профили в базу с прежними id\n                    for ((_, item) in actions) {\n                        HubDatabase.proxyDao.addProxy(item)\n                    }", "                    // вернуть удалённые профили в базу с прежними id\n                    ProfileGroupListPersistence.restoreProfiles(actions)"),
        )
    elif relative == "ui/GroupFragment.kt":
        mappings = (
            ("            updated.forEach { HubDatabase.groupDao.updateGroup(it) }\n            updated.clear()", "            ProfileGroupListPersistence.saveGroupOrder(updated)"),
        )
    else:
        raise SystemExit("Unexpected profile/group list source: " + relative)
    for old, new in mappings:
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile/group list anchor: " + old)
        expected = expected.replace(old, new, 1)
    helper = "package com.niefigger.hub.database\n\n/** Persist list edits without manager events: the adapters own notification and undo delivery. */\ninternal object ProfileGroupListPersistence {\n    fun saveProfileOrder(updated: MutableSet<ProxyEntity>) =\n        savePendingOrder(updated) { HubDatabase.proxyDao.updateProxy(it) }\n\n    fun saveGroupOrder(updated: MutableSet<ProxyGroup>) =\n        savePendingOrder(updated) { HubDatabase.groupDao.updateGroup(it) }\n\n    fun restoreProfiles(actions: List<Pair<Int, ProxyEntity>>) =\n        restoreProfileRows(actions) { HubDatabase.proxyDao.addProxy(it) }\n\n    /** Preserve individual writes, iteration order and the pending set on failure. */\n    internal fun <T> savePendingOrder(updated: MutableSet<T>, write: (T) -> Unit) {\n        updated.forEach(write)\n        updated.clear()\n    }\n\n    /** Profiles were already deleted; restore the original entities without allocating new IDs. */\n    internal fun restoreProfileRows(actions: List<Pair<Int, ProxyEntity>>, insert: (ProxyEntity) -> Unit) {\n        for ((_, item) in actions) {\n            insert(item)\n        }\n    }\n}\n"
    # 12.10e3a: stable ID pending map replaces mutable entity HashSet.
    for old, new in (
        ("MutableSet<ProxyEntity>", "MutableMap<Long, ProxyEntity>"),
        ("MutableSet<ProxyGroup>", "MutableMap<Long, ProxyGroup>"),
        ("/** Preserve individual writes, iteration order and the pending set on failure. */", "/** Write each stable ID once in first-touch order; keep pending entries on failure. */"),
        ("updated: MutableSet<T>", "updated: MutableMap<Long, T>"),
        ("updated.forEach(write)", "updated.values.forEach(write)"),
    ):
        if helper.count(old) != 1:
            raise SystemExit("Missing historical list persistence anchor")
        helper = helper.replace(old, new, 1)
    # 12.10e3b: replace full-row writes with precisely scoped SQL calls.
    old = "    fun saveProfileOrder(updated: MutableMap<Long, ProxyEntity>) =\n        savePendingOrder(updated) { HubDatabase.proxyDao.updateProxy(it) }\n\n    fun saveGroupOrder(updated: MutableMap<Long, ProxyGroup>) =\n        savePendingOrder(updated) { HubDatabase.groupDao.updateGroup(it) }"
    new = "    fun saveProfileOrder(updated: MutableMap<Long, ProxyEntity>) =\n        writeProfileOrder(updated) { id, groupId, order -> HubDatabase.proxyDao.updateUserOrder(id, groupId, order) }\n\n    fun saveGroupOrder(updated: MutableMap<Long, ProxyGroup>) =\n        writeGroupOrder(updated) { id, order -> HubDatabase.groupDao.updateUserOrder(id, order) }\n\n    internal fun writeProfileOrder(updated: MutableMap<Long, ProxyEntity>, write: (Long, Long, Long) -> Unit) =\n        savePendingOrder(updated) { write(it.id, it.groupId, it.userOrder) }\n\n    internal fun writeGroupOrder(updated: MutableMap<Long, ProxyGroup>, write: (Long, Long) -> Unit) =\n        savePendingOrder(updated) { write(it.id, it.userOrder) }"
    if helper.count(old) != 1:
        raise SystemExit("Missing historical full-row order write anchor")
    helper = helper.replace(old, new, 1)
    # 12.10e3c: immutable order edit batches replace background access to UI maps.
    old = "    fun saveProfileOrder(updated: MutableMap<Long, ProxyEntity>) =\n        writeProfileOrder(updated) { id, groupId, order -> HubDatabase.proxyDao.updateUserOrder(id, groupId, order) }\n\n    fun saveGroupOrder(updated: MutableMap<Long, ProxyGroup>) =\n        writeGroupOrder(updated) { id, order -> HubDatabase.groupDao.updateUserOrder(id, order) }\n\n    internal fun writeProfileOrder(updated: MutableMap<Long, ProxyEntity>, write: (Long, Long, Long) -> Unit) =\n        savePendingOrder(updated) { write(it.id, it.groupId, it.userOrder) }\n\n    internal fun writeGroupOrder(updated: MutableMap<Long, ProxyGroup>, write: (Long, Long) -> Unit) =\n        savePendingOrder(updated) { write(it.id, it.userOrder) }\n\n    fun restoreProfiles(actions: List<Pair<Int, ProxyEntity>>) =\n        restoreProfileRows(actions) { HubDatabase.proxyDao.addProxy(it) }\n\n    /** Write each stable ID once in first-touch order; keep pending entries on failure. */\n    internal fun <T> savePendingOrder(updated: MutableMap<Long, T>, write: (T) -> Unit) {\n        updated.values.forEach(write)\n        updated.clear()\n    }\n\n"
    new = "    data class ProfileOrderEdit(val id: Long, val groupId: Long, val order: Long)\n    data class GroupOrderEdit(val id: Long, val order: Long)\n\n    fun saveProfileOrder(edits: List<ProfileOrderEdit>) =\n        writeProfileOrder(edits) { id, groupId, order -> HubDatabase.proxyDao.updateUserOrder(id, groupId, order) }\n\n    fun saveGroupOrder(edits: List<GroupOrderEdit>) =\n        writeGroupOrder(edits) { id, order -> HubDatabase.groupDao.updateUserOrder(id, order) }\n\n    internal fun writeProfileOrder(edits: List<ProfileOrderEdit>, write: (Long, Long, Long) -> Unit) {\n        edits.forEach { write(it.id, it.groupId, it.order) }\n    }\n\n    internal fun writeGroupOrder(edits: List<GroupOrderEdit>, write: (Long, Long) -> Unit) {\n        edits.forEach { write(it.id, it.order) }\n    }\n\n    fun restoreProfiles(actions: List<Pair<Int, ProxyEntity>>) =\n        restoreProfileRows(actions) { HubDatabase.proxyDao.addProxy(it) }\n\n"
    if helper.count(old) != 1:
        raise SystemExit("Missing historical order snapshot anchor")
    helper = helper.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/database/ProfileGroupListPersistence.kt") != helper:
        raise SystemExit("Profile/group list persistence differs from reviewed implementation")
    return expected


def reconstruct_configuration_presentation(expected, sources):
    for old, new in (
        ("                val lower = name.lowercase()\n                configurationIdList.addAll(configurationList.filter {\n                    it.value.displayName().lowercase().contains(lower) ||\n                            it.value.displayType().lowercase().contains(lower) ||\n                            it.value.displayAddress().lowercase().contains(lower)\n                }.keys)", "                configurationIdList.addAll(ProfileListPresentationPolicy.filteredIds(\n                    configurationList, name, { it.displayName() }, { it.displayType() }, { it.displayAddress() }\n                ))"),
        ("                var newProfiles = HubDatabase.proxyDao.getByGroup(proxyGroup.id)\n                when (proxyGroup.order) {\n                    GroupOrder.BY_NAME -> {\n                        newProfiles = newProfiles.sortedBy { it.displayName() }\n\n                    }\n\n                    GroupOrder.BY_DELAY -> {\n                        newProfiles =\n                            newProfiles.sortedBy { if (it.status == 1) it.ping else 114514 }\n                    }\n                }", "                val newProfiles = ProfileListPresentationPolicy.sorted(\n                    HubDatabase.proxyDao.getByGroup(proxyGroup.id), proxyGroup.order,\n                    { it.displayName() }, { it.status }, { it.ping }\n                )"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical configuration presentation anchor")
        expected = expected.replace(old, new, 1)
    helper = "package com.niefigger.hub.ui.profile.list\n\nimport com.niefigger.hub.GroupOrder\n\n/** Profile list presentation only; no database, Android view or service ownership. */\ninternal object ProfileListPresentationPolicy {\n    fun <T> filteredIds(\n        profiles: Map<Long, T>, query: String,\n        name: (T) -> String, type: (T) -> String, address: (T) -> String,\n    ): Set<Long> {\n        val lower = query.lowercase()\n        return profiles.filter {\n            name(it.value).lowercase().contains(lower) ||\n                type(it.value).lowercase().contains(lower) ||\n                address(it.value).lowercase().contains(lower)\n        }.keys\n    }\n\n    fun <T> sorted(\n        profiles: List<T>, order: Int,\n        name: (T) -> String, status: (T) -> Int, ping: (T) -> Int,\n    ): List<T> = when (order) {\n        GroupOrder.BY_NAME -> profiles.sortedBy { name(it) }\n        GroupOrder.BY_DELAY -> profiles.sortedBy { if (status(it) == 1) ping(it) else 114514 }\n        else -> profiles\n    }\n}\n"
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/list/ProfileListPresentationPolicy.kt") != helper:
        raise SystemExit("Profile list presentation differs from reviewed implementation")
    return expected


def reconstruct_group_pager_selection(expected, sources):
    for old, new in (
        ("                var newGroupList = ArrayList(HubDatabase.groupDao.allGroups())\n                if (newGroupList.isEmpty()) {\n                    HubDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))\n                    newGroupList = ArrayList(HubDatabase.groupDao.allGroups())\n                }\n                newGroupList.find { it.ungrouped }?.let {\n                    if (HubDatabase.proxyDao.countByGroup(it.id) == 0L) {\n                        newGroupList.remove(it)\n                    }\n                }", "                val newGroupList = GroupPagerSelectionPolicy.loadGroups(\n                    allGroups = { HubDatabase.groupDao.allGroups() },\n                    createGroup = { HubDatabase.groupDao.createGroup(it) },\n                    countByGroup = { HubDatabase.proxyDao.countByGroup(it) },\n                )"),
        ("                var selectedGroup = selectedItem?.groupId ?: DataStore.currentGroupId()\n                var set = false\n                if (selectedGroup > 0L) {\n                    selectedGroupIndex = newGroupList.indexOfFirst { it.id == selectedGroup }\n                    set = true\n                } else if (groupList.size == 1) {\n                    selectedGroup = groupList[0].id\n                    if (DataStore.selectedGroup != selectedGroup) {\n                        DataStore.selectedGroup = selectedGroup\n                    }\n                }", "                val set = GroupPagerSelectionPolicy.selectPage(\n                    newGroupList,\n                    readSelected = { selectedItem?.groupId ?: DataStore.currentGroupId() },\n                    previousGroups = { groupList },\n                    readStoredSelection = { DataStore.selectedGroup },\n                    writeStoredSelection = { DataStore.selectedGroup = it },\n                    updateIndex = { selectedGroupIndex = it },\n                )"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical group pager anchor")
        expected = expected.replace(old, new, 1)
    helper = "package com.niefigger.hub.ui.profile.list\n\nimport com.niefigger.hub.database.ProxyGroup\n\n/** Pager-specific group visibility and selection; view callbacks remain with the adapter. */\ninternal object GroupPagerSelectionPolicy {\n    fun loadGroups(\n        allGroups: () -> List<ProxyGroup>,\n        createGroup: (ProxyGroup) -> Unit,\n        countByGroup: (Long) -> Long,\n    ): ArrayList<ProxyGroup> {\n        var groups = ArrayList(allGroups())\n        if (groups.isEmpty()) {\n            createGroup(ProxyGroup(ungrouped = true))\n            groups = ArrayList(allGroups())\n        }\n        groups.find { it.ungrouped }?.let {\n            if (countByGroup(it.id) == 0L) {\n                groups.remove(it)\n            }\n        }\n        return groups\n    }\n\n    /** Return whether the pager should set its current item, preserving the old-list fallback. */\n    fun selectPage(\n        groups: List<ProxyGroup>,\n        readSelected: () -> Long,\n        previousGroups: () -> List<ProxyGroup>,\n        readStoredSelection: () -> Long,\n        writeStoredSelection: (Long) -> Unit,\n        updateIndex: (Int) -> Unit,\n    ): Boolean {\n        var selectedGroup = readSelected()\n        if (selectedGroup > 0L) {\n            updateIndex(groups.indexOfFirst { it.id == selectedGroup })\n            return true\n        } else if (previousGroups().size == 1) {\n            selectedGroup = previousGroups()[0].id\n            if (readStoredSelection() != selectedGroup) {\n                writeStoredSelection(selectedGroup)\n            }\n        }\n        return false\n    }\n}\n"
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/list/GroupPagerSelectionPolicy.kt") != helper:
        raise SystemExit("Group pager selection differs from reviewed implementation")
    return expected


def reconstruct_drag_order(expected, relative, sources):
    if relative == "ui/ConfigurationFragment.kt":
        mappings = (
            ("private val updated = HashSet<ProxyEntity>()", "private val updated = LinkedHashMap<Long, ProxyEntity>()"),
            ("            fun move(from: Int, to: Int) {\n                val first = getItemAt(from)\n                var previousOrder = first.userOrder\n                val (step, range) = if (from < to) Pair(1, from until to) else Pair(\n                    -1, to + 1 downTo from\n                )\n                for (i in range) {\n                    val next = getItemAt(i + step)\n                    val order = next.userOrder\n                    next.userOrder = previousOrder\n                    previousOrder = order\n                    configurationIdList[i] = next.id\n                    updated.add(next)\n                }\n                first.userOrder = previousOrder\n                configurationIdList[to] = first.id\n                updated.add(first)\n                notifyItemMoved(from, to)\n            }\n", "            fun move(from: Int, to: Int) {\n                DragOrderPolicy.move(from, to,\n                    itemAt = { getItemAt(it) },\n                    placeAt = { index, item -> configurationIdList[index] = item.id },\n                    readOrder = { it.userOrder },\n                    writeOrder = { item, order -> item.userOrder = order },\n                    markUpdated = { updated[it.id] = it },\n                )\n                notifyItemMoved(from, to)\n            }\n"),
        )
    elif relative == "ui/GroupFragment.kt":
        mappings = (
            ("private val updated = HashSet<ProxyGroup>()", "private val updated = LinkedHashMap<Long, ProxyGroup>()"),
            ("        fun move(from: Int, to: Int) {\n            val first = groupList[from]\n            var previousOrder = first.userOrder\n            val (step, range) = if (from < to) Pair(1, from until to) else Pair(\n                -1, to + 1 downTo from\n            )\n            for (i in range) {\n                val next = groupList[i + step]\n                val order = next.userOrder\n                next.userOrder = previousOrder\n                previousOrder = order\n                groupList[i] = next\n                updated.add(next)\n            }\n            first.userOrder = previousOrder\n            groupList[to] = first\n            updated.add(first)\n            notifyItemMoved(from, to)\n        }\n", "        fun move(from: Int, to: Int) {\n            DragOrderPolicy.move(from, to,\n                itemAt = { groupList[it] },\n                placeAt = { index, item -> groupList[index] = item },\n                readOrder = { it.userOrder },\n                writeOrder = { item, order -> item.userOrder = order },\n                markUpdated = { updated[it.id] = it },\n            )\n            notifyItemMoved(from, to)\n        }\n"),
        )
    else:
        raise SystemExit("Unexpected drag source: " + relative)
    for old, new in mappings:
        if expected.count(old) != 1:
            raise SystemExit("Missing historical drag order anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/reorder/DragOrderPolicy.kt") != "package com.niefigger.hub.ui.reorder\n\n/** Rotate existing order slots; the adapter owns its list and pending stable-ID map. */\ninternal object DragOrderPolicy {\n    fun <T> move(\n        from: Int, to: Int,\n        itemAt: (Int) -> T,\n        placeAt: (Int, T) -> Unit,\n        readOrder: (T) -> Long,\n        writeOrder: (T, Long) -> Unit,\n        markUpdated: (T) -> Unit,\n    ) {\n        val first = itemAt(from)\n        var previousOrder = readOrder(first)\n        val (step, range) = if (from < to) Pair(1, from until to) else Pair(\n            -1, from downTo to + 1\n        )\n        for (i in range) {\n            val next = itemAt(i + step)\n            val order = readOrder(next)\n            writeOrder(next, previousOrder)\n            previousOrder = order\n            placeAt(i, next)\n            markUpdated(next)\n        }\n        writeOrder(first, previousOrder)\n        placeAt(to, first)\n        markUpdated(first)\n    }\n}\n":
        raise SystemExit("Drag order policy differs from reviewed implementation")
    return expected


def reconstruct_async_drag_commit(expected, relative, sources):
    if relative == "ui/ConfigurationFragment.kt":
        mappings = (
            ("private val updated = LinkedHashMap<Long, ProxyEntity>()", "private val updated = DragCommitQueue<ProfileGroupListPersistence.ProfileOrderEdit>()"),
            ("markUpdated = { updated[it.id] = it },", "markUpdated = { updated.stage(it.id, ProfileGroupListPersistence.ProfileOrderEdit(it.id, it.groupId, it.userOrder)) },"),
            ("            fun commitMove() = runOnDefaultDispatcher {\n                ProfileGroupListPersistence.saveProfileOrder(updated)\n            }", "            fun commitMove() {\n                if (!updated.submit()) return\n                runOnDefaultDispatcher {\n                    try {\n                        updated.drain { ProfileGroupListPersistence.saveProfileOrder(it) }\n                    } catch (e: kotlinx.coroutines.CancellationException) {\n                        throw e\n                    } catch (e: Exception) {\n                        Logs.e(e)\n                        onMainDispatcher {\n                            if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                                .setMessage(e.message ?: \"Unable to save order\")\n                                .setPositiveButton(android.R.string.ok, null).show()\n                        }\n                    }\n                }\n            }"),
        )
    elif relative == "ui/GroupFragment.kt":
        mappings = (
            ("private val updated = LinkedHashMap<Long, ProxyGroup>()", "private val updated = DragCommitQueue<ProfileGroupListPersistence.GroupOrderEdit>()"),
            ("markUpdated = { updated[it.id] = it },", "markUpdated = { updated.stage(it.id, ProfileGroupListPersistence.GroupOrderEdit(it.id, it.userOrder)) },"),
            ("        fun commitMove() = runOnDefaultDispatcher {\n            ProfileGroupListPersistence.saveGroupOrder(updated)\n        }", "        fun commitMove() {\n            if (!updated.submit()) return\n            runOnDefaultDispatcher {\n                try {\n                    updated.drain { ProfileGroupListPersistence.saveGroupOrder(it) }\n                } catch (e: kotlinx.coroutines.CancellationException) {\n                    throw e\n                } catch (e: Exception) {\n                    Logs.e(e)\n                    onMainDispatcher {\n                        if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())\n                            .setMessage(e.message ?: \"Unable to save order\")\n                            .setPositiveButton(android.R.string.ok, null).show()\n                    }\n                }\n            }\n        }"),
        )
    else:
        raise SystemExit("Unexpected async drag source: " + relative)
    for old, new in mappings:
        if expected.count(old) != 1:
            raise SystemExit("Missing historical async drag anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/reorder/DragCommitQueue.kt") != "package com.niefigger.hub.ui.reorder\n\n/**\n * One worker per adapter. Stage immutable order edits, publish only at drag commit,\n * and never hold the monitor during database writes.\n */\ninternal class DragCommitQueue<T> {\n    private val staged = LinkedHashMap<Long, T>()\n    private val queued = LinkedHashMap<Long, T>()\n    private var running = false\n\n    @Synchronized\n    fun stage(id: Long, edit: T) {\n        staged[id] = edit\n    }\n\n    /** True grants the caller ownership of the sole drain worker. */\n    @Synchronized\n    fun submit(): Boolean {\n        queued.putAll(staged)\n        staged.clear()\n        if (running || queued.isEmpty()) return false\n        running = true\n        return true\n    }\n\n    @Synchronized\n    private fun take(): Map<Long, T>? {\n        if (queued.isEmpty()) {\n            running = false\n            return null\n        }\n        return LinkedHashMap(queued).also { queued.clear() }\n    }\n\n    /** Only the caller that acquired submit ownership may drain. */\n    fun drain(write: (List<T>) -> Unit) {\n        while (true) {\n            val batch = take() ?: return\n            try {\n                write(batch.values.toList())\n            } catch (failure: Throwable) {\n                synchronized(this) {\n                    // Retry the whole failed batch on the next submit; newer\n                    // committed edits for the same ID always take precedence.\n                    val newer = LinkedHashMap(queued)\n                    queued.clear()\n                    queued.putAll(batch)\n                    queued.putAll(newer)\n                    running = false\n                }\n                throw failure\n            }\n        }\n    }\n}\n":
        raise SystemExit("Drag commit queue differs from reviewed implementation")
    return expected


def reconstruct_profile_test_result_persistence(expected, sources):
    for old, new in (
        ("                                        val stored = HubDatabase.instance.runInTransaction(java.util.concurrent.Callable {\n                                            val latest = HubDatabase.proxyDao.getById(profile.id)\n                                            latest != null && latest.groupId == groupId &&\n                                                latest.type == profile.type && latest.requireBean() == testedBean &&\n                                                HubDatabase.proxyDao.updateTestResult(profile.id, groupId, status, ping, error) > 0\n                                        })", "                                        val stored = ProfileTestResultPersistence.store(\n                                            profile.id, groupId, profile.type, testedBean, status, ping, error\n                                        )"),
        ("import com.niefigger.hub.database.ProfileManager\n", "import com.niefigger.hub.database.ProfileManager\nimport com.niefigger.hub.database.ProfileTestResultPersistence\n"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical URL test persistence anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/database/ProfileTestResultPersistence.kt") != "package com.niefigger.hub.database\n\nimport com.niefigger.hub.fmt.AbstractBean\nimport java.util.concurrent.Callable\n\n/** Test metadata is committed only against the configuration actually tested. */\ninternal object ProfileTestResultPersistence {\n    fun store(\n        profileId: Long, groupId: Long, type: Int, testedBean: AbstractBean,\n        status: Int, ping: Int, error: String?,\n    ): Boolean = HubDatabase.instance.runInTransaction(Callable {\n        storeIfCurrent(profileId, groupId, type, testedBean, status, ping, error,\n            read = { HubDatabase.proxyDao.getById(it) },\n            write = { id, group, state, delay, message ->\n                HubDatabase.proxyDao.updateTestResult(id, group, state, delay, message)\n            })\n    })\n\n    /** Caller owns the transaction encompassing the comparison and metadata write. */\n    internal fun storeIfCurrent(\n        profileId: Long, groupId: Long, type: Int, testedBean: AbstractBean,\n        status: Int, ping: Int, error: String?,\n        read: (Long) -> ProxyEntity?,\n        write: (Long, Long, Int, Int, String?) -> Int,\n    ): Boolean {\n        val latest = read(profileId)\n        return latest != null && latest.groupId == groupId &&\n            latest.type == type && latest.requireBean() == testedBean &&\n            write(profileId, groupId, status, ping, error) > 0\n    }\n}\n":
        raise SystemExit("Profile test result persistence differs from reviewed implementation")
    return expected


def reconstruct_legacy_ping_results(expected, sources):
    for old, new in (
        ("import java.util.concurrent.ConcurrentHashMap\n", ""),
        ("        val results: MutableSet<ProxyEntity> = ConcurrentHashMap.newKeySet()", "        internal val results = LegacyPingResults()"),
        ("        fun update(profile: ProxyEntity) {\n            if (dialogStatus.get() != 2) {\n                results.add(profile)\n            }", "        fun update(profile: ProxyEntity, testedBean: AbstractBean) {\n            results.record(profile, testedBean)"),
        ("        val testJobs = mutableListOf<Job>()\n        val group = DataStore.currentGroup()", "        val group = DataStore.currentGroup()"),
        ("        val mainJob = runOnDefaultDispatcher {\n            val profilesList = HubDatabase.proxyDao.getByGroup(group.id).filter {", "        val mainJob = runOnDefaultDispatcher {\n            val testJobs = mutableListOf<Job>()\n            val profilesList = HubDatabase.proxyDao.getByGroup(group.id).filter {"),
        ("                        profile.status = 0\n                        var address = profile.requireBean().serverAddress", "                        val testedBean = profile.requireBean().clone()\n                        profile.status = 0\n                        var address = testedBean.serverAddress"),
        ("                                            address, profile.requireBean().serverPort", "                                            address, testedBean.serverPort"),
        ("        test.cancel = {\n            test.dialogStatus.set(2)\n            dialog.dismiss()\n            runOnDefaultDispatcher {\n                mainJob.cancel()\n                testJobs.forEach { it.cancel() }\n                test.results.forEach {\n                    try {\n                        ProfileManager.updateProfile(it)\n                    } catch (e: Exception) {\n                        Logs.w(e)\n                    }\n                }\n                GroupManager.postReload(DataStore.currentGroupId())\n                ProcessRuntimeState.runningTest = false\n            }\n        }", "        test.cancel = cancel@{\n            val completed = test.results.finish() ?: return@cancel\n            test.dialogStatus.set(2)\n            dialog.dismiss()\n            mainJob.cancel()\n            runOnDefaultDispatcher {\n                try {\n                    completed.forEach { result ->\n                        try {\n                            val stored = ProfileTestResultPersistence.store(\n                                result.profileId, result.groupId, result.type, result.testedBean,\n                                result.status, result.ping, result.error,\n                            )\n                            if (stored) ProfileManager.postUpdate(result.profileId)\n                        } catch (e: kotlinx.coroutines.CancellationException) {\n                            throw e\n                        } catch (e: Exception) {\n                            Logs.w(e)\n                        }\n                    }\n                    GroupManager.postReload(group.id)\n                } finally {\n                    ProcessRuntimeState.runningTest = false\n                }\n            }\n        }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical legacy ping anchor")
        expected = expected.replace(old, new, 1)
    if expected.count("test.update(profile)") != 3:
        raise SystemExit("Legacy ping result publication count changed")
    expected = expected.replace("test.update(profile)", "test.update(profile, testedBean)")
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/testing/LegacyPingResults.kt") != "package com.niefigger.hub.ui.profile.testing\n\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.fmt.AbstractBean\n\n/** A single completion owner receives only results published before the batch closes. */\ninternal class LegacyPingResults {\n    data class Result(\n        val profileId: Long, val groupId: Long, val type: Int,\n        val testedBean: AbstractBean, val status: Int, val ping: Int, val error: String?,\n    )\n\n    private val completed = LinkedHashMap<Long, Result>()\n    private var closed = false\n\n    /** testedBean is the worker-owned clone captured before probing. */\n    @Synchronized\n    fun record(profile: ProxyEntity, testedBean: AbstractBean) {\n        if (closed) return\n        completed[profile.id] = Result(profile.id, profile.groupId, profile.type,\n            testedBean, profile.status, profile.ping, profile.error)\n    }\n\n    /** Null means another completion or cancellation already claimed the batch. */\n    @Synchronized\n    fun finish(): List<Result>? {\n        if (closed) return null\n        closed = true\n        return completed.values.toList().also { completed.clear() }\n    }\n}\n":
        raise SystemExit("Legacy ping results differs from reviewed implementation")
    return expected


def reconstruct_url_test_batch(expected, sources):
    for old, new in (
        ("import kotlinx.coroutines.coroutineScope\n", ""),
        ("import com.niefigger.hub.plugin.PluginManager\n", ""),
        ("                val queue = ConcurrentLinkedQueue(profiles)\n", "                val batch = UrlTestBatch(profiles)\n"),
        ("                coroutineScope {\n                    repeat(workerCount) {\n                        launch {\n                            while (isActive) {\n                                val profile = queue.poll() ?: break\n                                try {\n                                    // Snapshot before the builder mutates runtime-only bean fields.\n                                    val testedBean = profile.requireBean().clone()\n                                    val result = withContext(Dispatchers.IO) {\n                                        try {\n                                            Triple(1, tester.doTest(profile), null)\n                                        } catch (e: com.niefigger.hub.bg.proto.ActiveProfileChangedException) {\n                                            null\n                                        } catch (e: PluginManager.PluginNotFoundException) {\n                                            Triple(2, 0, e.readableMessage)\n                                        } catch (e: kotlinx.coroutines.CancellationException) {\n                                            throw e\n                                        } catch (e: com.niefigger.hub.bg.proto.LatencyControlException) {\n                                            // A broken local controller says nothing about the server.\n                                            Logs.w(e)\n                                            null\n                                        } catch (e: Exception) {\n                                            when (com.niefigger.hub.bg.proto.LatencyPolicy.failure(e)) {\n                                                com.niefigger.hub.bg.proto.LatencyPolicy.Failure.TIMEOUT ->\n                                                    Triple(2, 0, app.getString(R.string.connection_test_timeout))\n                                                com.niefigger.hub.bg.proto.LatencyPolicy.Failure.REFUSED ->\n                                                    Triple(2, 0, app.getString(R.string.connection_test_refused))\n                                                else -> Triple(3, 0, e.readableMessage)\n                                            }\n                                        }\n                                    }\n                                    ensureActive()\n                                    if (result != null) withContext(Dispatchers.IO) {\n                                        val (status, ping, error) = result\n                                        // A subscription refresh or edit can replace the bean\n                                        // while a latency probe is running. Commit only against\n                                        // the same configuration, atomically with the comparison.\n                                        val stored = ProfileTestResultPersistence.store(\n                                            profile.id, groupId, profile.type, testedBean, status, ping, error\n                                        )\n                                        if (stored) ProfileManager.postUpdate(profile.id)\n                                    }\n                                } catch (e: kotlinx.coroutines.CancellationException) {\n                                    throw e\n                                } catch (e: Exception) {\n                                    Logs.w(e)\n                                } finally {\n                                    urlTestPending.value = urlTestPending.value - profile.id\n                                }\n                            }\n                        }\n                    }\n                }\n", "                batch.run(workerCount) { profile ->\n                    try {\n                        // Snapshot before the builder mutates runtime-only bean fields.\n                        val testedBean = profile.requireBean().clone()\n                        val result = withContext(Dispatchers.IO) {\n                            UrlTestOutcome.probe(\n                                timeoutMessage = { app.getString(R.string.connection_test_timeout) },\n                                refusedMessage = { app.getString(R.string.connection_test_refused) },\n                                readableMessage = { it.readableMessage },\n                                logControlFailure = { Logs.w(it) },\n                            ) { tester.doTest(profile) }\n                        }\n                        ensureActive()\n                        if (result != null) withContext(Dispatchers.IO) {\n                            val (status, ping, error) = result\n                            // A subscription refresh or edit can replace the bean\n                            // while a latency probe is running. Commit only against\n                            // the same configuration, atomically with the comparison.\n                            val stored = ProfileTestResultPersistence.store(\n                                profile.id, groupId, profile.type, testedBean, status, ping, error\n                            )\n                            if (stored) ProfileManager.postUpdate(profile.id)\n                        }\n                    } catch (e: kotlinx.coroutines.CancellationException) {\n                        throw e\n                    } catch (e: Exception) {\n                        Logs.w(e)\n                    } finally {\n                        urlTestPending.value = urlTestPending.value - profile.id\n                    }\n                }\n"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical URL test batch anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/testing/UrlTestBatch.kt") != "package com.niefigger.hub.ui.profile.testing\n\nimport com.niefigger.hub.bg.proto.ActiveProfileChangedException\nimport com.niefigger.hub.bg.proto.LatencyControlException\nimport com.niefigger.hub.bg.proto.LatencyPolicy\nimport com.niefigger.hub.plugin.PluginManager\nimport kotlinx.coroutines.CancellationException\nimport kotlinx.coroutines.CoroutineScope\nimport kotlinx.coroutines.coroutineScope\nimport kotlinx.coroutines.isActive\nimport kotlinx.coroutines.launch\nimport java.util.concurrent.ConcurrentLinkedQueue\n\n/** One batch retains the caller's coroutine context and worker admission policy. */\ninternal class UrlTestBatch<T>(profiles: Collection<T>) {\n    private val queue = ConcurrentLinkedQueue(profiles)\n\n    suspend fun run(workerCount: Int, process: suspend CoroutineScope.(T) -> Unit) {\n        coroutineScope {\n            repeat(workerCount) {\n                launch {\n                    while (isActive) {\n                        val profile = queue.poll() ?: break\n                        process(profile)\n                    }\n                }\n            }\n        }\n    }\n}\n\n/** Null is a skipped result, not evidence that the remote profile is unavailable. */\ninternal object UrlTestOutcome {\n    data class Result(val status: Int, val ping: Int, val error: String?)\n\n    suspend fun probe(\n        timeoutMessage: () -> String,\n        refusedMessage: () -> String,\n        readableMessage: (Exception) -> String,\n        logControlFailure: (Exception) -> Unit,\n        test: suspend () -> Int,\n    ): Result? = try {\n        Result(1, test(), null)\n    } catch (e: ActiveProfileChangedException) {\n        null\n    } catch (e: PluginManager.PluginNotFoundException) {\n        Result(2, 0, readableMessage(e))\n    } catch (e: CancellationException) {\n        throw e\n    } catch (e: LatencyControlException) {\n        logControlFailure(e)\n        null\n    } catch (e: Exception) {\n        when (LatencyPolicy.failure(e)) {\n            LatencyPolicy.Failure.TIMEOUT -> Result(2, 0, timeoutMessage())\n            LatencyPolicy.Failure.REFUSED -> Result(2, 0, refusedMessage())\n            else -> Result(3, 0, readableMessage(e))\n        }\n    }\n}\n":
        raise SystemExit("URL test batch differs from reviewed implementation")
    return expected


def reconstruct_profile_editor_menu(expected, sources):
    for old, new in (
        ("            if (DataStore.editingId != 0L // not new profile\n                && HubDatabase.groupDao.getById(DataStore.editingGroup)?.type == GroupType.BASIC // not in subscription group\n                && HubDatabase.groupDao.allGroups()\n                    .filter { it.type == GroupType.BASIC }.size > 1 // have other basic group\n            ) isVisible = true", "            if (ProfileEditorMenuPolicy.canMove(\n                    editingId = { DataStore.editingId },\n                    isBasicEditingGroup = { HubDatabase.groupDao.getById(DataStore.editingGroup)?.type == GroupType.BASIC },\n                    basicGroupCount = { HubDatabase.groupDao.allGroups().filter { it.type == GroupType.BASIC }.size },\n                )\n            ) isVisible = true"),
        ("            if (Build.VERSION.SDK_INT >= 26 && DataStore.editingId != 0L) {", "            if (ProfileEditorMenuPolicy.canCreateShortcut(Build.VERSION.SDK_INT) { DataStore.editingId }) {"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile editor menu anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorMenuPolicy.kt") != "package com.niefigger.hub.ui.profile\n\n/** Keep preference and database reads lazy; unavailable actions must not query storage. */\ninternal object ProfileEditorMenuPolicy {\n    fun canMove(\n        editingId: () -> Long,\n        isBasicEditingGroup: () -> Boolean,\n        basicGroupCount: () -> Int,\n    ): Boolean = editingId() != 0L && isBasicEditingGroup() && basicGroupCount() > 1\n\n    fun canCreateShortcut(sdk: Int, editingId: () -> Long): Boolean =\n        sdk >= 26 && editingId() != 0L\n}\n":
        raise SystemExit("Profile editor menu policy differs from reviewed implementation")
    return expected


def reconstruct_profile_editor_save_gate(expected, sources):
    for old, new in (
        ("    protected var isSubscription by Delegates.notNull<Boolean>()\n", "    protected var isSubscription by Delegates.notNull<Boolean>()\n    private val saveGate = ProfileEditorSaveGate()\n"),
        ("    open suspend fun saveAndExit() {\n\n        val editingId = DataStore.editingId\n        if (editingId == 0L) {\n            val editingGroup = DataStore.editingGroup\n            ProfileManager.createProfile(editingGroup, createEntity().apply { serialize() })\n        } else {\n            if (proxyEntity == null) {\n                finish()\n                return\n            }\n            if (proxyEntity!!.id == DataStore.selectedProxy) {\n                NieFiggerHub.stopService()\n            }\n            ProfileManager.updateProfile(proxyEntity!!.apply { (requireBean() as T).serialize() })\n        }\n        finish()\n\n    }", "    open suspend fun saveAndExit() {\n        saveGate.run {\n            val editingId = DataStore.editingId\n            if (editingId == 0L) {\n                val editingGroup = DataStore.editingGroup\n                ProfileManager.createProfile(editingGroup, createEntity().apply { serialize() })\n            } else {\n                if (proxyEntity == null) {\n                    finish()\n                    return@run\n                }\n                if (proxyEntity!!.id == DataStore.selectedProxy) {\n                    NieFiggerHub.stopService()\n                }\n                ProfileManager.updateProfile(proxyEntity!!.apply { (requireBean() as T).serialize() })\n            }\n            finish()\n        }\n    }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile editor save anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorSaveGate.kt") != "package com.niefigger.hub.ui.profile\n\nimport java.util.concurrent.atomic.AtomicBoolean\n\n/** One admitted save per editor instance; a failed attempt may be retried. */\ninternal class ProfileEditorSaveGate {\n    private val claimed = AtomicBoolean(false)\n    val isClaimed: Boolean get() = claimed.get()\n\n    suspend fun run(save: suspend () -> Unit) {\n        if (!claimed.compareAndSet(false, true)) return\n        try {\n            save()\n        } catch (failure: Throwable) {\n            claimed.set(false)\n            throw failure\n        }\n    }\n}\n":
        raise SystemExit("Profile editor save gate differs from reviewed implementation")
    return expected


def reconstruct_profile_editor_persistence(expected, sources):
    for old, new in (
        ("import com.niefigger.hub.database.ProfileManager\n", "import com.niefigger.hub.database.ProfileManager\nimport com.niefigger.hub.database.ProfileEditorPersistence\nimport com.niefigger.hub.database.ProfileEditConflict\n"),
        ("    val proxyEntity by lazy { HubDatabase.proxyDao.getById(DataStore.editingId) }", "    private var editBaseline: ProfileEditorPersistence.Baseline? = null\n    val proxyEntity by lazy {\n        HubDatabase.proxyDao.getById(DataStore.editingId)?.also {\n            editBaseline = ProfileEditorPersistence.Baseline(it)\n        }\n    }"),
        ("    open suspend fun saveAndExit() {\n        saveGate.run {\n            val editingId = DataStore.editingId\n            if (editingId == 0L) {\n                val editingGroup = DataStore.editingGroup\n                ProfileManager.createProfile(editingGroup, createEntity().apply { serialize() })\n            } else {\n                if (proxyEntity == null) {\n                    finish()\n                    return@run\n                }\n                if (proxyEntity!!.id == DataStore.selectedProxy) {\n                    NieFiggerHub.stopService()\n                }\n                ProfileManager.updateProfile(proxyEntity!!.apply { (requireBean() as T).serialize() })\n            }\n            finish()\n        }\n    }", "    open suspend fun saveAndExit() {\n        try {\n            saveGate.run {\n                val editingId = DataStore.editingId\n                if (editingId == 0L) {\n                    val editingGroup = DataStore.editingGroup\n                    ProfileManager.createProfile(editingGroup, createEntity().apply { serialize() })\n                } else {\n                    val profile = proxyEntity\n                    if (profile == null) {\n                        finish()\n                        return@run\n                    }\n                    val baseline = editBaseline ?: throw ProfileEditConflict()\n                    if (baseline.id != editingId) throw ProfileEditConflict()\n                    if (profile.id == DataStore.selectedProxy) {\n                        NieFiggerHub.stopService()\n                    }\n                    val edited = (profile.requireBean() as T).apply { serialize() }\n                    ProfileManager.saveEditedProfile(baseline, edited)\n                }\n                finish()\n            }\n        } catch (e: ProfileEditConflict) {\n            onMainDispatcher {\n                if (!isFinishing && !isDestroyed) {\n                    MaterialAlertDialogBuilder(this@ProfileSettingsActivity)\n                        .setTitle(R.string.error_title)\n                        .setMessage(e.message)\n                        .setPositiveButton(android.R.string.ok, null)\n                        .show()\n                }\n            }\n        }\n    }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile editor persistence anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/database/ProfileEditorPersistence.kt") != "package com.niefigger.hub.database\n\nimport com.niefigger.hub.GroupType\nimport com.niefigger.hub.bg.root.RootBootInputs\nimport com.niefigger.hub.fmt.AbstractBean\nimport java.util.concurrent.Callable\n\ninternal class ProfileEditConflict : IllegalStateException(\"Profile changed. Reopen the editor.\")\n\n/** Apply a bean edit to the current row without restoring old traffic, test or order metadata. */\ninternal object ProfileEditorPersistence {\n    class Baseline(profile: ProxyEntity) {\n        val id = profile.id\n        val groupId = profile.groupId\n        val type = profile.type\n        private val bean = profile.requireBean().clone()\n\n        fun matches(current: ProxyEntity): Boolean =\n            current.id == id && current.groupId == groupId && current.type == type &&\n                current.requireBean().name == bean.name && current.requireBean() == bean\n    }\n\n    data class Edit(val previous: ProxyEntity, val updated: ProxyEntity)\n\n    fun save(baseline: Baseline, editedBean: AbstractBean): Edit =\n        RootBootInputs.fenceTransaction {\n            HubDatabase.instance.runInTransaction(Callable {\n                saveWithinTransaction(baseline, editedBean,\n                    read = { HubDatabase.proxyDao.getById(it) },\n                    write = { HubDatabase.proxyDao.updateProxy(it) },\n                )\n            })\n        }\n\n    /** Move only the fresh row; unsaved editor changes are not part of a move. */\n    fun move(profileId: Long, sourceGroupId: Long, targetGroupId: Long): Edit =\n        RouteProfiles.withDependencyFence {\n            RootBootInputs.fenceTransaction {\n                HubDatabase.instance.runInTransaction(Callable {\n                    moveWithinTransaction(profileId, sourceGroupId, targetGroupId,\n                        read = { HubDatabase.proxyDao.getById(it) },\n                        readGroup = { HubDatabase.groupDao.getById(it) },\n                        write = { HubDatabase.proxyDao.updateProxy(it) },\n                    )\n                })\n            }\n        }\n\n    internal fun moveWithinTransaction(\n        profileId: Long, sourceGroupId: Long, targetGroupId: Long,\n        read: (Long) -> ProxyEntity?, readGroup: (Long) -> ProxyGroup?,\n        write: (ProxyEntity) -> Int,\n    ): Edit {\n        val latest = read(profileId) ?: throw ProfileEditConflict()\n        if (latest.id != profileId || latest.groupId != sourceGroupId ||\n            sourceGroupId == targetGroupId) throw ProfileEditConflict()\n        if (readGroup(sourceGroupId)?.type != GroupType.BASIC ||\n            readGroup(targetGroupId)?.type != GroupType.BASIC) throw ProfileEditConflict()\n        val updated = latest.copy(groupId = targetGroupId)\n        if (write(updated) != 1) throw ProfileEditConflict()\n        return Edit(latest, updated)\n    }\n\n    /** The caller owns the transaction and boot lease. */\n    internal fun saveWithinTransaction(\n        baseline: Baseline, editedBean: AbstractBean,\n        read: (Long) -> ProxyEntity?, write: (ProxyEntity) -> Int,\n    ): Edit {\n        val latest = read(baseline.id) ?: throw ProfileEditConflict()\n        if (!baseline.matches(latest)) throw ProfileEditConflict()\n        val updated = latest.copy().putBean(editedBean)\n        if (updated.type != baseline.type) throw ProfileEditConflict()\n        if (write(updated) != 1) throw ProfileEditConflict()\n        return Edit(latest, updated)\n    }\n}\n":
        raise SystemExit("Profile editor persistence differs from reviewed implementation")
    return expected


def reconstruct_profile_editor_move(expected):
    for old, new in (
        ("    private var editBaseline: ProfileEditorPersistence.Baseline? = null\n", "    private val editorProfileId by lazy { intent.getLongExtra(EXTRA_PROFILE_ID, 0L) }\n    private var editBaseline: ProfileEditorPersistence.Baseline? = null\n"),
        ("        HubDatabase.proxyDao.getById(DataStore.editingId)?.also {", "        HubDatabase.proxyDao.getById(editorProfileId)?.also {"),
        ("            val editingId = intent.getLongExtra(EXTRA_PROFILE_ID, 0L)", "            val editingId = editorProfileId"),
        ("                val editingId = DataStore.editingId\n                if (editingId == 0L) {", "                val editingId = editorProfileId\n                if (DataStore.editingId != editingId) throw ProfileEditConflict()\n                if (editingId == 0L) {"),
        ("            onMainDispatcher {\n                if (!isFinishing && !isDestroyed) {\n                    MaterialAlertDialogBuilder(this@ProfileSettingsActivity)\n                        .setTitle(R.string.error_title)\n                        .setMessage(e.message)\n                        .setPositiveButton(android.R.string.ok, null)\n                        .show()\n                }\n            }", "            showEditConflict(e)"),
        ("    val child: MyPreferenceFragmentCompat\n", "    private suspend fun showEditConflict(e: ProfileEditConflict) {\n        onMainDispatcher {\n            if (!isFinishing && !isDestroyed) {\n                MaterialAlertDialogBuilder(this@ProfileSettingsActivity)\n                    .setTitle(R.string.error_title)\n                    .setMessage(e.message)\n                    .setPositiveButton(android.R.string.ok, null)\n                    .show()\n            }\n        }\n    }\n\n    private suspend fun moveProfileAndExit(sourceGroupId: Long, targetGroupId: Long) {\n        try {\n            saveGate.run {\n                if (editorProfileId == 0L || DataStore.editingId != editorProfileId)\n                    throw ProfileEditConflict()\n                ProfileManager.moveEditedProfile(editorProfileId, sourceGroupId, targetGroupId)\n                GroupManager.postUpdate(sourceGroupId) // reload\n                GroupManager.postUpdate(targetGroupId)\n                if (DataStore.editingId == editorProfileId)\n                    DataStore.editingGroup = targetGroupId // post switch animation\n                runOnMainDispatcher { finish() }\n            }\n        } catch (e: ProfileEditConflict) {\n            showEditConflict(e)\n        }\n    }\n\n    val child: MyPreferenceFragmentCompat\n"),
        ("                                        val oldGroupId = ent.groupId\n                                        val newGroupId = group.id\n                                        ent.groupId = newGroupId\n                                        ProfileManager.updateProfile(ent)\n                                        GroupManager.postUpdate(oldGroupId) // reload\n                                        GroupManager.postUpdate(newGroupId)\n                                        DataStore.editingGroup = newGroupId // post switch animation\n                                        runOnMainDispatcher {\n                                            activity.finish()\n                                        }", "                                        activity.moveProfileAndExit(ent.groupId, group.id)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile editor move anchor")
        expected = expected.replace(old, new, 1)
    return expected


def reconstruct_profile_editor_actions(expected, sources):
    for old, new in (
        ("                runOnDefaultDispatcher {\n                    (requireActivity() as ProfileSettingsActivity<*>).saveAndExit()\n                }", "                val host = requireActivity() as ProfileSettingsActivity<*>\n                runOnDefaultDispatcher {\n                    host.saveAndExit()\n                }"),
        ("                val host = requireActivity()\n                runOnDefaultDispatcher {\n                    try {\n                        ProfileManager.deleteProfile(arg.groupId, arg.profileId)\n                        onMainDispatcher { if (!host.isFinishing) host.finish() }\n                    } catch (e: Exception) {\n                        onMainDispatcher {\n                            if (!host.isFinishing && !host.isDestroyed)\n                                com.google.android.material.dialog.MaterialAlertDialogBuilder(host)\n                                    .setMessage(e.message ?: \"Unable to delete\")\n                                    .setPositiveButton(android.R.string.ok, null).show()\n                        }\n                    }\n                }", "                val host = requireActivity() as ProfileSettingsActivity<*>\n                val confirmed = arg\n                runOnDefaultDispatcher {\n                    host.deleteProfileAndExit(confirmed)\n                }"),
        ("        if (savedInstanceState == null) {\n            val editingId = editorProfileId\n            isSubscription = intent.getBooleanExtra(EXTRA_IS_SUBSCRIPTION, false)", "        isSubscription = intent.getBooleanExtra(EXTRA_IS_SUBSCRIPTION, false)\n        if (savedInstanceState == null) {\n            val editingId = editorProfileId"),
        ("    private suspend fun showEditConflict(e: ProfileEditConflict) {", "    private fun ownsEditorCache(): Boolean =\n        ProfileEditorActionPolicy.ownsCache(editorProfileId, DataStore.editingId)\n\n    private suspend fun deleteProfileAndExit(confirmed: ProfileIdArg) {\n        try {\n            saveGate.run {\n                if (!ownsEditorCache() || confirmed.profileId != editorProfileId || editorProfileId == 0L)\n                    throw ProfileEditConflict()\n                val current = HubDatabase.proxyDao.getById(editorProfileId)\n                if (!ProfileEditorActionPolicy.matchesDeleteTarget(\n                        editorProfileId, DataStore.editingId, confirmed.profileId, confirmed.groupId,\n                        current?.id, current?.groupId,\n                    )) throw ProfileEditConflict()\n                ProfileManager.deleteProfile(confirmed.groupId, confirmed.profileId)\n                onMainDispatcher { if (!isFinishing) finish() }\n            }\n        } catch (e: kotlinx.coroutines.CancellationException) {\n            throw e\n        } catch (e: ProfileEditConflict) {\n            showEditConflict(e)\n        } catch (e: Exception) {\n            onMainDispatcher {\n                if (!isFinishing && !isDestroyed)\n                    MaterialAlertDialogBuilder(this@ProfileSettingsActivity)\n                        .setMessage(e.message ?: \"Unable to delete\")\n                        .setPositiveButton(android.R.string.ok, null).show()\n            }\n        }\n    }\n\n    private suspend fun showEditConflict(e: ProfileEditConflict) {"),
        ("            if (ProfileEditorMenuPolicy.canMove(\n                    editingId = { DataStore.editingId },\n                    isBasicEditingGroup = { HubDatabase.groupDao.getById(DataStore.editingGroup)?.type == GroupType.BASIC },", "            if (ownsEditorCache() && ProfileEditorMenuPolicy.canMove(\n                    editingId = { editorProfileId },\n                    isBasicEditingGroup = { proxyEntity?.let { HubDatabase.groupDao.getById(it.groupId)?.type == GroupType.BASIC } == true },"),
        ("            if (ProfileEditorMenuPolicy.canCreateShortcut(Build.VERSION.SDK_INT) { DataStore.editingId }) {", "            if (ownsEditorCache() && ProfileEditorMenuPolicy.canCreateShortcut(Build.VERSION.SDK_INT) { editorProfileId }) {"),
        ("            callbackCustom?.let { it(DataStore.serverCustom) }", "            if (activity?.ownsEditorCache() == true) callbackCustom?.let { it(DataStore.serverCustom) }"),
        ("            callbackCustomOutbound?.let { it(DataStore.serverCustomOutbound) }", "            if (activity?.ownsEditorCache() == true) callbackCustomOutbound?.let { it(DataStore.serverCustomOutbound) }"),
        ("        override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {", "        override fun onOptionsItemSelected(item: MenuItem): Boolean {\n            val host = activity ?: return false\n            if (item.itemId in setOf(R.id.action_delete, R.id.action_apply, R.id.action_custom_outbound_json,\n                    R.id.action_custom_config_json, R.id.action_create_shortcut, R.id.action_move) &&\n                !host.ownsEditorCache()) {\n                runOnDefaultDispatcher { host.showEditConflict(ProfileEditConflict()) }\n                return true\n            }\n            return handleEditorAction(item)\n        }\n\n        private fun handleEditorAction(item: MenuItem): Boolean = when (item.itemId) {"),
        ("                if (DataStore.editingId == 0L) {\n                    requireActivity().finish()\n                } else {\n                    DeleteConfirmationDialogFragment().apply {\n                        arg(\n                            ProfileIdArg(\n                                DataStore.editingId, DataStore.editingGroup\n                            )\n                        )\n                        key()\n                    }.show(parentFragmentManager, null)\n                }", "                val host = requireActivity() as ProfileSettingsActivity<*>\n                if (host.editorProfileId == 0L) {\n                    host.finish()\n                } else {\n                    val profile = host.proxyEntity\n                    if (profile != null) {\n                        DeleteConfirmationDialogFragment().apply {\n                            arg(ProfileIdArg(profile.id, profile.groupId))\n                            key()\n                        }.show(parentFragmentManager, null)\n                    }\n                }"),
        ("                runOnDefaultDispatcher {\n                    activity?.saveAndExit()\n                }", "                val host = activity\n                runOnDefaultDispatcher {\n                    host?.saveAndExit()\n                }"),
        ("                val ent = activity.proxyEntity!!\n                val shortcut", "                val ent = activity.proxyEntity\n                if (ent == null) {\n                    runOnDefaultDispatcher { activity.showEditConflict(ProfileEditConflict()) }\n                    true\n                } else {\n                val shortcut"),
        ("                ShortcutManagerCompat.requestPinShortcut(activity, shortcut, null)\n            }", "                ShortcutManagerCompat.requestPinShortcut(activity, shortcut, null)\n                }\n            }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile editor action anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorActionPolicy.kt") != "package com.niefigger.hub.ui.profile\n\n/** Bind editor actions to the owning Activity identity, not an unrelated cache selection. */\ninternal object ProfileEditorActionPolicy {\n    fun ownsCache(editorId: Long, cacheId: Long): Boolean = editorId == cacheId\n\n    /** A preflight only; the removal owner must still validate its transactional target. */\n    fun matchesDeleteTarget(\n        editorId: Long, cacheId: Long, confirmedId: Long, confirmedGroupId: Long,\n        currentId: Long?, currentGroupId: Long?,\n    ): Boolean = editorId != 0L && ownsCache(editorId, cacheId) &&\n        confirmedId == editorId && currentId == confirmedId && currentGroupId == confirmedGroupId\n}\n":
        raise SystemExit("Profile editor action policy differs from reviewed implementation")
    return expected


def reconstruct_profile_editor_dirty_state(expected, sources):
    for old, new in (
        ("    private val saveGate = ProfileEditorSaveGate()\n", "    private val saveGate = ProfileEditorSaveGate()\n    private val dirtyState = ProfileEditorDirtyState()\n"),
        ("    override fun onCreate(savedInstanceState: Bundle?) {\n        super.onCreate(savedInstanceState)", "    override fun onCreate(savedInstanceState: Bundle?) {\n        dirtyState.prepare(restored = savedInstanceState != null)\n        super.onCreate(savedInstanceState)"),
        ("        DataStore.profileCacheStore.unregisterChangeListener(this)\n        super.onDestroy()", "        dirtyState.destroy { DataStore.profileCacheStore.unregisterChangeListener(this) }\n        super.onDestroy()"),
        ("        if (key != Key.PROFILE_DIRTY) {\n            DataStore.dirty = true\n        }", "        if (store === DataStore.profileCacheStore &&\n            dirtyState.shouldMarkDirty(key == Key.PROFILE_DIRTY, ::ownsEditorCache)) {\n            DataStore.dirty = true\n        }"),
        ("                DataStore.dirty = false\n                DataStore.profileCacheStore.registerChangeListener(this)", "                dirtyState.viewReady(ownsEditorCache(),\n                    resetDirty = { DataStore.dirty = false },\n                    register = { DataStore.profileCacheStore.registerChangeListener(this) },\n                )"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical editor dirty state anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorDirtyState.kt") != "package com.niefigger.hub.ui.profile\n\n/** Activity-owned listener lifetime. View callbacks run on Main, preference callbacks may not. */\ninternal class ProfileEditorDirtyState {\n    private var resetOnFirstView = false\n    @Volatile private var observing = false\n\n    fun prepare(restored: Boolean) {\n        resetOnFirstView = !restored\n    }\n\n    fun viewReady(ownsCache: Boolean, resetDirty: () -> Unit, register: () -> Unit) {\n        if (!ownsCache || observing) return\n        if (resetOnFirstView) {\n            resetDirty()\n            resetOnFirstView = false\n        }\n        observing = true\n        register()\n    }\n\n    fun shouldMarkDirty(isDirtyKey: Boolean, ownsCache: () -> Boolean): Boolean =\n        observing && !isDirtyKey && ownsCache()\n\n    fun destroy(unregister: () -> Unit) {\n        if (!observing) return\n        observing = false\n        unregister()\n    }\n}\n":
        raise SystemExit("Profile editor dirty state differs from reviewed implementation")
    return expected


def reconstruct_profile_editor_session(expected, sources):
    for old, new in (
        ("import com.niefigger.hub.database.ProfileEditorPersistence\n", "import com.niefigger.hub.database.ProxyEntity\n"),
        ("    private val editorProfileId by lazy { intent.getLongExtra(EXTRA_PROFILE_ID, 0L) }\n    private var editBaseline: ProfileEditorPersistence.Baseline? = null\n    val proxyEntity by lazy {\n        HubDatabase.proxyDao.getById(editorProfileId)?.also {\n            editBaseline = ProfileEditorPersistence.Baseline(it)\n        }\n    }\n    protected var isSubscription by Delegates.notNull<Boolean>()\n    private val saveGate = ProfileEditorSaveGate()", "    private val editorProfileId by lazy { intent.getLongExtra(EXTRA_PROFILE_ID, 0L) }\n    private lateinit var editorSession: ProfileEditorSession\n    val proxyEntity: ProxyEntity?\n        get() = editorSession.resolve { HubDatabase.proxyDao.getById(it) }\n    protected var isSubscription by Delegates.notNull<Boolean>()\n    private val saveGate get() = editorSession.saveGate"),
        ("        dirtyState.prepare(restored = savedInstanceState != null)\n        super.onCreate(savedInstanceState)\n        installBackGuard({ DataStore.dirty }) {", "        val restored = savedInstanceState != null\n        val retained = lastCustomNonConfigurationInstance as? ProfileEditorSession\n        val canRestore = restored && retained?.canRestore(editorProfileId, DataStore.editingId) == true\n        editorSession = if (canRestore) retained!! else ProfileEditorSession(editorProfileId)\n        isSubscription = intent.getBooleanExtra(EXTRA_IS_SUBSCRIPTION, false)\n        dirtyState.prepare(restored = restored)\n        super.onCreate(savedInstanceState)\n        if (restored && !canRestore) {\n            Toast.makeText(this, \"Editor session lost. Reopen the profile.\", Toast.LENGTH_LONG).show()\n            finish()\n            return\n        }\n        installBackGuard({ ownsEditorCache() && DataStore.dirty }) {"),
        ("        isSubscription = intent.getBooleanExtra(EXTRA_IS_SUBSCRIPTION, false)\n        if (savedInstanceState == null) {", "        if (!restored) {"),
        ("            runOnDefaultDispatcher {\n                if (editingId == 0L) {", "            runOnDefaultDispatcher {\n                if (isFinishing || isDestroyed || DataStore.editingId != editingId) return@runOnDefaultDispatcher\n                if (editingId == 0L) {"),
        ("                onMainDispatcher {\n                    supportFragmentManager.beginTransaction()", "                onMainDispatcher {\n                    if (isFinishing || isDestroyed || DataStore.editingId != editingId) return@onMainDispatcher\n                    editorSession.markReady()\n                    supportFragmentManager.beginTransaction()"),
        ("    open suspend fun saveAndExit() {", "    @Suppress(\"DEPRECATION\")\n    override fun onRetainCustomNonConfigurationInstance(): Any? =\n        editorSession.takeIf { it.ready }\n\n    open suspend fun saveAndExit() {"),
        ("                if (DataStore.editingId != editingId) throw ProfileEditConflict()", "                if (!ownsEditorCache()) throw ProfileEditConflict()"),
        ("                    val baseline = editBaseline ?: throw ProfileEditConflict()", "                    val baseline = editorSession.baseline ?: throw ProfileEditConflict()"),
        ("        ProfileEditorActionPolicy.ownsCache(editorProfileId, DataStore.editingId)", "        editorSession.ready && ProfileEditorActionPolicy.ownsCache(editorProfileId, DataStore.editingId)"),
        ("                if (editorProfileId == 0L || DataStore.editingId != editorProfileId)", "                if (editorProfileId == 0L || !ownsEditorCache())"),
        ("    override fun onOptionsItemSelected(item: MenuItem) = child.onOptionsItemSelected(item)", "    override fun onOptionsItemSelected(item: MenuItem): Boolean =\n        (supportFragmentManager.findFragmentById(R.id.settings) as? MyPreferenceFragmentCompat)\n            ?.onOptionsItemSelected(item) ?: false"),
        ("            preferenceManager.preferenceDataStore = DataStore.profileCacheStore\n            try {\n                activity = (requireActivity() as ProfileSettingsActivity<*>).apply {", "            val host = requireActivity() as ProfileSettingsActivity<*>\n            if (!host.ownsEditorCache()) return\n            preferenceManager.preferenceDataStore = DataStore.profileCacheStore\n            try {\n                activity = host.apply {"),
        ("            super.onViewCreated(view, savedInstanceState)\n\n            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)", "            super.onViewCreated(view, savedInstanceState)\n            if (activity?.ownsEditorCache() != true) return\n\n            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical editor session anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorSession.kt") != "package com.niefigger.hub.ui.profile\n\nimport com.niefigger.hub.database.ProfileEditorPersistence\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.fmt.v2ray.StandardV2RayBean\n\n/** In-memory editor session retained across configuration changes, never written to Bundle. */\ninternal class ProfileEditorSession(val profileId: Long) {\n    val saveGate = ProfileEditorSaveGate()\n    val chainState by lazy { ChainEditorState() }\n    val wireGuardFiles by lazy { WireGuardFileEditState() }\n    @Volatile var v2RayBean: StandardV2RayBean? = null\n    var jsonRequest: ProfileJsonEditRequest? = null\n    @Volatile var customConfigState: CustomConfigEditorState? = null\n    @Volatile var ready = false\n        private set\n    @Volatile var baseline: ProfileEditorPersistence.Baseline? = null\n        private set\n    private var resolved = false\n    private var row: ProxyEntity? = null\n\n    @Synchronized\n    fun resolve(read: (Long) -> ProxyEntity?): ProxyEntity? {\n        if (!resolved) {\n            val loaded = read(profileId)\n            baseline = loaded?.let { ProfileEditorPersistence.Baseline(it) }\n            row = loaded\n            resolved = true\n        }\n        return row\n    }\n\n    fun markReady() {\n        ready = true\n    }\n\n    fun canRestore(editorId: Long, cacheId: Long): Boolean =\n        ready && profileId == editorId && profileId == cacheId && !saveGate.isClaimed\n}\n":
        raise SystemExit("Profile editor session differs from reviewed implementation")
    return expected


def reconstruct_chain_editor_session(expected, sources):
    for old, new in (
        ("    private val editorProfileId by lazy", "    internal val editorProfileId by lazy"),
        ("    private lateinit var editorSession: ProfileEditorSession\n", "    private lateinit var editorSession: ProfileEditorSession\n    internal val chainEditorState get() = editorSession.chainState\n"),
        ("    private fun ownsEditorCache(): Boolean =", "    internal fun ownsEditorCache(): Boolean ="),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical chain editor session anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ChainEditorState.kt") != "package com.niefigger.hub.ui.profile\n\nimport androidx.compose.runtime.getValue\nimport androidx.compose.runtime.mutableStateListOf\nimport androidx.compose.runtime.mutableStateOf\nimport androidx.compose.runtime.setValue\nimport androidx.compose.runtime.snapshots.Snapshot\nimport com.niefigger.hub.database.ProxyEntity\nimport com.niefigger.hub.ui.compose.ChainEditorEntry\n\n/** Retained draft: occurrence keys distinguish repeated references to the same profile. */\ninternal class ChainEditorState {\n    private val entries = mutableStateListOf<ChainEditorEntry>()\n    val profiles: List<ChainEditorEntry> get() = entries\n    private var nextKey = 0L\n    var missingIds by mutableStateOf<List<Long>>(emptyList())\n        private set\n    var loaded by mutableStateOf(false)\n        private set\n\n    class Pick(val replacementKey: Long?)\n    private var pendingPick: Pick? = null\n\n    private fun newEntry(profile: ProxyEntity) = ChainEditorEntry(nextKey++, profile)\n\n    fun load(ids: List<Long>, found: Map<Long, ProxyEntity>) {\n        if (loaded) return\n        Snapshot.withMutableSnapshot {\n            entries.addAll(ids.mapNotNull { found[it]?.let(::newEntry) })\n            missingIds = ids.filter { it !in found }\n            loaded = true\n        }\n    }\n\n    fun beginPick(index: Int): Pick? {\n        if (!loaded || pendingPick != null || (index != -1 && index !in entries.indices)) return null\n        return Pick(entries.getOrNull(index)?.key).also { pendingPick = it }\n    }\n\n    fun currentPick(): Pick? = pendingPick\n\n    fun cancelPick(pick: Pick) {\n        if (pendingPick === pick) pendingPick = null\n    }\n\n    fun applyPick(pick: Pick, profile: ProxyEntity): Boolean {\n        if (pendingPick !== pick) return false\n        pendingPick = null\n        if (pick.replacementKey == null) entries.add(newEntry(profile))\n        else {\n            val index = entries.indexOfFirst { it.key == pick.replacementKey }\n            if (index < 0) return false\n            entries[index] = newEntry(profile)\n        }\n        return true\n    }\n\n    fun discardMissing(): Boolean {\n        if (missingIds.isEmpty()) return false\n        missingIds = emptyList()\n        return true\n    }\n\n    fun restore(index: Int, entry: ChainEditorEntry): Boolean {\n        if (!loaded || entries.any { it.key == entry.key }) return false\n        entries.add(index.coerceIn(0, entries.size), entry)\n        return true\n    }\n\n    fun move(from: Int, to: Int): Boolean {\n        if (from !in entries.indices || to !in entries.indices || from == to) return false\n        Snapshot.withMutableSnapshot { entries.add(to, entries.removeAt(from)) }\n        return true\n    }\n\n    fun remove(index: Int): Boolean {\n        if (index !in entries.indices) return false\n        entries.removeAt(index)\n        return true\n    }\n\n    fun idsForSave(): List<Long> {\n        require(loaded && missingIds.isEmpty() && entries.isNotEmpty()) { \"Chain is incomplete\" }\n        return entries.map { it.profile.id }\n    }\n}\n":
        raise SystemExit("Chain editor state differs from reviewed implementation")
    return expected


def reconstruct_v2ray_editor_session(expected):
    for old, new in (
        ("    internal val chainEditorState get() = editorSession.chainState\n", "    internal val chainEditorState get() = editorSession.chainState\n    internal var v2RayEditorBean: com.niefigger.hub.fmt.v2ray.StandardV2RayBean?\n        get() = editorSession.v2RayBean\n        set(value) { editorSession.v2RayBean = value }\n"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical V2Ray session anchor")
        expected = expected.replace(old, new, 1)
    return expected


def reconstruct_profile_json_request(expected, sources):
    for old, new in (
        ("    private suspend fun showEditConflict(e: ProfileEditConflict) {", "    private fun beginJsonEdit(kind: ProfileJsonEditRequest.Kind): ProfileJsonEditRequest? {\n        if (!ownsEditorCache() || editorSession.jsonRequest != null) return null\n        val bean = proxyEntity?.requireBean() ?: return null\n        val initial = when (kind) {\n            ProfileJsonEditRequest.Kind.CONFIG -> bean.customConfigJson\n            ProfileJsonEditRequest.Kind.OUTBOUND -> bean.customOutboundJson\n        }\n        return ProfileJsonEditRequest.open(kind, initial.orEmpty()).also { editorSession.jsonRequest = it }\n    }\n\n    private fun finishJsonEdit(kind: ProfileJsonEditRequest.Kind, token: String?, ok: Boolean) {\n        val request = editorSession.jsonRequest ?: return\n        if (request.kind != kind || (ok && request.token != token)) return\n        editorSession.jsonRequest = null\n        ProfileJsonEditRequest.release(request)\n        if (!ownsEditorCache()) return\n        val bean = proxyEntity?.requireBean() ?: return\n        if (request.applyResult(token, ok, bean)) DataStore.dirty = true\n    }\n\n    private suspend fun showEditConflict(e: ProfileEditConflict) {"),
        ("        var callbackCustom: ((String) -> Unit)? = null\n        var callbackCustomOutbound: ((String) -> Unit)? = null\n\n        val resultCallbackCustom = registerForActivityResult(\n            ActivityResultContracts.StartActivityForResult()\n        ) { (_, _) ->\n            if (activity?.ownsEditorCache() == true) callbackCustom?.let { it(DataStore.serverCustom) }\n        }\n\n        val resultCallbackCustomOutbound = registerForActivityResult(\n            ActivityResultContracts.StartActivityForResult()\n        ) { (_, _) ->\n            if (activity?.ownsEditorCache() == true) callbackCustomOutbound?.let { it(DataStore.serverCustomOutbound) }\n        }", "        val resultCallbackCustom = registerForActivityResult(\n            ActivityResultContracts.StartActivityForResult()\n        ) { (code, data) ->\n            activity?.finishJsonEdit(ProfileJsonEditRequest.Kind.CONFIG,\n                data?.getStringExtra(ProfileJsonEditRequest.EXTRA_TOKEN), code == android.app.Activity.RESULT_OK)\n        }\n\n        val resultCallbackCustomOutbound = registerForActivityResult(\n            ActivityResultContracts.StartActivityForResult()\n        ) { (code, data) ->\n            activity?.finishJsonEdit(ProfileJsonEditRequest.Kind.OUTBOUND,\n                data?.getStringExtra(ProfileJsonEditRequest.EXTRA_TOKEN), code == android.app.Activity.RESULT_OK)\n        }"),
        ("                activity?.proxyEntity?.apply {\n                    val bean = requireBean()\n                    DataStore.serverCustomOutbound = bean.customOutboundJson\n                    callbackCustomOutbound = { bean.customOutboundJson = it }\n                    resultCallbackCustomOutbound.launch(\n                        Intent(\n                            requireContext(),\n                            ConfigEditActivity::class.java\n                        ).apply {\n                            putExtra(\"key\", Key.SERVER_CUSTOM_OUTBOUND)\n                        })\n                }", "                val host = activity\n                host?.beginJsonEdit(ProfileJsonEditRequest.Kind.OUTBOUND)?.let { request ->\n                    try {\n                        resultCallbackCustomOutbound.launch(Intent(requireContext(), ConfigEditActivity::class.java).apply {\n                            putExtra(ProfileJsonEditRequest.EXTRA_TOKEN, request.token)\n                        })\n                    } catch (e: Exception) {\n                        host.finishJsonEdit(request.kind, request.token, false)\n                        throw e\n                    }\n                }"),
        ("                activity?.proxyEntity?.apply {\n                    val bean = requireBean()\n                    DataStore.serverCustom = bean.customConfigJson\n                    callbackCustom = { bean.customConfigJson = it }\n                    resultCallbackCustom.launch(\n                        Intent(\n                            requireContext(),\n                            ConfigEditActivity::class.java\n                        ).apply {\n                            putExtra(\"key\", Key.SERVER_CUSTOM)\n                        })\n                }", "                val host = activity\n                host?.beginJsonEdit(ProfileJsonEditRequest.Kind.CONFIG)?.let { request ->\n                    try {\n                        resultCallbackCustom.launch(Intent(requireContext(), ConfigEditActivity::class.java).apply {\n                            putExtra(ProfileJsonEditRequest.EXTRA_TOKEN, request.token)\n                        })\n                    } catch (e: Exception) {\n                        host.finishJsonEdit(request.kind, request.token, false)\n                        throw e\n                    }\n                }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical profile JSON request anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/ProfileJsonEditRequest.kt") != "package com.niefigger.hub.ui.profile\n\nimport com.niefigger.hub.fmt.AbstractBean\nimport java.lang.ref.WeakReference\nimport java.util.UUID\n\n/** One parent-owned request; neither JSON nor credentials are sent in an Intent or Bundle. */\ninternal class ProfileJsonEditRequest private constructor(\n    val kind: Kind, initial: String,\n) {\n    enum class Kind { CONFIG, OUTBOUND }\n\n    val token: String = UUID.randomUUID().toString()\n    var draft: String = initial\n        private set\n    var dirty: Boolean = false\n        private set\n    private var accepted: String? = null\n\n    fun update(value: String) {\n        if (draft != value) {\n            draft = value\n            dirty = true\n        }\n    }\n\n    fun accept(formatted: String) {\n        accepted = formatted\n    }\n\n    fun applyResult(token: String?, ok: Boolean, bean: AbstractBean): Boolean {\n        if (!ok || token != this.token) return false\n        val value = accepted ?: return false\n        accepted = null\n        when (kind) {\n            Kind.CONFIG -> bean.customConfigJson = value\n            Kind.OUTBOUND -> bean.customOutboundJson = value\n        }\n        return true\n    }\n\n    companion object {\n        const val EXTRA_TOKEN = \"profileJsonRequestToken\"\n        private val requests = mutableMapOf<String, WeakReference<ProfileJsonEditRequest>>()\n\n        @Synchronized\n        fun open(kind: Kind, initial: String): ProfileJsonEditRequest {\n            requests.entries.removeAll { it.value.get() == null }\n            return ProfileJsonEditRequest(kind, initial).also { requests[it.token] = WeakReference(it) }\n        }\n\n        @Synchronized\n        fun find(token: String): ProfileJsonEditRequest? = requests[token]?.get()\n\n        @Synchronized\n        fun release(request: ProfileJsonEditRequest) {\n            requests.remove(request.token)\n        }\n    }\n}\n":
        raise SystemExit("Profile JSON request differs from reviewed implementation")
    return expected


def reconstruct_custom_config_session(expected, sources):
    for old, new in (
        ("    internal val chainEditorState get() = editorSession.chainState\n", "    internal val chainEditorState get() = editorSession.chainState\n    internal var customConfigEditorState: CustomConfigEditorState?\n        get() = editorSession.customConfigState\n        set(value) { editorSession.customConfigState = value }\n"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical custom config session anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/CustomConfigEditorState.kt") != "package com.niefigger.hub.ui.profile\n\nimport androidx.compose.runtime.getValue\nimport androidx.compose.runtime.mutableStateOf\nimport androidx.compose.runtime.setValue\n\n/** Full-config draft and bounded JSON history, owned only by the in-memory editor session. */\ninternal class CustomConfigEditorState(name: String, outbound: Boolean, json: String) {\n    data class Draft(val name: String, val outbound: Boolean, val json: String)\n    private data class State(val draft: Draft, val undo: List<String>, val redo: List<String>)\n    private var state by mutableStateOf(State(Draft(name, outbound, json), emptyList(), emptyList()))\n\n    val draft: Draft get() = state.draft\n    val canUndo: Boolean get() = state.undo.isNotEmpty()\n    val canRedo: Boolean get() = state.redo.isNotEmpty()\n\n    fun rename(value: String): Boolean {\n        val current = state\n        if (current.draft.name == value) return false\n        state = current.copy(draft = current.draft.copy(name = value))\n        return true\n    }\n\n    fun setOutbound(value: Boolean): Boolean {\n        val current = state\n        if (current.draft.outbound == value) return false\n        state = current.copy(draft = current.draft.copy(outbound = value))\n        return true\n    }\n\n    fun updateJson(value: String): Boolean {\n        val current = state\n        if (current.draft.json == value) return false\n        state = State(current.draft.copy(json = value),\n            (current.undo + current.draft.json).takeLast(HISTORY_LIMIT), emptyList())\n        return true\n    }\n\n    fun undo(): Boolean {\n        val current = state\n        val previous = current.undo.lastOrNull() ?: return false\n        state = State(current.draft.copy(json = previous), current.undo.dropLast(1),\n            (current.redo + current.draft.json).takeLast(HISTORY_LIMIT))\n        return true\n    }\n\n    fun redo(): Boolean {\n        val current = state\n        val next = current.redo.lastOrNull() ?: return false\n        state = State(current.draft.copy(json = next),\n            (current.undo + current.draft.json).takeLast(HISTORY_LIMIT), current.redo.dropLast(1))\n        return true\n    }\n\n    private companion object {\n        const val HISTORY_LIMIT = 50\n    }\n}\n":
        raise SystemExit("Custom config editor state differs from reviewed implementation")
    return expected


def reconstruct_wireguard_file_session(expected, sources):
    for old, new in (
        ("    internal val chainEditorState get() = editorSession.chainState\n", "    internal val chainEditorState get() = editorSession.chainState\n    internal val wireGuardFileState get() = editorSession.wireGuardFiles\n"),
        ("    internal fun ownsEditorCache(): Boolean =", "    internal fun canEditDraft(): Boolean =\n        ownsEditorCache() && !saveGate.isClaimed && !isFinishing && !isDestroyed\n\n    internal fun ownsEditorCache(): Boolean ="),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical WireGuard session anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/WireGuardFileEditState.kt") != "package com.niefigger.hub.ui.profile\n\nimport com.niefigger.hub.fmt.wireguard.WireGuardBean\n\n/** One document request per retained editor. Private keys never enter saved instance state. */\ninternal class WireGuardFileEditState {\n    sealed interface Pending\n    class ImportPicker : Pending\n    class ImportPreview(val bean: WireGuardBean, val warnings: List<String>) : Pending\n    class Export(val fileName: String, val text: String) : Pending\n\n    var pending: Pending? = null\n        private set\n\n    fun beginImport(): ImportPicker? {\n        if (pending != null) return null\n        return ImportPicker().also { pending = it }\n    }\n\n    fun preview(picker: ImportPicker, bean: WireGuardBean, warnings: List<String>): ImportPreview? {\n        if (pending !== picker) return null\n        return ImportPreview(bean, warnings.toList()).also { pending = it }\n    }\n\n    fun beginExport(fileName: String, text: String): Export? {\n        if (pending != null) return null\n        return Export(fileName, text).also { pending = it }\n    }\n\n    fun consume(request: Pending): Boolean {\n        if (pending !== request) return false\n        pending = null\n        return true\n    }\n}\n":
        raise SystemExit("WireGuard file state differs from reviewed implementation")
    return expected


def verify_profile_editor_inventory(sources, workflow):
    ref = "923b68eaec66c6b85d4613c2b35cfefe542a633a"
    for relative in (
        "ui/profile/ConfigEditActivity.kt",
        "ui/profile/ChainSettingsActivity.kt",
        "ui/profile/StandardV2RaySettingsActivity.kt",
        "ui/profile/SocksSettingsActivity.kt",
        "ui/profile/WireGuardSettingsActivity.kt",
        "ui/profile/VMessSettingsActivity.kt",
        "proxy/config/ConfigSettingActivity.kt",
        "ui/compose/CustomConfigProfileScreen.kt",
        "ui/ThemedActivity.kt",
    ):
        path = SOURCE + relative
        expected = git("show", ref + ":" + path)
        if relative == "ui/profile/ConfigEditActivity.kt":
            for old, new in (
                ("    var useConfigStore = false\n", "    var useConfigStore = false\n    private var profileRequest: ProfileJsonEditRequest? = null\n"),
                ("        binding = LayoutEditConfigBinding.inflate(layoutInflater)", "        val requestToken = intent?.getStringExtra(ProfileJsonEditRequest.EXTRA_TOKEN)\n        if (requestToken != null) {\n            profileRequest = ProfileJsonEditRequest.find(requestToken)\n            if (profileRequest == null) {\n                android.widget.Toast.makeText(this, \"Editor session lost. Reopen the profile.\", android.widget.Toast.LENGTH_LONG).show()\n                finish()\n                return\n            }\n        }\n\n        binding = LayoutEditConfigBinding.inflate(layoutInflater)"),
                ("            if (useConfigStore) {\n                setTextContent(DataStore.configurationStore.getString(key) ?: \"\")\n            } else {\n                setTextContent(DataStore.profileCacheStore.getString(key) ?: \"\")\n            }\n            addTextChangedListener {\n                if (!dirty) {\n                    dirty = true\n                    DataStore.dirty = true\n                }\n            }", "            val request = profileRequest\n            if (request != null) {\n                isSaveEnabled = false\n                setTextContent(request.draft)\n                dirty = request.dirty\n            } else if (useConfigStore) {\n                setTextContent(DataStore.configurationStore.getString(key) ?: \"\")\n            } else {\n                setTextContent(DataStore.profileCacheStore.getString(key) ?: \"\")\n            }\n            addTextChangedListener {\n                if (request != null) {\n                    request.update(text.toString())\n                    dirty = request.dirty\n                } else if (!dirty) {\n                    dirty = true\n                    DataStore.dirty = true\n                }\n            }"),
                ("            if (useConfigStore) {\n                DataStore.configurationStore.putString(key, it)\n            } else {\n                DataStore.profileCacheStore.putString(key, it)\n            }\n            finish()", "            val request = profileRequest\n            if (request != null) {\n                request.accept(it)\n                setResult(android.app.Activity.RESULT_OK, android.content.Intent().apply {\n                    putExtra(ProfileJsonEditRequest.EXTRA_TOKEN, request.token)\n                })\n            } else if (useConfigStore) {\n                DataStore.configurationStore.putString(key, it)\n            } else {\n                DataStore.profileCacheStore.putString(key, it)\n            }\n            finish()"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical bound JSON editor anchor")
                expected = expected.replace(old, new, 1)
        if relative == "ui/profile/ChainSettingsActivity.kt":
            for old, new in (
                ("import androidx.compose.runtime.mutableStateListOf\nimport androidx.compose.runtime.getValue\nimport androidx.compose.runtime.setValue\n", ""),
                ("    private val profiles = mutableStateListOf<ChainEditorEntry>()\n    private var nextEntryKey = 0L\n    private fun newEntry(profile: ProxyEntity) = ChainEditorEntry(nextEntryKey++, profile)\n    private var missingIds by androidx.compose.runtime.mutableStateOf<List<Long>>(emptyList())\n    private var replacing = -1\n    private var loaded by androidx.compose.runtime.mutableStateOf(false)", "    private val draft get() = chainEditorState"),
                ("        require(loaded && missingIds.isEmpty() && profiles.isNotEmpty()) { \"Chain is incomplete\" }\n        proxies = profiles.map { it.profile.id }", "        proxies = draft.idsForSave()"),
                ("        if (result.resultCode == Activity.RESULT_OK) {\n            val id = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0) ?: 0\n            val index = replacing\n            runOnDefaultDispatcher {\n                val profile = ProfileManager.getProfile(id) ?: return@runOnDefaultDispatcher\n                val valid = allowed(profile, setOf(DataStore.editingId))\n                onMainDispatcher {\n                    if (!valid) MaterialAlertDialogBuilder(this@ChainSettingsActivity).setTitle(R.string.circular_reference).setMessage(R.string.circular_reference_sum).setPositiveButton(android.R.string.ok,null).show()\n                    else {\n                        if (index in profiles.indices) profiles[index] = newEntry(profile) else profiles.add(newEntry(profile))\n                        DataStore.dirty = true\n                    }\n                }\n            }\n        }", "        if (!ownsEditorCache()) return@registerForActivityResult\n        val state = draft\n        val pick = state.currentPick() ?: return@registerForActivityResult\n        if (result.resultCode != Activity.RESULT_OK) {\n            state.cancelPick(pick)\n            return@registerForActivityResult\n        }\n        val id = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0) ?: 0\n        runOnDefaultDispatcher {\n            val profile = ProfileManager.getProfile(id)\n            val valid = profile != null && allowed(profile, setOf(editorProfileId))\n            onMainDispatcher {\n                if (!ownsEditorCache()) {\n                    state.cancelPick(pick)\n                    return@onMainDispatcher\n                }\n                if (!valid || profile == null) {\n                    state.cancelPick(pick)\n                    if (profile != null && !isFinishing && !isDestroyed)\n                        MaterialAlertDialogBuilder(this@ChainSettingsActivity).setTitle(R.string.circular_reference).setMessage(R.string.circular_reference_sum).setPositiveButton(android.R.string.ok,null).show()\n                } else if (state.applyPick(pick, profile)) {\n                    DataStore.dirty = true\n                }\n            }\n        }"),
                ("                ChainProfileScreen(profiles,loaded,missingIds,actions,onDiscardMissing = { missingIds = emptyList(); DataStore.dirty = true },onRestore = { i, profile -> profiles.add(i.coerceIn(0,profiles.size),profile); DataStore.dirty = true },onSave = { runOnDefaultDispatcher { saveAndExit() } },onClose = { this@ChainSettingsActivity.onBackPressedDispatcher.onBackPressed() },onPick = { i ->\n                    replacing = i\n                    picker.launch(Intent(this@ChainSettingsActivity,ProfileSelectActivity::class.java).apply { if (i in profiles.indices) putExtra(ProfileSelectActivity.EXTRA_SELECTED,profiles[i].profile) })\n                },onMove = { from,to ->\n                    if (from in profiles.indices && to in profiles.indices && from != to) {\n                        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {\n                            profiles.add(to, profiles.removeAt(from))\n                        }\n                        DataStore.dirty = true\n                    }\n                },onRemove = { i -> if (i in profiles.indices) { profiles.removeAt(i); DataStore.dirty = true } })", "                ChainProfileScreen(draft.profiles, draft.loaded, draft.missingIds, actions,\n                    onDiscardMissing = { if (ownsEditorCache() && draft.discardMissing()) DataStore.dirty = true },\n                    onRestore = { i, entry -> if (ownsEditorCache() && draft.restore(i, entry)) DataStore.dirty = true },\n                    onSave = { runOnDefaultDispatcher { saveAndExit() } },\n                    onClose = { this@ChainSettingsActivity.onBackPressedDispatcher.onBackPressed() },\n                    onPick = { i ->\n                        if (ownsEditorCache()) {\n                            draft.beginPick(i)?.let { pick ->\n                                try {\n                                    picker.launch(Intent(this@ChainSettingsActivity, ProfileSelectActivity::class.java).apply {\n                                        draft.profiles.getOrNull(i)?.let { putExtra(ProfileSelectActivity.EXTRA_SELECTED, it.profile) }\n                                    })\n                                } catch (e: Exception) {\n                                    draft.cancelPick(pick)\n                                    throw e\n                                }\n                            }\n                        }\n                    },\n                    onMove = { from, to -> if (ownsEditorCache() && draft.move(from, to)) DataStore.dirty = true },\n                    onRemove = { i -> if (ownsEditorCache() && draft.remove(i)) DataStore.dirty = true },\n                )"),
                ("        runOnDefaultDispatcher {\n            val ids = DataStore.serverProtocol.split(\",\").mapNotNull { it.toLongOrNull() }\n            val found = ProfileManager.getProfiles(ids).associateBy { it.id }\n            onMainDispatcher {\n                profiles.clear()\n                profiles.addAll(ids.mapNotNull { found[it]?.let(::newEntry) })\n                missingIds = ids.filter { it !in found }\n                loaded = true\n            }\n        }", "        val state = draft\n        if (!state.loaded) {\n            val ids = DataStore.serverProtocol.split(\",\").mapNotNull { it.toLongOrNull() }\n            runOnDefaultDispatcher {\n                val found = ProfileManager.getProfiles(ids).associateBy { it.id }\n                onMainDispatcher {\n                    if (ownsEditorCache()) state.load(ids, found)\n                }\n            }\n        }"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical chain editor draft anchor")
                expected = expected.replace(old, new, 1)
        if relative == "ui/profile/StandardV2RaySettingsActivity.kt":
            for old, new in (
                ("    var tmpBean: StandardV2RayBean? = null", "    var tmpBean: StandardV2RayBean?\n        get() = v2RayEditorBean\n        set(value) { v2RayEditorBean = value }"),
                ("        tmpBean = this // copy bean", "        tmpBean = this // retain protocol identity with the editor session; do not reload cache on recreation"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical V2Ray editor bean anchor")
                expected = expected.replace(old, new, 1)
        if relative == "proxy/config/ConfigSettingActivity.kt":
            for old, new in (
                ("import androidx.preference.PreferenceDataStore\n", ""),
                ("import com.niefigger.hub.Key\n", ""),
                ("import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener\n", ""),
                ("    ProfileSettingsActivity<ConfigBean>(),\n    OnPreferenceDataStoreChangeListener {", "    ProfileSettingsActivity<ConfigBean>() {"),
                ("    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        if (key != Key.PROFILE_DIRTY) {\n            DataStore.dirty = true\n        }\n    }\n\n", ""),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing custom config dirty listener anchor")
                expected = expected.replace(old, new, 1)
        if relative == "proxy/config/ConfigSettingActivity.kt":
            for old, new in (
                ("import com.niefigger.hub.ui.EditConfigPreference\n", "import com.niefigger.hub.ui.profile.CustomConfigEditorState\n"),
                ("        DataStore.serverConfig = config\n", "        DataStore.serverConfig = config\n        customConfigEditorState = CustomConfigEditorState(name.orEmpty(), type == 1, config.orEmpty())\n"),
                ("        // CustomBean from input\n        type = if (DataStore.profileCacheStore.getBoolean(isOutboundOnlyKey, false)) 1 else 0\n        name = DataStore.profileName\n        config = DataStore.serverConfig", "        // Use one coherent retained draft instead of mixing independent cache reads.\n        val draft = checkNotNull(customConfigEditorState).draft\n        type = if (draft.outbound) 1 else 0\n        name = draft.name\n        config = draft.json"),
                ("        val legacyList = listView\n", "        val state = checkNotNull(customConfigEditorState)\n        val legacyList = listView\n"),
                ("                com.niefigger.hub.ui.compose.CustomConfigProfileScreen(\n", "                com.niefigger.hub.ui.compose.CustomConfigProfileScreen(\n                    state = state,\n                    onEdit = { edit ->\n                        if (ownsEditorCache()) {\n                            val previous = state.draft\n                            if (state.edit()) {\n                                val next = state.draft\n                                if (previous.name != next.name) DataStore.profileName = next.name\n                                if (previous.outbound != next.outbound)\n                                    DataStore.profileCacheStore.putBoolean(isOutboundOnlyKey, next.outbound)\n                                if (previous.json != next.json) DataStore.serverConfig = next.json\n                                DataStore.dirty = true\n                            }\n                        }\n                    },\n"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical custom config draft anchor")
                expected = expected.replace(old, new, 1)
        if relative == "ui/compose/CustomConfigProfileScreen.kt":
            for old, new in (
                ("import androidx.compose.foundation.text.selection.SelectionContainer\n", ""),
                ("import androidx.compose.runtime.saveable.rememberSaveable\n", ""),
                ("import com.niefigger.hub.database.DataStore\n", "import com.niefigger.hub.ui.profile.CustomConfigEditorState\n"),
                ("fun CustomConfigProfileScreen(onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {\n    var name by rememberSaveable { mutableStateOf(DataStore.profileName) }\n    var outbound by rememberSaveable { mutableStateOf(DataStore.profileCacheStore.getBoolean(\"isOutboundOnly\",false)) }\n    var json by rememberSaveable { mutableStateOf(DataStore.serverConfig) }", "internal fun CustomConfigProfileScreen(\n    state: CustomConfigEditorState,\n    onEdit: (CustomConfigEditorState.() -> Boolean) -> Unit,\n    onSave: () -> Unit,\n    onClose: () -> Unit,\n    menuItems: List<Pair<String, () -> Unit>>,\n) {\n    val (name, outbound, json) = state.draft"),
                ("    val undo = remember { mutableStateListOf<String>() }\n    val redo = remember { mutableStateListOf<String>() }\n    fun update(value: String, record: Boolean = true) {\n        if (value == json) return\n        if (record) { undo.add(json); if (undo.size > 50) undo.removeAt(0); redo.clear() }\n        json = value\n        DataStore.serverConfig = value\n    }\n", ""),
                ("SimpleField(\"Profile name\",name) { name = it; DataStore.profileName = it }", "SimpleField(\"Profile name\",name) { value -> onEdit { rename(value) } }"),
                ("{ outbound = false; DataStore.profileCacheStore.putBoolean(\"isOutboundOnly\",false) }", "{ onEdit { setOutbound(false) } }"),
                ("{ outbound = true; DataStore.profileCacheStore.putBoolean(\"isOutboundOnly\",true) }", "{ onEdit { setOutbound(true) } }"),
                ("{ if (undo.isNotEmpty()) { redo.add(json); update(undo.removeAt(undo.lastIndex),false) } },enabled = undo.isNotEmpty()", "{ onEdit { undo() } },enabled = state.canUndo"),
                ("{ if (redo.isNotEmpty()) { undo.add(json); update(redo.removeAt(redo.lastIndex),false) } },enabled = redo.isNotEmpty()", "{ onEdit { redo() } },enabled = state.canRedo"),
                ("{ parsed.getOrNull()?.let { update(it.toString(2)) } }", "{ parsed.getOrNull()?.let { value -> onEdit { updateJson(value.toString(2)) } } }"),
                ("onValueChange = { update(it) }", "onValueChange = { value -> onEdit { updateJson(value) } }"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical custom config Compose anchor")
                expected = expected.replace(old, new, 1)
        if relative == "ui/profile/WireGuardSettingsActivity.kt":
            for old, new in (
                (".setPositiveButton(\"Import\") { _, _ -> importConf.launch(arrayOf(\"*/*\")) }", ".setPositiveButton(\"Import\") { _, _ -> launchImport() }"),
                (".setPositiveButton(\"Export\") { _, _ -> exportConf.launch(if (DataStore.profileCacheStore.getBoolean(\"awgEnabled\",false)) \"amneziawg.conf\" else \"wireguard.conf\") }", ".setPositiveButton(\"Export\") { _, _ -> launchExport() }"),
                ("    private val importConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->\n        if (uri != null) {\n            try {\n                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error(\"Cannot read file\")\n                val result = com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(text)\n                val bean = result.bean\n                val current = createEntity().apply { initializeDefaultValues(); pbm.fromCacheAll(this) }\n                if (bean.name.isBlank()) bean.name = current.name\n                val protocol = if (bean.isAmnezia) \"AmneziaWG\" else \"WireGuard\"\n                com.google.android.material.dialog.MaterialAlertDialogBuilder(this)\n                    .setTitle(\"Detected protocol: \" + protocol)\n                    .setMessage((listOf(\"Replace current connection settings?\") + result.warnings).joinToString(\"\\n\\n\"))\n                    .setPositiveButton(\"Import\") { _, _ ->\n                        pbm.writeToCacheAll(bean)\n                        DataStore.profileCacheStore.putBoolean(\"awgEnabled\", bean.isAmnezia)\n                        supportFragmentManager.beginTransaction().replace(R.id.settings, ProfileSettingsActivity.MyPreferenceFragmentCompat()).commitNow()\n                        DataStore.dirty = true\n                    }\n                    .setNegativeButton(android.R.string.cancel,null).show()\n            } catch (e: Exception) {\n                android.widget.Toast.makeText(this, \"WireGuard import failed: \" + e.message, android.widget.Toast.LENGTH_LONG).show()\n            }\n        }\n    }\n    private val exportConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument(\"text/plain\")) { uri ->\n        if (uri != null) {\n            try {\n                val bean = createEntity().apply { initializeDefaultValues(); pbm.fromCacheAll(this) }\n                if (!DataStore.profileCacheStore.getBoolean(\"awgEnabled\", false)) bean.clearAmnezia()\n                val text = com.niefigger.hub.fmt.wireguard.WireGuardConf.export(bean)\n                contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(text) } ?: error(\"Cannot write file\")\n            } catch (e: Exception) {\n                android.widget.Toast.makeText(this, \"WireGuard export failed: \" + e.message, android.widget.Toast.LENGTH_LONG).show()\n            }\n        }\n    }", "    private var importDialog: androidx.appcompat.app.AlertDialog? = null\n\n    private fun launchImport() {\n        if (!canEditDraft()) return\n        val request = wireGuardFileState.beginImport() ?: return\n        try {\n            importConf.launch(arrayOf(\"*/*\"))\n        } catch (e: Exception) {\n            wireGuardFileState.consume(request)\n            fileError(\"import\", e)\n        }\n    }\n\n    private fun launchExport() {\n        if (!canEditDraft() || wireGuardFileState.pending != null) return\n        try {\n            val bean = createEntity().apply { initializeDefaultValues(); pbm.fromCacheAll(this) }\n            val awg = DataStore.profileCacheStore.getBoolean(\"awgEnabled\", false)\n            if (!awg) bean.clearAmnezia()\n            val text = com.niefigger.hub.fmt.wireguard.WireGuardConf.export(bean)\n            val request = wireGuardFileState.beginExport(if (awg) \"amneziawg.conf\" else \"wireguard.conf\", text) ?: return\n            try {\n                exportConf.launch(request.fileName)\n            } catch (e: Exception) {\n                wireGuardFileState.consume(request)\n                throw e\n            }\n        } catch (e: Exception) {\n            fileError(\"export\", e)\n        }\n    }\n\n    private fun fileError(operation: String, e: Exception) {\n        android.widget.Toast.makeText(this, \"WireGuard \" + operation + \" failed: \" + e.message, android.widget.Toast.LENGTH_LONG).show()\n    }\n\n    private fun showPendingImport() {\n        if (!canEditDraft() || importDialog?.isShowing == true || supportFragmentManager.isStateSaved) return\n        val request = wireGuardFileState.pending as? WireGuardFileEditState.ImportPreview ?: return\n        val bean = request.bean\n        val protocol = if (bean.isAmnezia) \"AmneziaWG\" else \"WireGuard\"\n        importDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)\n            .setTitle(\"Detected protocol: \" + protocol)\n            .setMessage((listOf(\"Replace current connection settings?\") + request.warnings).joinToString(\"\\n\\n\"))\n            .setPositiveButton(\"Import\") { _, _ ->\n                if (canEditDraft() && wireGuardFileState.consume(request)) {\n                    try {\n                        pbm.writeToCacheAll(bean)\n                        DataStore.profileCacheStore.putBoolean(\"awgEnabled\", bean.isAmnezia)\n                        supportFragmentManager.beginTransaction().replace(R.id.settings, ProfileSettingsActivity.MyPreferenceFragmentCompat()).commitNow()\n                        DataStore.dirty = true\n                    } catch (e: Exception) {\n                        fileError(\"import\", e)\n                    }\n                }\n            }\n            .setNegativeButton(android.R.string.cancel) { _, _ -> wireGuardFileState.consume(request) }\n            .setOnCancelListener { wireGuardFileState.consume(request) }\n            .show()\n    }\n\n    override fun onPostResume() {\n        super.onPostResume()\n        showPendingImport()\n    }\n\n    override fun onDestroy() {\n        importDialog?.dismiss()\n        importDialog = null\n        super.onDestroy()\n    }\n\n    private val importConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->\n        val request = wireGuardFileState.pending as? WireGuardFileEditState.ImportPicker ?: return@registerForActivityResult\n        if (uri == null || !canEditDraft()) {\n            wireGuardFileState.consume(request)\n            return@registerForActivityResult\n        }\n        try {\n            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error(\"Cannot read file\")\n            val result = com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(text)\n            val bean = result.bean\n            val current = createEntity().apply { initializeDefaultValues(); pbm.fromCacheAll(this) }\n            if (bean.name.isBlank()) bean.name = current.name\n            wireGuardFileState.preview(request, bean, result.warnings)\n            showPendingImport()\n        } catch (e: Exception) {\n            wireGuardFileState.consume(request)\n            fileError(\"import\", e)\n        }\n    }\n    private val exportConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument(\"text/plain\")) { uri ->\n        val request = wireGuardFileState.pending as? WireGuardFileEditState.Export ?: return@registerForActivityResult\n        if (!wireGuardFileState.consume(request) || uri == null || !canEditDraft()) return@registerForActivityResult\n        try {\n            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(request.text) } ?: error(\"Cannot write file\")\n        } catch (e: Exception) {\n            fileError(\"export\", e)\n        }\n    }"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical WireGuard file editor anchor")
                expected = expected.replace(old, new, 1)
        if relative == "ui/profile/WireGuardSettingsActivity.kt":
            for old, new in (
                ("                com.niefigger.hub.ui.compose.WireGuardProfileScreen(\n", "                com.niefigger.hub.ui.compose.WireGuardProfileScreen(\n                    bindings = editorBindings,\n"),
                ("    private var importDialog: androidx.appcompat.app.AlertDialog? = null\n", "    private val editorBindings = WireGuardEditorBindings(\n        ownsCache = ::ownsEditorCache,\n        canEdit = ::canEditDraft,\n        readText = { DataStore.profileCacheStore.getString(it, \"\") ?: \"\" },\n        readFlag = { DataStore.profileCacheStore.getBoolean(it, false) },\n        writeText = { key, value -> DataStore.profileCacheStore.putString(key, value) },\n        writeFlag = { key, value -> DataStore.profileCacheStore.putBoolean(key, value) },\n    )\n\n    private var importDialog: androidx.appcompat.app.AlertDialog? = null\n"),
            ):
                if expected.count(old) != 1:
                    raise SystemExit("Missing historical WireGuard binding anchor")
                expected = expected.replace(old, new, 1)
        expected = apply_coroutine_editor_imports(expected, relative)
        expected = apply_coroutine_ui_imports(expected, relative)
        expected = apply_logging_ui_d1(expected, relative)
        expected = apply_logging_wildcard_d4(expected, relative)
        expected = apply_logging_final_d5(expected, relative)
        expected = apply_network_explicit_d2(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_format_json_caller(expected, relative)
        expected = apply_format_profile_caller(expected, relative)
        expected = apply_utils_caller(expected, path)
        if relative == "ui/compose/CustomConfigProfileScreen.kt":
            for commit in ("7f6367770c19e2e21416d1a60c1e780cbea8a374", "1e9f7cb57526c1ed6895f6a4a67edf307438b764"):
                expected = replay_reviewed_commit(expected, path, commit)
        else:
            expected = apply_reviewed_ui_changes(expected, relative)
        if not source_matches(sources.get(path), expected, path):
            raise SystemExit("Profile editor source changed without review: " + path)
        if "- " + path not in workflow:
            raise SystemExit("Missing profile editor regression trigger: " + path)


def verify_wireguard_compose_bindings(sources, workflow):
    path = "app/src/main/java/com/niefigger/hub/ui/compose/WireGuardProfileScreen.kt"
    expected = git("show", "8ad39d45be64d9d018910d14a91796e8e50ee466:" + path)
    for old, new in (
        ("import com.niefigger.hub.database.DataStore\n", "import com.niefigger.hub.ui.profile.WireGuardEditorBindings\n"),
        ("fun WireGuardProfileScreen(onImport: () -> Unit, onExport: () -> Unit, onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>> = emptyList()) {\n    val store = DataStore.profileCacheStore\n    var revision by remember { mutableStateOf(0) }\n    fun read(key: String): String { revision; return store.getString(key, \"\") ?: \"\" }\n    fun write(key: String, value: String) { store.putString(key,value); revision++ }\n    fun checked(key: String): Boolean { revision; return store.getBoolean(key,false) }\n    fun toggle(key: String, value: Boolean) { store.putBoolean(key,value); revision++ }", "internal fun WireGuardProfileScreen(\n    bindings: WireGuardEditorBindings,\n    onImport: () -> Unit, onExport: () -> Unit, onSave: () -> Unit, onClose: () -> Unit,\n    menuItems: List<Pair<String, () -> Unit>> = emptyList(),\n) {\n    fun read(key: String): String = bindings.read(key)\n    fun write(key: String, value: String) = bindings.write(key, value)\n    fun checked(key: String): Boolean = bindings.checked(key)\n    fun toggle(key: String, value: Boolean) = bindings.toggle(key, value)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical WireGuard Compose binding anchor")
        expected = expected.replace(old, new, 1)
    for commit in ("7f6367770c19e2e21416d1a60c1e780cbea8a374", "1e9f7cb57526c1ed6895f6a4a67edf307438b764"):
        expected = replay_reviewed_commit(expected, path, commit)
    if not source_matches(sources.get(path), expected, path) or "- " + path not in workflow:
        raise SystemExit("WireGuard Compose binding source or trigger differs")
    if sources.get("app/src/main/java/com/niefigger/hub/ui/profile/WireGuardEditorBindings.kt") != "package com.niefigger.hub.ui.profile\n\n/** Screen access to the owning editor's observable preference cache. */\ninternal class WireGuardEditorBindings(\n    private val ownsCache: () -> Boolean,\n    private val canEdit: () -> Boolean,\n    private val readText: (String) -> String,\n    private val readFlag: (String) -> Boolean,\n    private val writeText: (String, String) -> Unit,\n    private val writeFlag: (String, Boolean) -> Unit,\n) {\n    fun read(key: String): String = if (ownsCache()) readText(key) else \"\"\n    fun checked(key: String): Boolean = ownsCache() && readFlag(key)\n\n    fun write(key: String, value: String) {\n        if (ownsCache() && canEdit()) writeText(key, value)\n    }\n\n    fun toggle(key: String, value: Boolean) {\n        if (ownsCache() && canEdit()) writeFlag(key, value)\n    }\n}\n":
        raise SystemExit("WireGuard editor bindings differ from reviewed implementation")


def reconstruct_assets_admission(expected, sources):
    for old, new in (
        ("    lateinit var undoManager: UndoSnackbarManager<File>\n", "    lateinit var undoManager: UndoSnackbarManager<File>\n    private val operations = AssetOperationAdmission()\n"),
        ("IconButton(onClick = { startFilesForResult(importFile, \"*/*\") })", "IconButton(onClick = { if (!operations.busy) startFilesForResult(importFile, \"*/*\") })"),
        ("                super.getSwipeDirs(recyclerView, viewHolder)", "                if (operations.busy) 0 else super.getSwipeDirs(recyclerView, viewHolder)"),
        ("                val file = adapter.assets[index]\n                MaterialAlertDialogBuilder(this@AssetsActivity)", "                val file = adapter.assets[index]\n                fun restoreRow() {\n                    val current = adapter.assets.indexOf(file)\n                    if (current >= 0) adapter.notifyItemChanged(current)\n                }\n                if (operations.busy) {\n                    restoreRow()\n                    return\n                }\n                MaterialAlertDialogBuilder(this@AssetsActivity)"),
        ("                        lifecycleScope.launch {\n                            try {\n                                withContext(Dispatchers.IO) {\n                                    com.niefigger.hub.database.BackupAssets.delete(file.name)\n                                }\n                                snackbar(\"SRS deleted. Reconnect an active VPN/ROOT session to apply changes.\").show()\n                            } catch (e: Exception) {\n                                alert(e.readableMessage).tryToShow()\n                            } finally {\n                                adapter.reloadAssets()\n                            }\n                        }\n                    }\n                    .setNegativeButton(android.R.string.cancel) { _, _ -> adapter.notifyItemChanged(index) }\n                    .setOnCancelListener { adapter.notifyItemChanged(index) }", "                        if (!runSourceOperation {\n                                BackupAssets.delete(file.name)\n                                \"SRS deleted. Reconnect an active VPN/ROOT session to apply changes.\"\n                            }) restoreRow()\n                    }\n                    .setNegativeButton(android.R.string.cancel) { _, _ -> restoreRow() }\n                    .setOnCancelListener { restoreRow() }"),
        ("        if (uri != null) {\n            val name = contentResolver.query", "        if (uri != null) {\n            if (operations.busy || isFinishing || isDestroyed) {\n                if (!isFinishing && !isDestroyed) snackbar(\"Another SRS operation is running. Try importing again.\").show()\n                return@registerForActivityResult\n            }\n            val name = contentResolver.query"),
        ("            lifecycleScope.launch {\n                runCatching {\n                    withContext(Dispatchers.IO) {\n                        val target = File(NieFiggerHub.application.externalAssets, name)\n                        val admission = BackupAssets.admission(name)\n                        val temp = File.createTempFile(\"import-\", \".tmp\", target.parentFile)\n                        try {\n                            val operation = currentCoroutineContext()\n                            runInterruptible {\n                                val input = contentResolver.openInputStream(uri) ?: error(\"Cannot open selected file\")\n                                input.use { stream ->\n                                    temp.outputStream().use { output ->\n                                        SrsTransfer.copy(stream, output, checkActive = { operation.ensureActive() })\n                                    }\n                                }\n                                SrsCoreValidation.requireValid(temp)\n                            }\n                            com.niefigger.hub.database.BackupAssets.withLock {\n                                operation.ensureActive()\n                                com.niefigger.hub.database.BackupAssets.install(temp, target.name, null, \"Custom\", admission.ticket)\n                            }\n                        } finally { temp.delete() }\n                    }\n                    adapter.reloadAssets()\n                    snackbar(\"SRS import completed. Reconnect an active VPN/ROOT session if changed.\").show()\n                }.onFailure {\n                    if (it is CancellationException) throw it\n                    if (!isFinishing && !isDestroyed) alert(it.readableMessage).tryToShow()\n                }\n            }", "            runSourceOperation {\n                val target = File(NieFiggerHub.application.externalAssets, name)\n                val admission = BackupAssets.admission(name)\n                val temp = File.createTempFile(\"import-\", \".tmp\", target.parentFile)\n                try {\n                    val operation = currentCoroutineContext()\n                    runInterruptible {\n                        val input = contentResolver.openInputStream(uri) ?: error(\"Cannot open selected file\")\n                        input.use { stream ->\n                            temp.outputStream().use { output ->\n                                SrsTransfer.copy(stream, output, checkActive = { operation.ensureActive() })\n                            }\n                        }\n                        SrsCoreValidation.requireValid(temp)\n                    }\n                    BackupAssets.withLock {\n                        operation.ensureActive()\n                        BackupAssets.install(temp, target.name, null, \"Custom\", admission.ticket)\n                    }\n                } finally { temp.delete() }\n                \"SRS import completed. Reconnect an active VPN/ROOT session if changed.\"\n            }"),
        ("R.id.action_import_file -> startFilesForResult(importFile, \"*/*\")", "R.id.action_import_file -> if (!operations.busy) startFilesForResult(importFile, \"*/*\")"),
        ("                if (!loading) DataStore.rulesProvider = ids[index]", "                if (!operations.busy) DataStore.rulesProvider = ids[index]"),
        ("                if (loading) return@setPositiveButton", "                if (operations.busy) return@setPositiveButton"),
        ("        if (loading || file in updating) return", "        if (operations.busy) return"),
        ("                file in updating, info?.canUpdate == true,", "                operations.isUpdating(file.name), info?.canUpdate == true,"),
        ("                if (loading || position < 0 || !updating.add(file)) return@installAssetTile\n                adapter.notifyItemChanged(position)", "                if (position !in adapter.assets.indices || adapter.assets[position] != file ||\n                    isFinishing || isDestroyed) return@installAssetTile\n                val ticket = operations.beginFile(file.name) ?: return@installAssetTile\n                adapter.notifyItemChanged(position)"),
        ("                        updating.remove(file)", "                        operations.finish(ticket)"),
        ("    private val updating = mutableSetOf<File>()\n\n", ""),
        ("    private var loading = false\n\n", "    private fun beginGlobalOperation(): AssetOperationAdmission.Ticket? {\n        if (isFinishing || isDestroyed) return null\n        val ticket = operations.beginExclusive() ?: return null\n        assetLoading.value = true\n        layout.refreshLayout.isRefreshing = true\n        return ticket\n    }\n\n    private fun endGlobalOperation(ticket: AssetOperationAdmission.Ticket) {\n        if (!operations.finish(ticket)) return\n        assetLoading.value = false\n        layout.refreshLayout.isRefreshing = false\n    }\n\n"),
        ("    private fun runSourceOperation(work: suspend () -> String) {\n        if (loading) return\n        loading = true\n        assetLoading.value = true\n        layout.refreshLayout.isRefreshing = true\n        lifecycleScope.launch {", "    private fun runSourceOperation(work: suspend () -> String): Boolean {\n        val ticket = beginGlobalOperation() ?: return false\n        lifecycleScope.launch {"),
        ("                    loading = false\n                    assetLoading.value = false\n                    layout.refreshLayout.isRefreshing = false\n                }\n            }\n        }\n    }\n\n    private fun chooseFileSource", "                    endGlobalOperation(ticket)\n                }\n            }\n        }\n        return true\n    }\n\n    private fun chooseFileSource"),
        ("    private fun updateAllInstalledSrs() {\n        if (loading) return\n        loading = true\n        assetLoading.value = true\n        layout.refreshLayout.isRefreshing = true\n        lifecycleScope.launch {", "    private fun updateAllInstalledSrs() {\n        val ticket = beginGlobalOperation() ?: return\n        lifecycleScope.launch {"),
        ("                    loading = false\n                    assetLoading.value = false\n                    layout.refreshLayout.isRefreshing = false\n                }\n            }\n        }\n    }\n    private fun reconnectHint", "                    endGlobalOperation(ticket)\n                }\n            }\n        }\n    }\n    private fun reconnectHint"),
        ("    private fun loadInstalledSets() {\n        if (loading) return\n        loading = true\n        assetLoading.value = true\n        layout.refreshLayout.isRefreshing = true\n        lifecycleScope.launch {", "    private fun loadInstalledSets() {\n        val ticket = beginGlobalOperation() ?: run {\n            if (!operations.exclusiveActive) layout.refreshLayout.isRefreshing = false\n            return\n        }\n        lifecycleScope.launch {"),
        ("                loading = false\n                assetLoading.value = false\n                layout.refreshLayout.isRefreshing = false\n            }\n        }\n    }\n\n    inner class AssetAdapter", "                endGlobalOperation(ticket)\n            }\n        }\n    }\n\n    inner class AssetAdapter"),
        ("        loading = true\n        assetLoading.value = true\n        layout.refreshLayout.isRefreshing = true\n        lifecycleScope.launch {", "        val ticket = beginGlobalOperation() ?: return\n        lifecycleScope.launch {"),
        ("                loading = false\n                assetLoading.value = false\n                layout.refreshLayout.isRefreshing = false\n            }\n        }\n    }\n\n    private fun runSourceOperation", "                endGlobalOperation(ticket)\n            }\n        }\n    }\n\n    private fun runSourceOperation"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical Assets operation anchor")
        expected = expected.replace(old, new, 1)
    if len(re.findall(r"\bloading\b", expected)) != 9:
        raise SystemExit("Assets loading reference inventory changed")
    expected = re.sub(r"\bloading\b", "operations.busy", expected)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/assets/AssetOperationAdmission.kt") != "package com.niefigger.hub.ui.assets\n\n/** Main-thread screen admission only; BackupAssets still owns storage locks and revision tickets. */\ninternal class AssetOperationAdmission {\n    class Ticket internal constructor(internal val fileName: String?)\n    private var exclusive: Ticket? = null\n    private val files = mutableMapOf<String, Ticket>()\n\n    val busy: Boolean get() = exclusive != null || files.isNotEmpty()\n    val exclusiveActive: Boolean get() = exclusive != null\n\n    fun isUpdating(name: String): Boolean = name in files\n\n    fun beginExclusive(): Ticket? {\n        if (busy) return null\n        return Ticket(null).also { exclusive = it }\n    }\n\n    fun beginFile(name: String): Ticket? {\n        if (exclusive != null || name in files) return null\n        return Ticket(name).also { files[name] = it }\n    }\n\n    fun finish(ticket: Ticket): Boolean {\n        val name = ticket.fileName\n        if (name == null) {\n            if (exclusive !== ticket) return false\n            exclusive = null\n        } else {\n            if (files[name] !== ticket) return false\n            files.remove(name)\n        }\n        return true\n    }\n}\n":
        raise SystemExit("Assets operation admission differs from reviewed implementation")
    return expected


def reconstruct_assets_publication(expected, sources):
    for old, new in (
        ("import com.niefigger.hub.widget.UndoSnackbarManager\n", ""),
        ("    lateinit var undoManager: UndoSnackbarManager<File>\n", ""),
        ("        undoManager = UndoSnackbarManager(this, adapter)\n", ""),
        ("                val file = adapter.assets[index]\n                fun restoreRow() {\n                    val current = adapter.assets.indexOf(file)\n                    if (current >= 0) adapter.notifyItemChanged(current)\n                }\n                if (operations.busy) {\n                    restoreRow()\n                    return\n                }\n                MaterialAlertDialogBuilder(this@AssetsActivity)\n                    .setTitle(\"Delete SRS database?\")\n                    .setMessage(\"Delete ${file.name}? Rules referencing it may stop working.\")\n                    .setPositiveButton(android.R.string.ok) { _, _ ->\n                        if (!runSourceOperation {\n                                BackupAssets.delete(file.name)\n                                \"SRS deleted. Reconnect an active VPN/ROOT session to apply changes.\"\n                            }) restoreRow()\n                    }\n                    .setNegativeButton(android.R.string.cancel) { _, _ -> restoreRow() }\n                    .setOnCancelListener { restoreRow() }\n                    .show()", "                val file = adapter.assets[index]\n                adapter.notifyItemChanged(index)\n                if (operations.busy) return\n                confirmDelete(file)"),
        ("    override fun snackbarInternal(text: CharSequence): Snackbar =", "    private fun confirmDelete(file: File) {\n        val ticket = beginGlobalOperation() ?: return\n        lifecycleScope.launch {\n            val admission = try {\n                withContext(Dispatchers.IO) {\n                    BackupAssets.admission(file.name).also {\n                        check(it.exists) { \"SRS no longer installed: ${file.name}\" }\n                    }\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()\n                return@launch\n            } finally {\n                endGlobalOperation(ticket)\n            }\n            if (isFinishing || isDestroyed || operations.busy) return@launch\n            MaterialAlertDialogBuilder(this@AssetsActivity)\n                .setTitle(\"Delete SRS database?\")\n                .setMessage(\"Delete ${file.name}? Rules referencing it may stop working.\")\n                .setPositiveButton(android.R.string.ok) { _, _ ->\n                    runSourceOperation {\n                        val operation = currentCoroutineContext()\n                        BackupAssets.withLock {\n                            operation.ensureActive()\n                            BackupAssets.requireCurrent(admission.ticket)\n                            BackupAssets.delete(file.name)\n                        }\n                        \"SRS deleted. Reconnect an active VPN/ROOT session to apply changes.\"\n                    }\n                }\n                .setNegativeButton(android.R.string.cancel, null)\n                .show()\n        }\n    }\n\n    override fun snackbarInternal(text: CharSequence): Snackbar ="),
        ("    inner class AssetAdapter : RecyclerView.Adapter<AssetHolder>(), UndoSnackbarManager.Interface<File> {", "    inner class AssetAdapter : RecyclerView.Adapter<AssetHolder>() {"),
        ("        private var reloadId = 0L", "        private val publication = AssetListPublication()\n        fun close() = publication.close()"),
        ("            val id = ++reloadId", "            val id = publication.begin()"),
        ("            if (id != reloadId) return", "            if (isFinishing || isDestroyed || !publication.canPublish(id)) return"),
        ("        fun remove(index: Int) { assets.removeAt(index); notifyItemRemoved(index) }\n        override fun undo(actions: List<Pair<Int, File>>) {\n            actions.forEach { (index, file) -> assets.add(index, file); notifyItemInserted(index) }\n        }\n        override fun commit(actions: List<Pair<Int, File>>) {\n            runOnDefaultDispatcher {\n                com.niefigger.hub.database.BackupAssets.withLock {\n                    actions.forEach { (_, file) ->\n                        com.niefigger.hub.database.BackupAssets.delete(file.name)\n                    }\n                }\n            }\n        }\n", ""),
        ("    override fun onSupportNavigateUp(): Boolean { finish(); return true }", "    override fun onDestroy() {\n        if (::adapter.isInitialized) adapter.close()\n        super.onDestroy()\n    }\n\n    override fun onSupportNavigateUp(): Boolean { finish(); return true }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical Assets publication anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/assets/AssetListPublication.kt") != "package com.niefigger.hub.ui.assets\n\n/** Latest requested list wins; destroyed screens never publish a result. */\ninternal class AssetListPublication {\n    private var generation = 0L\n    private var closed = false\n\n    fun begin(): Long = ++generation\n\n    fun canPublish(id: Long): Boolean = !closed && id == generation\n\n    fun close() {\n        closed = true\n    }\n}\n":
        raise SystemExit("Assets publication differs from reviewed implementation")
    return expected


def reconstruct_dns_rule_editor(expected, sources):
    for old, new in (
        ("class DnsRulesActivity : ThemedActivity() {\n", "class DnsRulesActivity : ThemedActivity() {\n    private val editorState = DnsRuleEditorState()\n"),
        ("    @Composable private fun Screen() {\n        var rules by remember { mutableStateOf<List<Rule>>(emptyList()) }\n        var source by remember { mutableStateOf(\"\") }\n        var profileId by remember { mutableStateOf(\"\") }", "    override fun onDestroy() {\n        editorState.close()\n        super.onDestroy()\n    }\n\n    @Composable private fun Screen() {\n        val baseline = editorState.loaded\n        val rules = baseline?.rules.orEmpty()\n        val profileId = baseline?.profileId.orEmpty()"),
        ("        var ready by remember { mutableStateOf(false) }\n        var busy by remember { mutableStateOf(false) }", "        val ready = baseline != null\n        val busy = editorState.busy"),
        ("                        bootstrapAvailable = useBootstrap; installedSrs = sets; routingSources = sources\n                        source = json; profileId = id; profileName = name\n                        rules = parsed; remote = useRemote; ready = true\n                        installedGeoIp = geoIp", "                        if (isFinishing || isDestroyed || !editorState.load(id, json, parsed)) return@withContext\n                        bootstrapAvailable = useBootstrap; installedSrs = sets; routingSources = sources\n                        profileName = name; remote = useRemote\n                        installedGeoIp = geoIp"),
        ("        fun save(next: List<Rule>) {\n            if (!ready || busy) return\n            busy = true\n            error = null\n            lifecycleScope.launch {\n                try {\n                    val json = withContext(Dispatchers.IO) {\n                        val value = ManagedDnsRules.encode(next)\n                        RouteProfiles.saveActiveDnsRules(profileId, source, value)\n                        value\n                    }\n                    source = json; rules = next; editor = null; deleting = null; ipWizard = false\n                } catch (e: CancellationException) { throw e }\n                catch (e: Exception) { error = e.message ?: \"Unable to save DNS rules\" }\n                finally { busy = false }\n            }\n        }", "        fun save(next: List<Rule>) {\n            if (isFinishing || isDestroyed) return\n            val request = editorState.begin(baseline, next) ?: return\n            error = null\n            lifecycleScope.launch {\n                try {\n                    val json = withContext(Dispatchers.IO) {\n                        val value = ManagedDnsRules.encode(request.rules)\n                        RouteProfiles.saveActiveDnsRules(request.baseline.profileId, request.baseline.source, value)\n                        value\n                    }\n                    if (!isFinishing && !isDestroyed && editorState.commit(request, json)) {\n                        editor = null; deleting = null; ipWizard = false\n                    }\n                } catch (e: CancellationException) { throw e }\n                catch (e: Exception) {\n                    if (!isFinishing && !isDestroyed) error = e.message ?: \"Unable to save DNS rules\"\n                }\n                finally { editorState.finish(request) }\n            }\n        }"),
        ("            catch (e: Exception) { error = e.message ?: \"Cannot load DNS rules\" }", "            catch (e: Exception) { if (!isFinishing && !isDestroyed) error = e.message ?: \"Cannot load DNS rules\" }"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical DNS editor ownership anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/dns/DnsRuleEditorState.kt") != "package com.niefigger.hub.ui.dns\n\nimport androidx.compose.runtime.getValue\nimport androidx.compose.runtime.mutableStateOf\nimport androidx.compose.runtime.setValue\nimport com.niefigger.hub.fmt.ManagedDnsRules.Rule\n\n/** Main-thread state for one loaded routing profile and its compare-and-save requests. */\ninternal class DnsRuleEditorState {\n    class Loaded(val profileId: String, val source: String, rules: List<Rule>) {\n        val rules = rules.toList()\n    }\n\n    class Save internal constructor(val baseline: Loaded, rules: List<Rule>) {\n        val rules = rules.toList()\n    }\n\n    var loaded by mutableStateOf<Loaded?>(null)\n        private set\n    private var pending by mutableStateOf<Save?>(null)\n    private var closed = false\n    val busy: Boolean get() = pending != null\n\n    fun load(profileId: String, source: String, rules: List<Rule>): Boolean {\n        if (closed || loaded != null || busy) return false\n        loaded = Loaded(profileId, source, rules)\n        return true\n    }\n\n    fun begin(baseline: Loaded?, rules: List<Rule>): Save? {\n        if (closed || baseline == null || loaded !== baseline || busy) return null\n        return Save(baseline, rules).also { pending = it }\n    }\n\n    fun commit(request: Save, source: String): Boolean {\n        if (closed || pending !== request || loaded !== request.baseline) return false\n        loaded = Loaded(request.baseline.profileId, source, request.rules)\n        return true\n    }\n\n    fun finish(request: Save): Boolean {\n        if (pending !== request) return false\n        pending = null\n        return true\n    }\n\n    fun close() {\n        closed = true\n        pending = null\n    }\n}\n":
        raise SystemExit("DNS rule editor state differs from reviewed implementation")
    return expected


def reconstruct_dns_rule_session(expected, sources):
    for old, new in (
        ("    private val editorState = DnsRuleEditorState()\n", "    private lateinit var session: DnsRuleEditorSession\n    private val editorState get() = session.editorState\n    private var retainedForRecreation = false\n"),
        ("        super.onCreate(savedInstanceState)\n        setContent { HubTheme { Screen() } }", "        super.onCreate(savedInstanceState)\n        session = (lastCustomNonConfigurationInstance as? DnsRuleEditorSession)\n            ?.takeIf { it.canRetain() } ?: DnsRuleEditorSession()\n        setContent { HubTheme { Screen() } }"),
        ("    override fun onDestroy() {\n        editorState.close()\n        super.onDestroy()\n    }", "    @Suppress(\"DEPRECATION\")\n    override fun onRetainCustomNonConfigurationInstance(): Any? {\n        retainedForRecreation = session.canRetain()\n        return session.takeIf { retainedForRecreation }\n    }\n\n    override fun onDestroy() {\n        if (!retainedForRecreation) editorState.close()\n        super.onDestroy()\n    }"),
        ("        var profileName by remember { mutableStateOf(\"\") }", "        var profileName by session.profileName"),
        ("        var remote by remember { mutableStateOf(false) }", "        var remote by session.remote"),
        ("        var bootstrapAvailable by remember { mutableStateOf(false) }", "        var bootstrapAvailable by session.bootstrapAvailable"),
        ("        var installedSrs by remember { mutableStateOf<List<String>>(emptyList()) }", "        var installedSrs by session.installedSrs"),
        ("        var installedGeoIp by remember { mutableStateOf<List<String>>(listOf(\"geoip:private\")) }", "        var installedGeoIp by session.installedGeoIp"),
        ("        var routingSources by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }", "        var routingSources by session.routingSources"),
        ("        var copyPicker by remember { mutableStateOf(false) }", "        var copyPicker by session.copyPicker"),
        ("        var deleting by remember { mutableStateOf<Rule?>(null) }", "        var deleting by session.deleting"),
        ("        var error by remember { mutableStateOf<String?>(null) }\n        var editor by remember { mutableStateOf<Rule?>(null) }", "        var error by session.error\n        var editor by session.editor"),
        ("        var ipWizard by remember { mutableStateOf(false) }", "        var ipWizard by session.ipWizard"),
        ("        LaunchedEffect(Unit) {\n            try {", "        LaunchedEffect(Unit) {\n            if (editorState.loaded != null) return@LaunchedEffect\n            try {"),
        ("                        editor = null; deleting = null; ipWizard = false", "                        session.clearDialogs()"),
        ("Button(onClick = { editor = Rule() },", "Button(onClick = { session.openRule(baseline, Rule()) },"),
        ("onClick = { editor = rule }", "onClick = { session.openRule(baseline, rule) }"),
        ("                                    editor = ManagedDnsRules.copyDomainConditions(name, domains)", "                                    session.openRule(baseline, ManagedDnsRules.copyDomainConditions(name, domains))"),
        ("Button(onClick = { error = null; ipWizard = true },", "Button(onClick = {\n                                        if (baseline != null && editorState.loaded === baseline && !editorState.busy) {\n                                            error = null\n                                            ipWizard = DnsIpWizardDraft(baseline, pair?.first()?.target ?: \"dns-direct\",\n                                                pair?.last()?.target ?: \"dns-local\")\n                                        }\n                                    },"),
        ("        if (ipWizard) {", "        ipWizard?.let { draft ->"),
        ("            var initialTarget by remember { mutableStateOf(existing?.first()?.target ?: \"dns-direct\") }\n            var matchedTarget by remember { mutableStateOf(existing?.last()?.target ?: \"dns-local\") }\n            var wizardError by remember { mutableStateOf<String?>(null) }", "            var initialTarget by draft.initialTarget\n            var matchedTarget by draft.matchedTarget\n            var wizardError by draft.error"),
        ("AlertDialog(onDismissRequest = { if (!busy) ipWizard = false },", "AlertDialog(onDismissRequest = { if (!busy) ipWizard = null },"),
        ("onClick = { ipWizard = false }", "onClick = { ipWizard = null }"),
        ("enabled = !busy && lookup.isSuccess && (existing != null || rules.size <= 254)", "enabled = !busy && draft.baseline === baseline && lookup.isSuccess && (existing != null || rules.size <= 254)"),
        ("                        val next = ManagedDnsRules.saveDestinationIp(rules, name, input, initialTarget, matchedTarget)", "                        if (editorState.loaded !== draft.baseline || session.ipWizard.value !== draft) return@TextButton\n                        val next = ManagedDnsRules.saveDestinationIp(rules, name, input, initialTarget, matchedTarget)"),
        ("        editor?.let { original ->\n            key(original.id) {", "        editor?.let { draft ->\n            val original = draft.rule\n            key(draft) {"),
        ("                RuleDialog(original, priorEvaluations,", "                RuleDialog(draft, priorEvaluations,"),
        ("                    val next = if (rules.any { it.id == updated.id })", "                    if (editorState.loaded !== draft.baseline || session.editor.value !== draft) return@RuleDialog\n                    val next = if (rules.any { it.id == updated.id })"),
        ("    @Composable private fun RuleDialog(rule: Rule, evaluations:", "    @Composable private fun RuleDialog(draft: DnsRuleDialogDraft, evaluations:"),
        ("        var name by remember { mutableStateOf(rule.name) }\n        var domains by remember { mutableStateOf(rule.domains) }\n        var selectedSrs by remember { mutableStateOf(ManagedDnsRules.ruleSets(rule).toSet()) }\n        var srsPicker by remember { mutableStateOf(false) }\n        var queries by remember { mutableStateOf(rule.queries) }\n        var match by remember { mutableStateOf(rule.match) }\n        var target by remember { mutableStateOf(rule.target) }\n        var operation by remember { mutableStateOf(ManagedDnsRules.operation(rule)) }\n        var logicalMode by remember { mutableStateOf(rule.logicalMode.orEmpty()) }\n        var responseFrom by remember { mutableStateOf(ManagedDnsRules.responseId(rule)) }\n        var responseCode by remember { mutableStateOf(rule.responseCode.orEmpty()) }\n        var responseIp by remember { mutableStateOf(rule.responseIp.orEmpty()) }\n        var responseCidrs by remember { mutableStateOf(rule.responseCidrs.orEmpty()) }\n        var responseSrs by remember { mutableStateOf(ManagedDnsRules.responseRuleSets(rule).toSet()) }\n        var geoIpPicker by remember { mutableStateOf(false) }\n        var queryTimeout by remember { mutableStateOf(rule.queryTimeout.orEmpty()) }\n        var rewriteTtl by remember { mutableStateOf(rule.rewriteTtl?.toString().orEmpty()) }\n        var cacheMode by remember { mutableStateOf(rule.cacheMode.orEmpty()) }\n        var removeClientSubnet by remember { mutableStateOf(rule.removeClientSubnet == true) }\n        var advanced by remember { mutableStateOf(ManagedDnsRules.tuningSummary(rule).isNotEmpty()) }", "        val rule = draft.rule\n        var name by draft.name\n        var domains by draft.domains\n        var selectedSrs by draft.selectedSrs\n        var srsPicker by draft.srsPicker\n        var queries by draft.queries\n        var match by draft.match\n        var target by draft.target\n        var operation by draft.operation\n        var logicalMode by draft.logicalMode\n        var responseFrom by draft.responseFrom\n        var responseCode by draft.responseCode\n        var responseIp by draft.responseIp\n        var responseCidrs by draft.responseCidrs\n        var responseSrs by draft.responseSrs\n        var geoIpPicker by draft.geoIpPicker\n        var queryTimeout by draft.queryTimeout\n        var rewriteTtl by draft.rewriteTtl\n        var cacheMode by draft.cacheMode\n        var removeClientSubnet by draft.removeClientSubnet\n        var advanced by draft.advanced"),
        ("        val performsQuery = operation == \"evaluate\" || (operation == \"route\" && target != \"block\")\n        var error by remember { mutableStateOf<String?>(null) }", "        val performsQuery = operation == \"evaluate\" || (operation == \"route\" && target != \"block\")\n        var error by draft.error"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical DNS editor session anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/dns/DnsRuleEditorSession.kt") != "package com.niefigger.hub.ui.dns\n\nimport androidx.compose.runtime.mutableStateOf\nimport com.niefigger.hub.fmt.ManagedDnsRules\nimport com.niefigger.hub.fmt.ManagedDnsRules.Rule\n\n/** In-process UI session; never stores rule text in a saved-instance Bundle. */\ninternal class DnsRuleEditorSession {\n    val editorState = DnsRuleEditorState()\n    val profileName = mutableStateOf(\"\")\n    val remote = mutableStateOf(false)\n    val bootstrapAvailable = mutableStateOf(false)\n    val installedSrs = mutableStateOf<List<String>>(emptyList())\n    val installedGeoIp = mutableStateOf<List<String>>(listOf(\"geoip:private\"))\n    val routingSources = mutableStateOf<List<Pair<String, String>>>(emptyList())\n    val copyPicker = mutableStateOf(false)\n    val error = mutableStateOf<String?>(null)\n    val deleting = mutableStateOf<Rule?>(null)\n    val editor = mutableStateOf<DnsRuleDialogDraft?>(null)\n    val ipWizard = mutableStateOf<DnsIpWizardDraft?>(null)\n\n    fun canRetain(): Boolean = editorState.loaded != null && !editorState.busy\n\n    fun openRule(baseline: DnsRuleEditorState.Loaded?, rule: Rule) {\n        if (baseline == null || editorState.loaded !== baseline || editorState.busy) return\n        editor.value = DnsRuleDialogDraft(baseline, rule)\n    }\n\n    fun clearDialogs() {\n        editor.value = null\n        deleting.value = null\n        ipWizard.value = null\n        copyPicker.value = false\n    }\n}\n\ninternal class DnsRuleDialogDraft(val baseline: DnsRuleEditorState.Loaded, val rule: Rule) {\n    val name = mutableStateOf(rule.name)\n    val domains = mutableStateOf(rule.domains)\n    val selectedSrs = mutableStateOf(ManagedDnsRules.ruleSets(rule).toSet())\n    val srsPicker = mutableStateOf(false)\n    val queries = mutableStateOf(rule.queries)\n    val match = mutableStateOf(rule.match)\n    val target = mutableStateOf(rule.target)\n    val operation = mutableStateOf(ManagedDnsRules.operation(rule))\n    val logicalMode = mutableStateOf(rule.logicalMode.orEmpty())\n    val responseFrom = mutableStateOf(ManagedDnsRules.responseId(rule))\n    val responseCode = mutableStateOf(rule.responseCode.orEmpty())\n    val responseIp = mutableStateOf(rule.responseIp.orEmpty())\n    val responseCidrs = mutableStateOf(rule.responseCidrs.orEmpty())\n    val responseSrs = mutableStateOf(ManagedDnsRules.responseRuleSets(rule).toSet())\n    val geoIpPicker = mutableStateOf(false)\n    val queryTimeout = mutableStateOf(rule.queryTimeout.orEmpty())\n    val rewriteTtl = mutableStateOf(rule.rewriteTtl?.toString().orEmpty())\n    val cacheMode = mutableStateOf(rule.cacheMode.orEmpty())\n    val removeClientSubnet = mutableStateOf(rule.removeClientSubnet == true)\n    val advanced = mutableStateOf(ManagedDnsRules.tuningSummary(rule).isNotEmpty())\n    val error = mutableStateOf<String?>(null)\n}\n\ninternal class DnsIpWizardDraft(\n    val baseline: DnsRuleEditorState.Loaded, initial: String, matched: String,\n) {\n    val initialTarget = mutableStateOf(initial)\n    val matchedTarget = mutableStateOf(matched)\n    val error = mutableStateOf<String?>(null)\n}\n":
        raise SystemExit("DNS editor session differs from reviewed implementation")
    return expected


def reconstruct_backup_export_state(expected, sources):
    for old, new in (
        ("    private var pendingExport: File? = null\n    private val exportSettings =\n        registerForActivityResult(ActivityResultContracts.CreateDocument(\"application/json\")) { data ->\n            val source = pendingExport\n            pendingExport = null\n            if (source == null) {\n                if (data != null && isAdded) snackbar(\"Backup export expired; export again\").show()\n            } else if (data == null) {\n                source.delete()\n            } else {\n                runOnDefaultDispatcher {\n                    try {\n                        val resolver = app.contentResolver\n                        source.inputStream().use { input ->\n                            requireNotNull(resolver.openOutputStream(data, \"wt\")).use { output ->\n                                input.copyTo(output)\n                            }\n                        }\n                        onMainDispatcher { if (isAdded) snackbar(getString(R.string.action_export_msg)).show() }\n                    } catch (e: Exception) {\n                        Logs.w(e)\n                        onMainDispatcher { if (isAdded) snackbar(e.readableMessage).show() }\n                    } finally {\n                        source.delete()\n                    }\n                }\n            }\n        }\n\n", "    private val exportState = BackupExportState()\n\n    private fun canShowResult(origin: View?): Boolean =\n        origin != null && view === origin && isAdded\n\n    private val exportSettings =\n        registerForActivityResult(ActivityResultContracts.CreateDocument(\"application/json\")) { data ->\n            val request = exportState.takeDestination()\n            val origin = view\n            if (request == null) {\n                if (data != null && canShowResult(origin)) snackbar(\"Backup export expired; export again\").show()\n            } else if (data == null) {\n                request.file.delete()\n                exportState.finish(request.ticket)\n            } else {\n                runOnDefaultDispatcher {\n                    try {\n                        val resolver = app.contentResolver\n                        request.file.inputStream().use { input ->\n                            requireNotNull(resolver.openOutputStream(data, \"wt\")).use { output ->\n                                input.copyTo(output)\n                            }\n                        }\n                        onMainDispatcher {\n                            if (canShowResult(origin) && exportState.owns(request.ticket))\n                                snackbar(getString(R.string.action_export_msg)).show()\n                        }\n                    } catch (e: Exception) {\n                        Logs.w(e)\n                        onMainDispatcher {\n                            if (canShowResult(origin) && exportState.owns(request.ticket)) snackbar(e.readableMessage).show()\n                        }\n                    } finally {\n                        request.file.delete()\n                        onMainDispatcher { exportState.finish(request.ticket) }\n                    }\n                }\n            }\n        }\n\n    override fun onDestroy() {\n        exportState.close()?.delete()\n        super.onDestroy()\n    }\n\n"),
        ("                var busy by remember { mutableStateOf(false) }", "                val busy = exportState.busy"),
        ("                                        busy = true\n                                        prepareBackup(profiles, rules, settings, assets, false) { busy = false }", "                                        prepareBackup(profiles, rules, settings, assets, false)"),
        ("                                        busy = true\n                                        prepareBackup(profiles, rules, settings, assets, true) { busy = false }", "                                        prepareBackup(profiles, rules, settings, assets, true)"),
        ("FilledTonalButton(onClick = { startFilesForResult(importFile, \"*/*\") },", "FilledTonalButton(onClick = { if (!exportState.busy) startFilesForResult(importFile, \"*/*\") },"),
        ("                    confirmButton = { TextButton(onClick = {\n                        reset = false\n                        DataStore.configurationStore.reset()", "                    confirmButton = { TextButton(enabled = !busy, onClick = {\n                        reset = false\n                        if (exportState.busy) return@TextButton\n                        DataStore.configurationStore.reset()"),
        ("    private fun prepareBackup(profiles: Boolean, rules: Boolean, settings: Boolean, assets: Boolean, share: Boolean, done: () -> Unit) {\n        runOnDefaultDispatcher {\n            try {\n                val name = \"niefigger_hub_backup_${java.text.SimpleDateFormat(\"yyyyMMdd_HHmmss\", Locale.US).format(Date())}.json\"\n                app.cacheDir.listFiles()?.filter {\n                    it.name.startsWith(\"niefigger_hub_backup-\") && it.name.endsWith(\".json\") &&\n                        it != pendingExport && System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L\n                }?.forEach { it.delete() }\n                val cacheFile = File.createTempFile(\"niefigger_hub_backup-\", \".json\", app.cacheDir)\n                var handedOff = false\n                try {\n                    cacheFile.bufferedWriter().use { output ->\n                        android.util.JsonWriter(BackupBoundedWriter(output, BackupImportPlan.MAX_FILE_CHARS)).use { writer ->\n                            writeBackup(writer, profiles, rules, settings, assets)\n                        }\n                    }\n                    onMainDispatcher {\n                        if (!isAdded) return@onMainDispatcher\n                        if (share) {\n                            startActivity(Intent.createChooser(\n                                Intent(Intent.ACTION_SEND).setType(\"application/json\")\n                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)\n                                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(app, BuildConfig.APPLICATION_ID + \".cache\", cacheFile)),\n                                app.getString(R.string.abc_shareactionprovider_share_with)))\n                        } else {\n                            check(pendingExport == null) { \"Another export is pending\" }\n                            pendingExport = cacheFile\n                            try { startFilesForResult(exportSettings, name) }\n                            catch (e: Exception) { pendingExport = null; throw e }\n                        }\n                        handedOff = true\n                    }\n                } finally {\n                    if (!handedOff) cacheFile.delete()\n                }\n            } catch (e: Exception) {\n                Logs.w(e)\n                onMainDispatcher { if (isAdded) snackbar(e.readableMessage).show() }\n            } finally {\n                onMainDispatcher { done() }\n            }\n        }\n    }\n\n", "    private fun prepareBackup(profiles: Boolean, rules: Boolean, settings: Boolean, assets: Boolean, share: Boolean) {\n        val origin = view ?: return\n        val ticket = exportState.begin() ?: return\n        runOnDefaultDispatcher {\n            var keepPending = false\n            try {\n                val name = \"niefigger_hub_backup_${java.text.SimpleDateFormat(\"yyyyMMdd_HHmmss\", Locale.US).format(Date())}.json\"\n                app.cacheDir.listFiles()?.filter {\n                    it.name.startsWith(\"niefigger_hub_backup-\") && it.name.endsWith(\".json\") &&\n                        System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L\n                }?.forEach { it.delete() }\n                val cacheFile = File.createTempFile(\"niefigger_hub_backup-\", \".json\", app.cacheDir)\n                var handedOff = false\n                try {\n                    cacheFile.bufferedWriter().use { output ->\n                        android.util.JsonWriter(BackupBoundedWriter(output, BackupImportPlan.MAX_FILE_CHARS)).use { writer ->\n                            writeBackup(writer, profiles, rules, settings, assets)\n                        }\n                    }\n                    onMainDispatcher {\n                        if (!canShowResult(origin) || !exportState.owns(ticket)) return@onMainDispatcher\n                        if (share) {\n                            startActivity(Intent.createChooser(\n                                Intent(Intent.ACTION_SEND).setType(\"application/json\")\n                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)\n                                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(app, BuildConfig.APPLICATION_ID + \".cache\", cacheFile)),\n                                app.getString(R.string.abc_shareactionprovider_share_with)))\n                        } else {\n                            check(exportState.awaitDestination(ticket, cacheFile)) { \"Another export is pending\" }\n                            try { startFilesForResult(exportSettings, name) }\n                            catch (e: Exception) {\n                                exportState.takeDestination()\n                                throw e\n                            }\n                            keepPending = true\n                        }\n                        handedOff = true\n                    }\n                } finally {\n                    if (!handedOff) cacheFile.delete()\n                }\n            } catch (e: Exception) {\n                Logs.w(e)\n                onMainDispatcher {\n                    if (canShowResult(origin) && exportState.owns(ticket)) snackbar(e.readableMessage).show()\n                }\n            } finally {\n                if (!keepPending) onMainDispatcher { exportState.finish(ticket) }\n            }\n        }\n    }\n\n"),
        ("        if (file != null) {\n            runOnDefaultDispatcher {\n                startImport(file)", "        if (file != null) {\n            if (exportState.busy) {\n                if (canShowResult(view)) snackbar(\"Backup export is running; import again when it finishes\").show()\n                return@registerForActivityResult\n            }\n            runOnDefaultDispatcher {\n                startImport(file)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical backup export ownership anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/backup/BackupExportState.kt") != "package com.niefigger.hub.ui.backup\n\nimport androidx.compose.runtime.getValue\nimport androidx.compose.runtime.mutableStateOf\nimport androidx.compose.runtime.setValue\nimport java.io.File\n\n/** Main-thread ownership of one export, through preparation, picker and destination write. */\ninternal class BackupExportState {\n    class Ticket internal constructor()\n    class Destination internal constructor(val ticket: Ticket, val file: File)\n\n    private var active by mutableStateOf<Ticket?>(null)\n    private var pending: Destination? = null\n    private var writing = false\n    private var closed = false\n    val busy: Boolean get() = active != null\n\n    fun begin(): Ticket? {\n        if (closed || busy) return null\n        return Ticket().also { active = it }\n    }\n\n    fun owns(ticket: Ticket): Boolean = !closed && active === ticket\n\n    fun awaitDestination(ticket: Ticket, file: File): Boolean {\n        if (!owns(ticket) || pending != null || writing) return false\n        pending = Destination(ticket, file)\n        return true\n    }\n\n    fun takeDestination(): Destination? {\n        val request = pending ?: return null\n        pending = null\n        writing = true\n        return request\n    }\n\n    fun finish(ticket: Ticket): Boolean {\n        if (!owns(ticket) || pending != null) return false\n        writing = false\n        active = null\n        return true\n    }\n\n    /** Return only the picker-owned file; a running writer owns its own cleanup. */\n    fun close(): File? {\n        val file = pending?.file\n        pending = null\n        closed = true\n        active = null\n        writing = false\n        return file\n    }\n}\n":
        raise SystemExit("Backup export state differs from reviewed implementation")
    return expected


def reconstruct_backup_import_state(expected, sources):
    for old, new in (
        ("    private val exportState = BackupExportState()\n", "    private val exportState = BackupExportState()\n    private val importState = BackupImportState()\n    private var importOrigin: View? = null\n    private var importDialog: AlertDialog? = null\n    private var restoreDialog: AlertDialog? = null\n    private val backupBusy get() = exportState.busy || importState.busy\n"),
        ("    override fun onDestroy() {\n        exportState.close()?.delete()\n        super.onDestroy()\n    }", "    override fun onDestroyView() {\n        importOrigin = null\n        importState.detachView()\n        importDialog?.dismiss()\n        importDialog = null\n        restoreDialog?.dismiss()\n        restoreDialog = null\n        super.onDestroyView()\n    }\n\n    override fun onDestroy() {\n        importState.close()\n        exportState.close()?.delete()\n        super.onDestroy()\n    }"),
        ("                val busy = exportState.busy", "                val busy = backupBusy"),
        ("FilledTonalButton(onClick = { if (!exportState.busy) startFilesForResult(importFile, \"*/*\") },", "FilledTonalButton(onClick = { launchImport() },"),
        ("                        if (exportState.busy) return@TextButton", "                        if (backupBusy) return@TextButton"),
        ("        val origin = view ?: return\n        val ticket = exportState.begin() ?: return", "        val origin = view ?: return\n        if (importState.busy) return\n        val ticket = exportState.begin() ?: return"),
        ("    val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->\n        if (file != null) {\n            if (exportState.busy) {\n                if (canShowResult(view)) snackbar(\"Backup export is running; import again when it finishes\").show()\n                return@registerForActivityResult\n            }\n            runOnDefaultDispatcher {\n                startImport(file)\n            }\n        }\n    }\n\n    suspend fun startImport(file: Uri) {\n        val fileName = requireContext().contentResolver.query(file, null, null, null, null)\n            ?.use { cursor ->\n                cursor.moveToFirst()\n                cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME).let(cursor::getString)\n            }\n            ?.takeIf { it.isNotBlank() } ?: file.pathSegments.last()\n            .substringAfterLast('/')\n            .substringAfter(':')\n\n        if (!fileName.endsWith(\".json\")) {\n            onMainDispatcher {\n                snackbar(getString(R.string.backup_not_file, fileName)).show()\n            }\n            return\n        }\n\n        suspend fun invalid() = onMainDispatcher {\n            onMainDispatcher {\n                snackbar(getString(R.string.invalid_backup_file)).show()\n            }\n        }\n\n        val content = try {\n            JSONObject((requireContext().contentResolver.openInputStream(file) ?: return).use {\n                it.bufferedReader().use { reader ->\n                    BackupImportPlan.readBounded(reader)\n                }\n            }).also { BackupImportPlan.validateEnvelope(it) }\n        } catch (e: Exception) {\n            Logs.w(e)\n            invalid()\n            return\n        }\n        onMainDispatcher {\n            val import = LayoutImportBinding.inflate(layoutInflater)\n            if (!content.has(\"profiles\")) {\n                import.backupConfigurations.isVisible = false\n            }\n            if (!content.has(\"rules\")) {\n                import.backupRules.isVisible = false\n            }\n            if (!content.has(\"settings\")) {\n                import.backupSettings.isVisible = false\n            }\n            import.backupAssets.isVisible = content.has(\"assetsV1\")\n            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)\n                .setView(import.root)\n                .setPositiveButton(R.string.backup_import) { _, _ ->\n                    val selectedProfiles = import.backupConfigurations.isVisible && import.backupConfigurations.isChecked\n                    val selectedRules = import.backupRules.isVisible && import.backupRules.isChecked\n                    val selectedSettings = import.backupSettings.isVisible && import.backupSettings.isChecked\n                    val selectedAssets = import.backupAssets.isVisible && import.backupAssets.isChecked\n                    val binding = LayoutProgressBinding.inflate(layoutInflater)\n                    binding.content.text = getString(R.string.backup_importing)\n                    val dialog = AlertDialog.Builder(requireContext())\n                        .setView(binding.root)\n                        .setCancelable(false)\n                        .show()\n                    runOnDefaultDispatcher {\n                        runCatching {\n                            val plan = BackupImportPlan.decode(content, selectedProfiles, selectedRules, selectedSettings, selectedAssets)\n                            // Do not interrupt the active VPN for an invalid file.\n                            BackupRestore.validateDependencies(plan)\n                            val gate = BackupRestoreGate.tryAcquire()\n                                ?: error(\"Another restore or service start is in progress\")\n                            gate.use {\n                                stopBeforeRestore()\n                                BackupRestore.apply(plan)\n                                com.niefigger.hub.BootReceiver.enabled =\n                                    DataStore.persistAcrossReboot ||\n                                        com.niefigger.hub.bg.root.RootBoot.adoptionEnabled()\n                            }\n                            // Existing WorkManager job must reflect restored subscription settings.\n                            runCatching { com.niefigger.hub.bg.SubscriptionUpdater.reconfigureUpdater() }\n                                .onFailure { Logs.w(it) }\n                            triggerFullRestart(requireContext())\n                        }.onFailure {\n                            Logs.w(it)\n                            onMainDispatcher {\n                                alert(it.readableMessage).tryToShow()\n                            }\n                        }\n\n                        onMainDispatcher {\n                            dialog.dismiss()\n                        }\n                    }\n                }\n                .setNegativeButton(android.R.string.cancel, null)\n                .show()\n        }\n    }\n\n", "    private fun launchImport() {\n        val origin = view ?: return\n        if (backupBusy) return\n        val ticket = importState.begin() ?: return\n        importOrigin = origin\n        try {\n            startFilesForResult(importFile, \"*/*\")\n        } catch (e: Exception) {\n            importOrigin = null\n            importState.cancel(ticket)\n            if (canShowResult(origin)) snackbar(e.readableMessage).show()\n        }\n    }\n\n    private val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->\n        val ticket = importState.receive() ?: return@registerForActivityResult\n        val origin = importOrigin\n        importOrigin = null\n        if (file == null || !canShowResult(origin) || exportState.busy) {\n            importState.cancel(ticket)\n            return@registerForActivityResult\n        }\n        runOnDefaultDispatcher { startImport(file, ticket, checkNotNull(origin)) }\n    }\n\n    private suspend fun startImport(file: Uri, ticket: BackupImportState.Ticket, origin: View) {\n        var handedOff = false\n        try {\n            val resolver = app.contentResolver\n            val fileName = resolver.query(file, null, null, null, null)?.use { cursor ->\n                if (cursor.moveToFirst()) cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)\n                    .takeIf { it >= 0 }?.let(cursor::getString) else null\n            }?.takeIf { it.isNotBlank() } ?: file.pathSegments.lastOrNull().orEmpty()\n                .substringAfterLast('/').substringAfter(':')\n            if (!fileName.endsWith(\".json\")) {\n                onMainDispatcher {\n                    if (canShowResult(origin)) snackbar(getString(R.string.backup_not_file, fileName)).show()\n                }\n                return\n            }\n            val content = JSONObject(requireNotNull(resolver.openInputStream(file)).use {\n                it.bufferedReader().use { reader -> BackupImportPlan.readBounded(reader) }\n            }).also { BackupImportPlan.validateEnvelope(it) }\n            onMainDispatcher {\n                if (!canShowResult(origin) || !importState.ready(ticket)) return@onMainDispatcher\n                showImportConfirmation(content, ticket, origin)\n                handedOff = true\n            }\n        } catch (e: kotlinx.coroutines.CancellationException) {\n            throw e\n        } catch (e: Exception) {\n            Logs.w(e)\n            onMainDispatcher {\n                if (canShowResult(origin)) snackbar(getString(R.string.invalid_backup_file)).show()\n            }\n        } finally {\n            if (!handedOff) onMainDispatcher { importState.cancel(ticket) }\n        }\n    }\n\n    private fun showImportConfirmation(content: JSONObject, ticket: BackupImportState.Ticket, origin: View) {\n        val import = LayoutImportBinding.inflate(layoutInflater)\n        if (!content.has(\"profiles\")) import.backupConfigurations.isVisible = false\n        if (!content.has(\"rules\")) import.backupRules.isVisible = false\n        if (!content.has(\"settings\")) import.backupSettings.isVisible = false\n        import.backupAssets.isVisible = content.has(\"assetsV1\")\n        importDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)\n            .setView(import.root)\n            .setPositiveButton(R.string.backup_import) { _, _ ->\n                if (!canShowResult(origin)) {\n                    importState.cancel(ticket)\n                    return@setPositiveButton\n                }\n                val binder = (activity as? MainActivity)?.connection?.service\n                if (binder == null) {\n                    importState.cancel(ticket)\n                    alert(\"Cannot verify VPN service state\").tryToShow()\n                    return@setPositiveButton\n                }\n                val selectedProfiles = import.backupConfigurations.isVisible && import.backupConfigurations.isChecked\n                val selectedRules = import.backupRules.isVisible && import.backupRules.isChecked\n                val selectedSettings = import.backupSettings.isVisible && import.backupSettings.isChecked\n                val selectedAssets = import.backupAssets.isVisible && import.backupAssets.isChecked\n                if (!importState.confirm(ticket)) return@setPositiveButton\n                val dialog = try {\n                    val binding = LayoutProgressBinding.inflate(layoutInflater)\n                    binding.content.text = getString(R.string.backup_importing)\n                    AlertDialog.Builder(requireContext()).setView(binding.root).setCancelable(false).show()\n                } catch (e: Exception) {\n                    importState.finish(ticket)\n                    Logs.w(e)\n                    if (canShowResult(origin)) alert(e.readableMessage).tryToShow()\n                    return@setPositiveButton\n                }\n                restoreDialog = dialog\n                runOnDefaultDispatcher {\n                    try {\n                        val plan = BackupImportPlan.decode(content, selectedProfiles, selectedRules, selectedSettings, selectedAssets)\n                        // Do not interrupt the active VPN for an invalid file.\n                        BackupRestore.validateDependencies(plan)\n                        val gate = BackupRestoreGate.tryAcquire()\n                            ?: error(\"Another restore or service start is in progress\")\n                        gate.use {\n                            stopBeforeRestore(binder)\n                            BackupRestore.apply(plan)\n                            com.niefigger.hub.BootReceiver.enabled =\n                                DataStore.persistAcrossReboot ||\n                                    com.niefigger.hub.bg.root.RootBoot.adoptionEnabled()\n                        }\n                        // Existing WorkManager job must reflect restored subscription settings.\n                        runCatching { com.niefigger.hub.bg.SubscriptionUpdater.reconfigureUpdater() }\n                            .onFailure { Logs.w(it) }\n                        triggerFullRestart(app)\n                    } catch (e: kotlinx.coroutines.CancellationException) {\n                        throw e\n                    } catch (e: Exception) {\n                        Logs.w(e)\n                        onMainDispatcher {\n                            if (canShowResult(origin)) alert(e.readableMessage).tryToShow()\n                        }\n                    } finally {\n                        onMainDispatcher {\n                            if (restoreDialog === dialog) {\n                                restoreDialog = null\n                                dialog.dismiss()\n                            }\n                            importState.finish(ticket)\n                        }\n                    }\n                }\n            }\n            .setNegativeButton(android.R.string.cancel, null)\n            .create().also { dialog ->\n                dialog.setOnDismissListener {\n                    importState.cancel(ticket)\n                    if (importDialog === dialog) importDialog = null\n                }\n                dialog.show()\n            }\n    }\n\n"),
        ("    private suspend fun stopBeforeRestore() {\n        val activity = requireActivity() as MainActivity\n        val binder = activity.connection.service ?: error(\"Cannot verify VPN service state\")", "    private suspend fun stopBeforeRestore(binder: com.niefigger.hub.aidl.IHubService) {"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing historical backup import ownership anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/backup/BackupImportState.kt") != "package com.niefigger.hub.ui.backup\n\nimport androidx.compose.runtime.getValue\nimport androidx.compose.runtime.mutableStateOf\nimport androidx.compose.runtime.setValue\n\n/** Screen admission only. BackupRestoreGate still owns global restore/service-start exclusion. */\ninternal class BackupImportState {\n    class Ticket internal constructor()\n    private enum class Phase { PICKER, READING, CONFIRMING, RESTORING }\n    private data class Active(val ticket: Ticket, val phase: Phase)\n    private var active by mutableStateOf<Active?>(null)\n    private var closed = false\n    val busy: Boolean get() = active != null\n\n    fun begin(): Ticket? {\n        if (closed || busy) return null\n        return Ticket().also { active = Active(it, Phase.PICKER) }\n    }\n\n    fun receive(): Ticket? {\n        val current = active ?: return null\n        if (closed || current.phase != Phase.PICKER) return null\n        active = current.copy(phase = Phase.READING)\n        return current.ticket\n    }\n\n    fun ready(ticket: Ticket): Boolean = advance(ticket, Phase.READING, Phase.CONFIRMING)\n    fun confirm(ticket: Ticket): Boolean = advance(ticket, Phase.CONFIRMING, Phase.RESTORING)\n\n    private fun advance(ticket: Ticket, from: Phase, to: Phase): Boolean {\n        val current = active ?: return false\n        if (closed || current.ticket !== ticket || current.phase != from) return false\n        active = current.copy(phase = to)\n        return true\n    }\n\n    fun cancel(ticket: Ticket): Boolean {\n        val current = active ?: return false\n        if (current.ticket !== ticket || current.phase == Phase.RESTORING) return false\n        active = null\n        return true\n    }\n\n    fun finish(ticket: Ticket): Boolean {\n        if (active?.ticket !== ticket) return false\n        active = null\n        return true\n    }\n\n    // Keep an outstanding picker reserved until its result arrives; never cancel admitted restore.\n    fun detachView() {\n        val phase = active?.phase\n        if (phase == Phase.READING || phase == Phase.CONFIRMING) active = null\n    }\n\n    fun close() {\n        closed = true\n        if (active?.phase != Phase.RESTORING) active = null\n    }\n}\n":
        raise SystemExit("Backup import state differs from reviewed implementation")
    return expected


def reconstruct_service_control_publication(expected, sources):
    old = "class ServiceControlActivity : ThemedActivity(), HubConnection.Callback,\n    OnPreferenceDataStoreChangeListener {\n    private val connection = HubConnection(HubConnection.CONNECTION_ID_SERVICE_CONTROL)\n    private var snapshotJob: Job? = null\n    private var active = false\n    private var bound = false\n    private var rootMode by mutableStateOf(false)\n    private var snapshot by mutableStateOf(ServiceControlSnapshot.EMPTY)\n\n    override fun onCreate(savedInstanceState: Bundle?) {\n        super.onCreate(savedInstanceState)\n        setContentView(ComposeView(this).apply {\n            setContent { HubTheme { ServiceControlScreen(rootMode, snapshot) { finish() } } }\n        })\n    }\n\n    override fun onStart() {\n        super.onStart()\n        active = true\n        DataStore.configurationStore.registerChangeListener(this)\n        refreshMode()\n    }\n\n    override fun onResume() {\n        super.onResume()\n        refreshMode()\n    }\n\n    override fun onStop() {\n        active = false\n        DataStore.configurationStore.unregisterChangeListener(this)\n        detach()\n        super.onStop()\n    }\n\n    private fun detach() {\n        snapshotJob?.cancel()\n        snapshotJob = null\n        if (bound) connection.disconnect(this)\n        bound = false\n        snapshot = ServiceControlSnapshot.EMPTY\n    }\n\n    private fun refreshMode() {\n        if (!active) return\n        rootMode = isRootServiceControlMode(DataStore.serviceMode)\n        if (!rootMode) {\n            detach()\n        } else if (!bound) {\n            bound = true\n            connection.connect(this, this)\n        }\n    }\n\n    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        if (key == Key.SERVICE_MODE) runOnUiThread { refreshMode() }\n    }\n\n    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) = Unit\n\n    override fun cbServiceControlChanged(snapshot: LongArray) {\n        if (active && bound) ServiceControlSnapshot.decode(snapshot)?.let { this.snapshot = it }\n    }\n\n    override fun onServiceConnected(service: IHubService) {\n        snapshotJob?.cancel()\n        snapshotJob = lifecycleScope.launch {\n            // A single atomic Binder snapshot, read off Main. Live events\n            // arriving while this request is in flight win by watermark.\n            val raw = withContext(Dispatchers.IO) {\n                try { service.serviceControlSnapshot } catch (_: android.os.RemoteException) { null }\n            } ?: return@launch\n            val decoded = ServiceControlSnapshot.decode(raw) ?: return@launch\n            if (active && bound && connection.noteServiceControlSnapshot(service, decoded.eventAt))\n                snapshot = decoded\n        }\n    }\n\n    override fun onServiceDisconnected() {\n        snapshotJob?.cancel()\n        snapshot = ServiceControlSnapshot.EMPTY\n        // Android reconnects an existing binding when the service returns.\n    }\n}\n\n"
    new = "class ServiceControlActivity : ThemedActivity(), OnPreferenceDataStoreChangeListener {\n    private val publication = ServiceControlPublication()\n    private var connection: HubConnection? = null\n    private var snapshotJob: Job? = null\n    private var active = false\n    private var rootMode by mutableStateOf(false)\n    private var snapshot by mutableStateOf(ServiceControlSnapshot.EMPTY)\n\n    override fun onCreate(savedInstanceState: Bundle?) {\n        super.onCreate(savedInstanceState)\n        setContentView(ComposeView(this).apply {\n            setContent { HubTheme { ServiceControlScreen(rootMode, snapshot) { finish() } } }\n        })\n    }\n\n    override fun onStart() {\n        super.onStart()\n        active = true\n        DataStore.configurationStore.registerChangeListener(this)\n        refreshMode()\n    }\n\n    override fun onResume() {\n        super.onResume()\n        refreshMode()\n    }\n\n    override fun onStop() {\n        active = false\n        DataStore.configurationStore.unregisterChangeListener(this)\n        detach()\n        super.onStop()\n    }\n\n    private fun clearSnapshot() {\n        snapshotJob?.cancel()\n        snapshotJob = null\n        snapshot = ServiceControlSnapshot.EMPTY\n    }\n\n    private fun detach() {\n        publication.detach()\n        val previous = connection\n        connection = null\n        clearSnapshot()\n        previous?.disconnect(this)\n    }\n\n    private fun refreshMode() {\n        if (!active) return\n        rootMode = isRootServiceControlMode(DataStore.serviceMode)\n        if (!rootMode) {\n            detach()\n        } else if (connection == null) {\n            val owner = publication.attach() ?: return\n            val current = HubConnection(HubConnection.CONNECTION_ID_SERVICE_CONTROL)\n            connection = current\n            current.connect(this, object : HubConnection.Callback {\n                override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) = Unit\n\n                override fun cbServiceControlChanged(snapshot: LongArray) {\n                    if (canPublish(current) && publication.acceptsLive(owner))\n                        ServiceControlSnapshot.decode(snapshot)?.let { this@ServiceControlActivity.snapshot = it }\n                }\n\n                override fun onServiceConnected(service: IHubService) {\n                    if (!canPublish(current)) return\n                    val ticket = publication.connected(owner) ?: return\n                    clearSnapshot()\n                    snapshotJob = lifecycleScope.launch {\n                        // HubConnection retains service identity and event watermark checks.\n                        val raw = withContext(Dispatchers.IO) {\n                            try { service.serviceControlSnapshot } catch (_: android.os.RemoteException) { null }\n                        } ?: return@launch\n                        val decoded = ServiceControlSnapshot.decode(raw) ?: return@launch\n                        if (canPublish(current) && publication.acceptsSnapshot(owner, ticket) &&\n                            current.noteServiceControlSnapshot(service, decoded.eventAt)) snapshot = decoded\n                    }\n                }\n\n                override fun onServiceDisconnected() {\n                    if (connection === current && publication.disconnected(owner)) clearSnapshot()\n                    // Android reconnects an existing binding when the service returns.\n                }\n            })\n        }\n    }\n\n    private fun canPublish(source: HubConnection): Boolean =\n        active && connection === source && !isFinishing && !isDestroyed &&\n            isRootServiceControlMode(DataStore.serviceMode)\n\n    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        if (key == Key.SERVICE_MODE) runOnUiThread { refreshMode() }\n    }\n}\n\n"
    if expected.count(old) != 1:
        raise SystemExit("Missing Service Control lifecycle anchor")
    if sources.get("app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlPublication.kt") != "package com.niefigger.hub.ui.servicecontrol\n\n/** Main-thread ownership of a visible screen's binding and connected snapshot request. */\ninternal class ServiceControlPublication {\n    class Binding internal constructor()\n    class Request internal constructor()\n\n    private var binding: Binding? = null\n    private var request: Request? = null\n\n    fun attach(): Binding? {\n        if (binding != null) return null\n        return Binding().also { binding = it }\n    }\n\n    fun connected(owner: Binding): Request? {\n        if (binding !== owner) return null\n        return Request().also { request = it }\n    }\n\n    fun acceptsLive(owner: Binding): Boolean = binding === owner && request != null\n\n    fun acceptsSnapshot(owner: Binding, ticket: Request): Boolean =\n        binding === owner && request === ticket\n\n    fun disconnected(owner: Binding): Boolean {\n        if (binding !== owner) return false\n        request = null\n        return true\n    }\n\n    fun detach() {\n        binding = null\n        request = null\n    }\n}\n":
        raise SystemExit("Service Control publication policy differs from reviewed implementation")
    return expected.replace(old, new, 1)


def reconstruct_service_control_preferences(expected, sources):
    for old, new in (
        ("    private var active = false\n", "    private var active = false\n    private var preferencesRevision by mutableStateOf(0L)\n"),
        ("            setContent { HubTheme { ServiceControlScreen(rootMode, snapshot) { finish() } } }", "            setContent {\n                HubTheme {\n                    ServiceControlScreen(rootMode, snapshot, preferencesRevision, ::updateBoolean, ::saveField) { finish() }\n                }\n            }"),
        ("        DataStore.configurationStore.registerChangeListener(this)\n        refreshMode()", "        DataStore.configurationStore.registerChangeListener(this)\n        preferencesRevision++\n        refreshMode()"),
        ("        super.onResume()\n        refreshMode()", "        super.onResume()\n        preferencesRevision++\n        refreshMode()"),
        ("    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        if (key == Key.SERVICE_MODE) runOnUiThread { refreshMode() }\n    }", "    private fun canEditPreferences(): Boolean = active && !isFinishing && !isDestroyed\n\n    private fun updateBoolean(key: String, value: Boolean, opposite: String?) {\n        if (!canEditPreferences()) return\n        val store = DataStore.configurationStore\n        if (value && opposite != null) store.putBoolean(opposite, false)\n        store.putBoolean(key, value)\n    }\n\n    private fun saveField(key: String, baseline: String, draft: String) {\n        val store = DataStore.configurationStore\n        ServiceControlFieldEdit.commit(baseline, draft, ::canEditPreferences,\n            { store.getString(key).orEmpty() }, { store.putString(key, it) })\n    }\n\n    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        if (key == Key.SERVICE_MODE) runOnUiThread { refreshMode() }\n        else if (key.startsWith(\"sc\")) runOnUiThread {\n            if (active) preferencesRevision++\n        }\n    }"),
        ("private fun ServiceControlScreen(rootMode: Boolean, snapshot: ServiceControlSnapshot, close: () -> Unit) {\n    val store = DataStore.configurationStore\n    var revision by remember { mutableStateOf(0) }\n    val serviceState = snapshot.state\n    fun enabled(key: String): Boolean {\n        revision\n        return store.getBoolean(key, false)\n    }\n    val master = enabled(\"scEnabled\")\n    val effectivePolicy by produceState<com.google.gson.JsonObject?>(null, revision, store.observableRevision) {", "private fun ServiceControlScreen(\n    rootMode: Boolean, snapshot: ServiceControlSnapshot, revision: Long,\n    updateBoolean: (String, Boolean, String?) -> Unit,\n    saveField: (String, String, String) -> Unit, close: () -> Unit,\n) {\n    val store = DataStore.configurationStore\n    val serviceState = snapshot.state\n    fun enabled(key: String): Boolean = store.getBoolean(key, false)\n    val master = enabled(\"scEnabled\")\n    val effectivePolicy by produceState<com.google.gson.JsonObject?>(null, revision) {"),
        ("store.putBoolean(\"scEnabled\", it); revision++", "updateBoolean(\"scEnabled\", it, null)"),
        ("store.putBoolean(\"scMonitorOnly\", it); revision++", "updateBoolean(\"scMonitorOnly\", it, null)"),
        ("store.putBoolean(\"scSchedule\", it); revision++", "updateBoolean(\"scSchedule\", it, null)"),
        ("store.putBoolean(\"scWifi\", it); revision++", "updateBoolean(\"scWifi\", it, null)"),
        ("store.putBoolean(\"scKeyguard\", it); revision++", "updateBoolean(\"scKeyguard\", it, null)"),
        ("if (it) store.putBoolean(\"scWifi_$opposite\", false)\n                        store.putBoolean(key, it); revision++", "updateBoolean(key, it, \"scWifi_$opposite\")"),
        ("store.putBoolean(\"${key}_any\", it); revision++", "updateBoolean(\"${key}_any\", it, null)"),
        ("if (it) store.putBoolean(opposite, false)\n                        store.putBoolean(key, it); revision++", "updateBoolean(key, it, opposite)"),
        ("DailyScheduleField(\"scStartCron\", stringResource(R.string.sc_start_cron), active) { revision++ }", "DailyScheduleField(\"scStartCron\", stringResource(R.string.sc_start_cron), active, store.getString(\"scStartCron\").orEmpty()) { baseline, draft ->\n                    saveField(\"scStartCron\", baseline, draft)\n                }"),
        ("DailyScheduleField(\"scStopCron\", stringResource(R.string.sc_stop_cron), active) { revision++ }", "DailyScheduleField(\"scStopCron\", stringResource(R.string.sc_stop_cron), active, store.getString(\"scStopCron\").orEmpty()) { baseline, draft ->\n                    saveField(\"scStopCron\", baseline, draft)\n                }"),
        ("ControlField(\"${key}_ssids\", \"SSID\", active, false) { revision++ }", "ControlField(\"${key}_ssids\", \"SSID\", active, false, store.getString(\"${key}_ssids\").orEmpty()) { baseline, draft ->\n                            saveField(\"${key}_ssids\", baseline, draft)\n                        }"),
        ("ControlField(\"${key}_bssids\", \"BSSID\", active, false) { revision++ }", "ControlField(\"${key}_bssids\", \"BSSID\", active, false, store.getString(\"${key}_bssids\").orEmpty()) { baseline, draft ->\n                            saveField(\"${key}_bssids\", baseline, draft)\n                        }"),
        ("private fun ControlField(key: String, title: String, enabled: Boolean, cron: Boolean, onSaved: () -> Unit = {}) {\n    val store = DataStore.configurationStore\n    var value by remember(key) { mutableStateOf(store.getString(key) ?: \"\") }\n    var draft by remember(key) { mutableStateOf(value) }\n    var editing by remember { mutableStateOf(false) }", "private fun ControlField(\n    key: String, title: String, enabled: Boolean, cron: Boolean, value: String,\n    save: (String, String) -> Unit,\n) {\n    var draft by remember(key, value, enabled) { mutableStateOf(value) }\n    var editing by remember(key, value, enabled) { mutableStateOf(false) }"),
        ("    if (editing) {\n        val valid = when {", "    if (editing && enabled) {\n        val valid = when {"),
        ("                store.putString(key, draft.trim()); value = draft.trim(); editing = false; onSaved()", "                save(value, draft)\n                editing = false"),
        ("private fun DailyScheduleField(key: String, title: String, enabled: Boolean, onSaved: () -> Unit) {\n    val store = DataStore.configurationStore\n    var value by remember(key) { mutableStateOf(store.getString(key).orEmpty()) }", "private fun DailyScheduleField(\n    key: String, title: String, enabled: Boolean, value: String,\n    save: (String, String) -> Unit,\n) {"),
        ("    var picking by rememberSaveable { mutableStateOf(false) }", "    var picking by rememberSaveable(key) { mutableStateOf<String?>(null) }\n    LaunchedEffect(value, enabled) {\n        if (!enabled || picking != value) picking = null\n    }"),
        ("FilledTonalButton(onClick = { picking = true }, enabled = enabled", "FilledTonalButton(onClick = { picking = value }, enabled = enabled"),
        ("    androidx.compose.runtime.key(value) {\n        ControlField(key, stringResource(R.string.sc_ui_advanced_cron), enabled, true) {\n            value = store.getString(key).orEmpty()\n            onSaved()\n        }\n    }\n    if (picking) {", "    ControlField(key, stringResource(R.string.sc_ui_advanced_cron), enabled, true, value, save)\n    val baseline = picking\n    if (enabled && baseline != null && baseline == value) {"),
        ("AlertDialog(onDismissRequest = { picking = false },", "AlertDialog(onDismissRequest = { picking = null },"),
        ("                store.putString(key, \"${state.minute} ${state.hour} * * *\")\n                value = store.getString(key).orEmpty()\n                picking = false\n                onSaved()", "                save(baseline, \"${state.minute} ${state.hour} * * *\")\n                picking = null"),
        ("dismissButton = { TextButton(onClick = { picking = false })", "dismissButton = { TextButton(onClick = { picking = null })"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing Service Control preference anchor: " + old[:80])
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlFieldEdit.kt") != "package com.niefigger.hub.ui.servicecontrol\n\n/** Main-thread compare-before-write for a field dialog; not a storage transaction. */\ninternal object ServiceControlFieldEdit {\n    fun commit(\n        baseline: String, draft: String, allowed: () -> Boolean,\n        read: () -> String, write: (String) -> Unit,\n    ): Boolean {\n        if (!allowed() || read() != baseline) return false\n        write(draft.trim())\n        return true\n    }\n}\n":
        raise SystemExit("Service Control field policy differs from reviewed implementation")
    return expected


def reconstruct_main_navigation(expected, sources):
    for old, new in (
        ("import android.annotation.SuppressLint\n", ""),
        ("    val drawerTrafficVisible get() = drawerModel.trafficVisible\n", "    val drawerTrafficVisible get() = drawerModel.trafficVisible\n    private val navigationPublication = MainNavigationPublication()\n"),
        ("        if (restoredState == null) {\n            displayFragmentWithId(R.id.nav_configuration)\n        }\n        onBackPressedDispatcher.addCallback {\n            if (supportFragmentManager.findFragmentById(R.id.fragment_holder) is ConfigurationFragment) {", "        val restoredFragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment\n        if (restoredFragment == null) {\n            displayFragmentWithId(R.id.nav_configuration)\n        } else {\n            publishNavigation(restoredFragment)\n        }\n        onBackPressedDispatcher.addCallback {\n            if (!navigationPublication.hasPending &&\n                supportFragmentManager.findFragmentById(R.id.fragment_holder) is ConfigurationFragment) {"),
        ("        compatibleUiState(savedInstanceState)?.let { super.onRestoreInstanceState(it) }\n", "        compatibleUiState(savedInstanceState)?.let { super.onRestoreInstanceState(it) }\n        (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment)?.let(::publishNavigation)\n"),
        ("    override fun onNavigationItemSelected(item: MenuItem): Boolean {\n        if (item.isChecked) binding.drawerLayout.closeDrawers() else {\n            return displayFragmentWithId(item.itemId)\n        }\n        return true\n    }\n\n\n    @SuppressLint(\"CommitTransaction\")\n    fun displayFragment(fragment: ToolbarFragment) {\n        if (fragment is ConfigurationFragment) {\n            binding.stats.allowShow = true\n            binding.stats.performShow()\n        } else if (fragment is DashboardFragment || !DataStore.showBottomBar) {\n            binding.stats.allowShow = false\n            binding.stats.performHide()\n        }\n        supportFragmentManager.beginTransaction()\n            .replace(R.id.fragment_holder, fragment)\n            .commitAllowingStateLoss()\n        binding.drawerLayout.closeDrawers()\n    }\n\n    fun openDashboard() {\n        displayFragment(DashboardFragment())\n        binding.stats.allowShow = false\n        binding.stats.performHide()\n    }\n\n    fun displayFragmentWithId(@IdRes id: Int): Boolean {\n        when (id) {\n            R.id.nav_configuration -> {\n                displayFragment(ConfigurationFragment())\n            }\n\n            R.id.nav_group -> displayFragment(GroupFragment())\n            R.id.nav_route -> displayFragment(RouteFragment())\n            R.id.nav_settings -> displayFragment(SettingsFragment())\n            R.id.nav_traffic -> displayFragment(WebviewFragment())\n            R.id.nav_tools -> displayFragment(ToolsFragment())\n            R.id.nav_warp -> displayFragment(WarpFragment())\n            R.id.nav_proton -> displayFragment(ProtonFragment())\n            R.id.nav_logcat -> displayFragment(LogcatFragment())\n            R.id.nav_about -> displayFragment(AboutFragment())\n            else -> return false\n        }\n        drawerSelection.value = id\n        if (::navigation.isInitialized) navigation.menu.findItem(id)?.isChecked = true\n        return true\n    }\n\n", "    override fun onNavigationItemSelected(item: MenuItem): Boolean = selectDrawerDestination(item.itemId)\n\n    fun selectDrawerDestination(@IdRes id: Int): Boolean {\n        if (!canNavigate()) return false\n        val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment\n        if (!navigationPublication.hasPending && destinationId(displayed) == id) {\n            binding.drawerLayout.closeDrawers()\n            return true\n        }\n        return displayFragmentWithId(id)\n    }\n\n    private fun canNavigate(): Boolean =\n        android.os.Looper.myLooper() == android.os.Looper.getMainLooper() &&\n            !isFinishing && !isDestroyed &&\n            !supportFragmentManager.isStateSaved && !supportFragmentManager.isDestroyed\n\n    private fun destinationId(fragment: ToolbarFragment?): Int? = when (fragment) {\n        is ConfigurationFragment -> R.id.nav_configuration\n        is GroupFragment -> R.id.nav_group\n        is RouteFragment -> R.id.nav_route\n        is SettingsFragment -> R.id.nav_settings\n        is WebviewFragment -> R.id.nav_traffic\n        is ToolsFragment -> R.id.nav_tools\n        is WarpFragment -> R.id.nav_warp\n        is ProtonFragment -> R.id.nav_proton\n        is LogcatFragment -> R.id.nav_logcat\n        is AboutFragment -> R.id.nav_about\n        else -> null\n    }\n\n    private fun publishNavigation(fragment: ToolbarFragment) {\n        destinationId(fragment)?.let { id ->\n            drawerSelection.value = id\n            if (::navigation.isInitialized) navigation.menu.findItem(id)?.isChecked = true\n        }\n        if (fragment is ConfigurationFragment) {\n            binding.stats.allowShow = true\n            binding.stats.performShow()\n        } else if (fragment is DashboardFragment || !DataStore.showBottomBar) {\n            binding.stats.allowShow = false\n            binding.stats.performHide()\n        }\n    }\n\n    private fun navigate(fragment: ToolbarFragment): Boolean {\n        val ticket = navigationPublication.begin(canNavigate()) ?: return false\n        supportFragmentManager.beginTransaction()\n            .replace(R.id.fragment_holder, fragment)\n            .runOnCommit {\n                if (navigationPublication.complete(ticket,\n                        supportFragmentManager.findFragmentById(R.id.fragment_holder) === fragment) &&\n                    !isFinishing && !isDestroyed) {\n                    publishNavigation(fragment)\n                }\n            }\n            .commit()\n        binding.drawerLayout.closeDrawers()\n        return true\n    }\n\n    fun displayFragment(fragment: ToolbarFragment) {\n        navigate(fragment)\n    }\n\n    fun openDashboard() {\n        displayFragment(DashboardFragment())\n    }\n\n    fun displayFragmentWithId(@IdRes id: Int): Boolean {\n        val fragment = when (id) {\n            R.id.nav_configuration -> ConfigurationFragment()\n            R.id.nav_group -> GroupFragment()\n            R.id.nav_route -> RouteFragment()\n            R.id.nav_settings -> SettingsFragment()\n            R.id.nav_traffic -> WebviewFragment()\n            R.id.nav_tools -> ToolsFragment()\n            R.id.nav_warp -> WarpFragment()\n            R.id.nav_proton -> ProtonFragment()\n            R.id.nav_logcat -> LogcatFragment()\n            R.id.nav_about -> AboutFragment()\n            else -> return false\n        }\n        return navigate(fragment)\n    }\n\n"),
        ("    override fun onDestroy() {\n        serviceSnapshotJob?.cancel()", "    override fun onDestroy() {\n        navigationPublication.close()\n        serviceSnapshotJob?.cancel()"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing MainActivity navigation anchor: " + old[:80])
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/navigation/MainNavigationPublication.kt") != "package com.niefigger.hub.ui.navigation\n\n/** Main-thread admission and latest committed destination publication. */\ninternal class MainNavigationPublication {\n    class Ticket internal constructor()\n\n    private var pending: Ticket? = null\n    private var closed = false\n\n    val hasPending: Boolean get() = pending != null\n\n    fun begin(allowed: Boolean): Ticket? {\n        if (closed || !allowed) return null\n        return Ticket().also { pending = it }\n    }\n\n    fun complete(ticket: Ticket, displayed: Boolean): Boolean {\n        if (closed || pending !== ticket) return false\n        pending = null\n        return displayed\n    }\n\n    fun close() {\n        closed = true\n        pending = null\n    }\n}\n":
        raise SystemExit("Main navigation publication policy differs from reviewed implementation")
    return expected


def reconstruct_main_navigation_presentation(expected, sources):
    for old, new in (
        ("        if (fragment is ConfigurationFragment) {\n            binding.stats.allowShow = true\n            binding.stats.performShow()\n        } else if (fragment is DashboardFragment || !DataStore.showBottomBar) {\n            binding.stats.allowShow = false\n            binding.stats.performHide()\n        }", "        val show = MainNavigationPresentation.showBottomBar(\n            configuration = fragment is ConfigurationFragment,\n            dashboard = fragment is DashboardFragment,\n            preference = DataStore.showBottomBar,\n        )\n        binding.stats.allowShow = show\n        if (show) binding.stats.performShow() else binding.stats.performHide()"),
        ("        outState.putInt(\"hub_drawer_selection\", drawerSelection.value)\n        super.onSaveInstanceState(outState)", "        super.onSaveInstanceState(outState)\n        val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment\n        outState.putInt(\"hub_drawer_selection\", destinationId(displayed) ?: drawerSelection.value)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing navigation presentation anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/navigation/MainNavigationPresentation.kt") != "package com.niefigger.hub.ui.navigation\n\n/** Destination-specific bottom bar policy, independent of previous screens. */\ninternal object MainNavigationPresentation {\n    fun showBottomBar(configuration: Boolean, dashboard: Boolean, preference: Boolean): Boolean =\n        configuration || (!dashboard && preference)\n}\n":
        raise SystemExit("Navigation presentation policy differs from reviewed implementation")
    return expected


def reconstruct_main_import_inbox(expected, sources):
    for old, new in (
        ("import kotlinx.coroutines.Dispatchers\n", "import kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.CancellationException\n"),
        ("    private val navigationPublication = MainNavigationPublication()\n", "    private val navigationPublication = MainNavigationPublication()\n    private val importInbox by lazy {\n        androidx.lifecycle.ViewModelProvider(this)[MainImportViewModel::class.java].inbox\n    }\n    private val importOwner = Any()\n    private var importResumed = false\n    private var importJob: Job? = null\n    private var importDialog: androidx.appcompat.app.AlertDialog? = null\n"),
        ("        if (intent?.action == Intent.ACTION_VIEW) {\n            onNewIntent(intent)\n        }", "        if (importInbox.admitInitial(restoredState?.getBoolean(\"hub_initial_import_handled\", false) == true)) {\n            intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data?.let(::enqueueIntentImport)\n        }"),
        ("        outState.putInt(\"hub_ui_state_schema\", 1)\n", "        outState.putInt(\"hub_ui_state_schema\", 1)\n        outState.putBoolean(\"hub_initial_import_handled\", importInbox.initialHandled)\n"),
        ("    override fun onNewIntent(intent: Intent) {\n        super.onNewIntent(intent)\n\n        val uri = intent.data ?: return\n\n        runOnDefaultDispatcher {\n            if (uri.scheme == \"sn\" && uri.host == \"subscription\" || uri.scheme == \"clash\") {\n                importSubscription(uri)\n            } else {\n                importProfile(uri)\n            }\n        }\n    }\n\n    fun urlTest(): Int {\n        if (!ProcessRuntimeState.serviceState.connected || connection.service == null) {\n            error(\"not started\")\n        }\n        return connection.service!!.urlTest()\n    }\n\n    suspend fun importSubscription(uri: Uri) {\n        val group: ProxyGroup\n\n        val url = uri.getQueryParameter(\"url\")\n        if (!url.isNullOrBlank()) {\n            group = ProxyGroup(type = GroupType.SUBSCRIPTION)\n            val subscription = SubscriptionBean()\n            group.subscription = subscription\n\n            // cleartext format\n            subscription.link = url\n            group.name = uri.getQueryParameter(\"name\")\n        } else {\n            val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return\n            try {\n                group = com.niefigger.hub.fmt.parseUniversalSubscription(data)\n            } catch (e: Exception) {\n                onMainDispatcher {\n                    alert(e.readableMessage).show()\n                }\n                return\n            }\n        }\n\n        val name = group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link\n        ?: group.subscription?.token\n        if (name.isNullOrBlank()) return\n\n        group.name = group.name.takeIf { !it.isNullOrBlank() }\n            ?: (\"Subscription #\" + System.currentTimeMillis())\n\n        onMainDispatcher {\n\n            displayFragmentWithId(R.id.nav_group)\n\n            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)\n                .setMessage(getString(R.string.subscription_import_message, name))\n                .setPositiveButton(R.string.yes) { _, _ ->\n                    runOnDefaultDispatcher {\n                        finishImportSubscription(group)\n                    }\n                }\n                .setNegativeButton(android.R.string.cancel, null)\n                .show()\n\n        }\n\n    }\n\n    private suspend fun finishImportSubscription(subscription: ProxyGroup) {\n        GroupManager.createGroup(subscription)\n        GroupUpdater.startUpdate(subscription, true)\n    }\n\n    suspend fun importProfile(uri: Uri) {\n        if (uri.scheme == \"sn\" && uri.host == \"bundle\") {\n            val bundle = try {\n                com.niefigger.hub.fmt.PortableChainBundle.parse(uri.toString())\n            } catch (e: Exception) {\n                onMainDispatcher { alert(e.readableMessage).show() }\n                return\n            }\n            val count = bundle.beans.size + bundle.chains.size\n            onMainDispatcher {\n                MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)\n                    .setMessage(resources.getQuantityString(R.plurals.added, count, count))\n                    .setPositiveButton(R.string.yes) { _, _ ->\n                        runOnDefaultDispatcher {\n                            try {\n                                ProfileManager.createImportedChains(DataStore.selectedGroupForImport(), bundle.beans, bundle.chains)\n                                onMainDispatcher {\n                                    displayFragmentWithId(R.id.nav_configuration)\n                                    snackbar(resources.getQuantityString(R.plurals.added, count, count)).show()\n                                }\n                            } catch (e: Exception) {\n                                onMainDispatcher { alert(e.readableMessage).show() }\n                            }\n                        }\n                    }.setNegativeButton(android.R.string.cancel, null).show()\n            }\n            return\n        }\n        val profile = try {\n            parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))\n        } catch (e: Exception) {\n            onMainDispatcher {\n                alert(e.readableMessage).show()\n            }\n            return\n        }\n\n        onMainDispatcher {\n            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)\n                .setMessage(getString(R.string.profile_import_message, profile.displayName()))\n                .setPositiveButton(R.string.yes) { _, _ ->\n                    runOnDefaultDispatcher {\n                        finishImportProfile(profile)\n                    }\n                }\n                .setNegativeButton(android.R.string.cancel, null)\n                .show()\n        }\n\n    }\n\n    private suspend fun finishImportProfile(profile: AbstractBean) {\n        val targetId = DataStore.selectedGroupForImport()\n\n        ProfileManager.createProfile(targetId, profile)\n\n        onMainDispatcher {\n            displayFragmentWithId(R.id.nav_configuration)\n\n            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()\n        }\n    }\n\n", "    override fun onNewIntent(intent: Intent) {\n        super.onNewIntent(intent)\n        intent.data?.let(::enqueueIntentImport)\n    }\n\n    private fun enqueueIntentImport(uri: Uri) {\n        val kind = if (uri.scheme == \"sn\" && uri.host == \"subscription\" || uri.scheme == \"clash\")\n            MainImportInbox.Kind.SUBSCRIPTION else MainImportInbox.Kind.PROFILE\n        enqueueImport(uri, kind)\n    }\n\n    private fun enqueueImport(uri: Uri, kind: MainImportInbox.Kind) {\n        if (isFinishing || isDestroyed) return\n        importInbox.offer(uri.toString(), kind)\n        pumpImports()\n    }\n\n    fun urlTest(): Int {\n        if (!ProcessRuntimeState.serviceState.connected || connection.service == null) {\n            error(\"not started\")\n        }\n        return connection.service!!.urlTest()\n    }\n\n    suspend fun importSubscription(uri: Uri) = onMainDispatcher {\n        enqueueImport(uri, MainImportInbox.Kind.SUBSCRIPTION)\n    }\n\n    suspend fun importProfile(uri: Uri) = onMainDispatcher {\n        enqueueImport(uri, MainImportInbox.Kind.PROFILE)\n    }\n\n    private class PreparedImport(\n        val title: Int,\n        val message: String,\n        val subscription: Boolean = false,\n        val count: Int? = null,\n        val apply: suspend () -> Unit,\n    )\n\n    private fun prepareImport(request: MainImportInbox.Request): PreparedImport? {\n        val uri = Uri.parse(request.uri)\n        if (request.kind == MainImportInbox.Kind.SUBSCRIPTION) {\n            val url = uri.getQueryParameter(\"url\")\n            val group = if (!url.isNullOrBlank()) {\n                ProxyGroup(type = GroupType.SUBSCRIPTION).also {\n                    it.subscription = SubscriptionBean().apply { link = url }\n                    it.name = uri.getQueryParameter(\"name\")\n                }\n            } else {\n                val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return null\n                com.niefigger.hub.fmt.parseUniversalSubscription(data)\n            }\n            val name = group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link\n                ?: group.subscription?.token\n            if (name.isNullOrBlank()) return null\n            group.name = group.name.takeIf { !it.isNullOrBlank() }\n                ?: (\"Subscription #\" + System.currentTimeMillis())\n            return PreparedImport(R.string.subscription_import,\n                getString(R.string.subscription_import_message, name), subscription = true) {\n                GroupManager.createGroup(group)\n                GroupUpdater.startUpdate(group, true)\n            }\n        }\n        if (uri.scheme == \"sn\" && uri.host == \"bundle\") {\n            val bundle = com.niefigger.hub.fmt.PortableChainBundle.parse(uri.toString())\n            val count = bundle.beans.size + bundle.chains.size\n            return PreparedImport(R.string.profile_import,\n                resources.getQuantityString(R.plurals.added, count, count), count = count) {\n                ProfileManager.createImportedChains(DataStore.selectedGroupForImport(), bundle.beans, bundle.chains)\n            }\n        }\n        val profile = parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))\n        return PreparedImport(R.string.profile_import,\n            getString(R.string.profile_import_message, profile.displayName()), count = 1) {\n            ProfileManager.createProfile(DataStore.selectedGroupForImport(), profile)\n        }\n    }\n\n    private fun canPresentImport(): Boolean =\n        importResumed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && canNavigate()\n\n    private fun pumpImports() {\n        if (!canPresentImport() || importDialog != null) return\n        val request = importInbox.claim(importOwner) ?: return\n        importJob = lifecycleScope.launch {\n            try {\n                val prepared = withContext(Dispatchers.Default) { prepareImport(request) }\n                if (!canPresentImport() || !importInbox.owns(importOwner, request)) return@launch\n                if (prepared == null) {\n                    importInbox.complete(importOwner, request)\n                    pumpImports()\n                } else {\n                    if (prepared.subscription) displayFragmentWithId(R.id.nav_group)\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setTitle(prepared.title)\n                        .setMessage(prepared.message)\n                        .setPositiveButton(R.string.yes) { _, _ ->\n                            if (canPresentImport() && importInbox.complete(importOwner, request))\n                                applyConfirmedImport(prepared)\n                        }\n                        .setNegativeButton(android.R.string.cancel, null)\n                        .create()\n                    showImportDialog(request, dialog)\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                if (canPresentImport() && importInbox.owns(importOwner, request)) {\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setMessage(e.readableMessage)\n                        .setPositiveButton(android.R.string.ok, null)\n                        .create()\n                    showImportDialog(request, dialog)\n                }\n            } finally {\n                if (!canPresentImport() && importInbox.owns(importOwner, request)) importInbox.release(importOwner)\n            }\n        }\n    }\n\n    private fun showImportDialog(request: MainImportInbox.Request, dialog: androidx.appcompat.app.AlertDialog) {\n        importDialog = dialog\n        dialog.setOnDismissListener {\n            if (importDialog === dialog) {\n                importDialog = null\n                if (importInbox.owns(importOwner, request)) {\n                    if (canPresentImport()) importInbox.complete(importOwner, request)\n                    else importInbox.release(importOwner)\n                }\n                pumpImports()\n            }\n        }\n        dialog.show()\n    }\n\n    private fun applyConfirmedImport(prepared: PreparedImport) {\n        // Confirmed storage work keeps its existing non-Activity-scoped lifetime.\n        runOnDefaultDispatcher {\n            try {\n                prepared.apply()\n                val count = prepared.count\n                if (count != null) onMainDispatcher {\n                    if (canPresentImport()) {\n                        displayFragmentWithId(R.id.nav_configuration)\n                        snackbar(resources.getQuantityString(R.plurals.added, count, count)).show()\n                    }\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                onMainDispatcher {\n                    if (canPresentImport()) alert(e.readableMessage).show()\n                }\n            }\n        }\n    }\n\n    private fun releaseImports() {\n        importResumed = false\n        importInbox.release(importOwner)\n        importJob?.cancel()\n        importJob = null\n        val previous = importDialog\n        importDialog = null\n        previous?.dismiss()\n    }\n\n"),
        ("    override fun onStart() {\n        connection.updateConnectionId", "    override fun onPostResume() {\n        super.onPostResume()\n        importResumed = true\n        pumpImports()\n    }\n\n    override fun onPause() {\n        releaseImports()\n        super.onPause()\n    }\n\n    override fun onStart() {\n        connection.updateConnectionId"),
        ("    override fun onDestroy() {\n        navigationPublication.close()", "    override fun onDestroy() {\n        releaseImports()\n        navigationPublication.close()"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing MainActivity import anchor: " + old[:80])
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/importing/MainImportInbox.kt") != "package com.niefigger.hub.ui.importing\n\n/** In-process main-thread inbox. Requests contain credentials and are never saved to a Bundle. */\ninternal class MainImportInbox {\n    enum class Kind { SUBSCRIPTION, PROFILE }\n    class Request(val uri: String, val kind: Kind)\n\n    private val pending = ArrayDeque<Request>()\n    private var owner: Any? = null\n    var initialHandled = false\n        private set\n\n    fun admitInitial(restoredHandled: Boolean): Boolean {\n        if (initialHandled) return false\n        initialHandled = true\n        return !restoredHandled\n    }\n\n    fun offer(uri: String, kind: Kind) {\n        pending.addLast(Request(uri, kind))\n    }\n\n    fun claim(screen: Any): Request? {\n        if (owner != null) return null\n        return pending.firstOrNull()?.also { owner = screen }\n    }\n\n    fun owns(screen: Any, request: Request): Boolean =\n        owner === screen && pending.firstOrNull() === request\n\n    fun complete(screen: Any, request: Request): Boolean {\n        if (!owns(screen, request)) return false\n        pending.removeFirst()\n        owner = null\n        return true\n    }\n\n    fun release(screen: Any) {\n        if (owner === screen) owner = null\n    }\n}\n":
        raise SystemExit("Main import inbox differs from reviewed implementation")
    if sources.get("app/src/main/java/com/niefigger/hub/ui/importing/MainImportViewModel.kt") != "package com.niefigger.hub.ui.importing\n\nimport androidx.lifecycle.ViewModel\n\n/** Retains only unconfirmed import requests across Activity recreation. */\ninternal class MainImportViewModel : ViewModel() {\n    val inbox = MainImportInbox()\n}\n":
        raise SystemExit("Main import ViewModel differs from reviewed implementation")
    return expected


def reconstruct_main_import_resume_owner(expected):
    for old, new in (
        ("    private val importOwner = Any()", "    private var importOwner = Any()"),
        ("        importResumed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && canNavigate()", "        importResumed && canNavigate()"),
        ("    private fun pumpImports() {\n        if (!canPresentImport() || importDialog != null) return\n        val request = importInbox.claim(importOwner) ?: return\n        importJob = lifecycleScope.launch {\n            try {\n                val prepared = withContext(Dispatchers.Default) { prepareImport(request) }\n                if (!canPresentImport() || !importInbox.owns(importOwner, request)) return@launch\n                if (prepared == null) {\n                    importInbox.complete(importOwner, request)\n                    pumpImports()\n                } else {\n                    if (prepared.subscription) displayFragmentWithId(R.id.nav_group)\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setTitle(prepared.title)\n                        .setMessage(prepared.message)\n                        .setPositiveButton(R.string.yes) { _, _ ->\n                            if (canPresentImport() && importInbox.complete(importOwner, request))\n                                applyConfirmedImport(prepared)\n                        }\n                        .setNegativeButton(android.R.string.cancel, null)\n                        .create()\n                    showImportDialog(request, dialog)\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                if (canPresentImport() && importInbox.owns(importOwner, request)) {\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setMessage(e.readableMessage)\n                        .setPositiveButton(android.R.string.ok, null)\n                        .create()\n                    showImportDialog(request, dialog)\n                }\n            } finally {\n                if (!canPresentImport() && importInbox.owns(importOwner, request)) importInbox.release(importOwner)\n            }\n        }\n    }\n\n    private fun showImportDialog(request: MainImportInbox.Request, dialog: androidx.appcompat.app.AlertDialog) {\n        importDialog = dialog\n        dialog.setOnDismissListener {\n            if (importDialog === dialog) {\n                importDialog = null\n                if (importInbox.owns(importOwner, request)) {\n                    if (canPresentImport()) importInbox.complete(importOwner, request)\n                    else importInbox.release(importOwner)\n                }\n                pumpImports()\n            }\n        }\n        dialog.show()\n    }\n\n", "    private fun pumpImports() {\n        if (!canPresentImport() || importDialog != null) return\n        val owner = importOwner\n        val request = importInbox.claim(owner) ?: return\n        importJob = lifecycleScope.launch {\n            try {\n                val prepared = withContext(Dispatchers.Default) { prepareImport(request) }\n                if (!canPresentImport() || !importInbox.owns(owner, request)) return@launch\n                if (prepared == null) {\n                    importInbox.complete(owner, request)\n                    pumpImports()\n                } else {\n                    if (prepared.subscription) displayFragmentWithId(R.id.nav_group)\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setTitle(prepared.title)\n                        .setMessage(prepared.message)\n                        .setPositiveButton(R.string.yes) { _, _ ->\n                            if (canPresentImport() && importInbox.complete(owner, request))\n                                applyConfirmedImport(prepared)\n                        }\n                        .setNegativeButton(android.R.string.cancel, null)\n                        .create()\n                    showImportDialog(owner, request, dialog)\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                if (canPresentImport() && importInbox.owns(owner, request)) {\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setMessage(e.readableMessage)\n                        .setPositiveButton(android.R.string.ok, null)\n                        .create()\n                    showImportDialog(owner, request, dialog)\n                }\n            } finally {\n                if (!canPresentImport() && importInbox.owns(owner, request)) importInbox.release(owner)\n            }\n        }\n    }\n\n    private fun showImportDialog(owner: Any, request: MainImportInbox.Request, dialog: androidx.appcompat.app.AlertDialog) {\n        importDialog = dialog\n        dialog.setOnDismissListener {\n            if (importDialog === dialog) {\n                importDialog = null\n                if (importInbox.owns(owner, request)) {\n                    if (canPresentImport()) importInbox.complete(owner, request)\n                    else importInbox.release(owner)\n                }\n                pumpImports()\n            }\n        }\n        dialog.show()\n    }\n\n"),
        ("        importInbox.release(importOwner)\n        importJob?.cancel()", "        importInbox.release(importOwner)\n        importOwner = Any()\n        importJob?.cancel()"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing import resume ownership anchor")
        expected = expected.replace(old, new, 1)
    return expected


def reconstruct_main_import_result_publication(expected, sources):
    for old, new in (
        ("    private var importResumed = false\n", "    private var importResumed = false\n    private val importResults = MainImportResultPublication()\n"),
        ("        val request = importInbox.claim(owner) ?: return\n        importJob = lifecycleScope.launch", "        val request = importInbox.claim(owner) ?: return\n        importResults.invalidate()\n        importJob = lifecycleScope.launch"),
        ("                                applyConfirmedImport(prepared)", "                                applyConfirmedImport(prepared, importResults.begin())"),
        ("    private fun applyConfirmedImport(prepared: PreparedImport) {\n        // Confirmed storage work keeps its existing non-Activity-scoped lifetime.\n        runOnDefaultDispatcher {\n            try {\n                prepared.apply()\n                val count = prepared.count\n                if (count != null) onMainDispatcher {\n                    if (canPresentImport()) {\n                        displayFragmentWithId(R.id.nav_configuration)\n                        snackbar(resources.getQuantityString(R.plurals.added, count, count)).show()\n                    }\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                onMainDispatcher {\n                    if (canPresentImport()) alert(e.readableMessage).show()\n                }\n            }\n        }\n    }", "    private fun applyConfirmedImport(prepared: PreparedImport, ticket: MainImportResultPublication.Ticket) {\n        // Confirmed storage work keeps its existing non-Activity-scoped lifetime.\n        runOnDefaultDispatcher {\n            try {\n                prepared.apply()\n                val count = prepared.count\n                onMainDispatcher {\n                    val current = importResults.consume(ticket)\n                    if (count != null && canPresentImport()) {\n                        // A newer destination or confirmation owns navigation now.\n                        if (current && importDialog == null) displayFragmentWithId(R.id.nav_configuration)\n                        snackbar(resources.getQuantityString(R.plurals.added, count, count)).show()\n                    }\n                }\n            } catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {\n                onMainDispatcher {\n                    val current = importResults.consume(ticket)\n                    if (canPresentImport()) {\n                        if (current && importDialog == null) alert(e.readableMessage).show()\n                        else snackbar(e.readableMessage).show()\n                    }\n                }\n            }\n        }\n    }"),
        ("        importResumed = false\n        importInbox.release(importOwner)", "        importResumed = false\n        importResults.invalidate()\n        importInbox.release(importOwner)"),
        ("        val ticket = navigationPublication.begin(canNavigate()) ?: return false\n        supportFragmentManager.beginTransaction()", "        val ticket = navigationPublication.begin(canNavigate()) ?: return false\n        importResults.invalidate()\n        supportFragmentManager.beginTransaction()"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing import result publication anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/importing/MainImportResultPublication.kt") != "package com.niefigger.hub.ui.importing\n\n/** Main-thread permission for a confirmed import to publish a single UI result. */\ninternal class MainImportResultPublication {\n    class Ticket internal constructor()\n\n    private var current: Ticket? = null\n\n    fun begin(): Ticket = Ticket().also { current = it }\n\n    fun consume(ticket: Ticket): Boolean {\n        if (current !== ticket) return false\n        current = null\n        return true\n    }\n\n    fun invalidate() {\n        current = null\n    }\n}\n":
        raise SystemExit("Main import result policy differs from reviewed implementation")
    return expected


def reconstruct_main_service_publication(expected, sources):
    for old, new in (
        ("        connection.connect(this, this)\n        DataStore.configurationStore.registerChangeListener(this)", "        attachServiceConnection()\n        DataStore.configurationStore.registerChangeListener(this)"),
        ("    fun urlTest(): Int {\n        if (!ProcessRuntimeState.serviceState.connected || connection.service == null) {\n            error(\"not started\")\n        }\n        return connection.service!!.urlTest()\n    }", "    fun urlTest(): Int {\n        val service = connection.service\n        if (!ProcessRuntimeState.serviceState.connected || service == null) error(\"not started\")\n        return service.urlTest()\n    }"),
        ("    val connection = HubConnection(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)\n    private val trafficModel by lazy {", "    private val servicePublication = MainServicePublication()\n    private var serviceConnectionClosed = false\n    private var foregroundConnection = true\n    var connection = HubConnection(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)\n        private set\n\n    private fun ownsConnection(source: HubConnection): Boolean =\n        !serviceConnectionClosed && !isDestroyed && servicePublication.owns(source)\n\n    private fun attachServiceConnection() {\n        val source = connection\n        servicePublication.attach(source)\n        source.connect(this, object : HubConnection.Callback {\n            override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {\n                if (ownsConnection(source)) this@MainActivity.stateChanged(state, profileName, msg)\n            }\n\n            override fun stateChangedWithSession(state: BaseService.State, profileName: String?, msg: String?, sessionId: Long) {\n                if (ownsConnection(source)) this@MainActivity.stateChangedWithSession(state, profileName, msg, sessionId)\n            }\n\n            override fun cbSpeedUpdate(stats: SpeedDisplayData) {\n                if (ownsConnection(source)) this@MainActivity.cbSpeedUpdate(stats)\n            }\n\n            override fun cbTrafficUpdate(data: TrafficData) {\n                if (ownsConnection(source)) this@MainActivity.cbTrafficUpdate(data)\n            }\n\n            override fun cbSelectorUpdate(id: Long) {\n                if (ownsConnection(source)) this@MainActivity.cbSelectorUpdate(id)\n            }\n\n            override fun missingPlugin(profileName: String, pluginName: String) {\n                if (ownsConnection(source)) this@MainActivity.missingPlugin(profileName, pluginName)\n            }\n\n            override fun onServiceConnected(service: IHubService) {\n                if (ownsConnection(source)) this@MainActivity.onServiceConnected(service)\n            }\n\n            override fun onServiceDisconnected() {\n                if (ownsConnection(source)) this@MainActivity.onServiceDisconnected()\n            }\n\n            override fun onBinderDied() {\n                // A queued death notification must not replace an already reconnected service.\n                if (ownsConnection(source) && source.service == null) this@MainActivity.onBinderDied()\n            }\n        })\n    }\n\n    private val trafficModel by lazy {"),
        ("        serviceSnapshotJob?.cancel()\n        serviceSnapshotJob = lifecycleScope.launch {\n            val snapshot = withContext(Dispatchers.IO) {", "        val source = connection\n        if (!ownsConnection(source) || source.service !== service) return\n        val ticket = servicePublication.begin(source) ?: return\n        serviceSnapshotJob?.cancel()\n        serviceSnapshotJob = lifecycleScope.launch {\n            val snapshot = withContext(Dispatchers.IO) {"),
        ("            if (!connection.noteStateSnapshot(service, at)) return@launch", "            if (!ownsConnection(source) || !servicePublication.accepts(source, ticket) ||\n                !source.noteStateSnapshot(service, at)) return@launch"),
        ("    override fun onServiceDisconnected() {\n        serviceSnapshotJob?.cancel()\n        changeState(BaseService.State.Idle)\n    }\n    override fun onBinderDied() {\n        serviceSnapshotJob?.cancel()\n        changeState(BaseService.State.Idle)\n        connection.disconnect(this)\n        connection.connect(this, this)\n    }", "    override fun onServiceDisconnected() {\n        servicePublication.disconnected(connection)\n        serviceSnapshotJob?.cancel()\n        changeState(BaseService.State.Idle)\n    }\n\n    override fun onBinderDied() {\n        if (serviceConnectionClosed || isDestroyed || isFinishing) return\n        servicePublication.close()\n        serviceSnapshotJob?.cancel()\n        trafficRestoreJob?.cancel()\n        val previous = connection\n        previous.disconnect(this)\n        connection = HubConnection(\n            if (foregroundConnection) HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND\n            else HubConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND,\n            true,\n        )\n        changeState(BaseService.State.Idle)\n        attachServiceConnection()\n    }"),
        ("            Key.SERVICE_MODE -> onBinderDied()", "            Key.SERVICE_MODE -> runOnUiThread { onBinderDied() }"),
        ("        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)\n        super.onStart()", "        foregroundConnection = true\n        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)\n        super.onStart()"),
        ("        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)\n        super.onStop()", "        foregroundConnection = false\n        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)\n        super.onStop()"),
        ("        navigationPublication.close()\n        serviceSnapshotJob?.cancel()", "        navigationPublication.close()\n        serviceConnectionClosed = true\n        servicePublication.close()\n        serviceSnapshotJob?.cancel()\n        trafficRestoreJob?.cancel()"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing MainActivity service publication anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/connection/MainServicePublication.kt") != "package com.niefigger.hub.ui.connection\n\n/** Main-thread identity of a binding and its latest asynchronous state snapshot. */\ninternal class MainServicePublication {\n    class Request internal constructor()\n\n    private var binding: Any? = null\n    private var request: Request? = null\n\n    fun attach(source: Any) {\n        binding = source\n        request = null\n    }\n\n    fun owns(source: Any): Boolean = binding === source\n\n    fun begin(source: Any): Request? {\n        if (!owns(source)) return null\n        return Request().also { request = it }\n    }\n\n    fun accepts(source: Any, ticket: Request): Boolean =\n        owns(source) && request === ticket\n\n    fun disconnected(source: Any) {\n        if (owns(source)) request = null\n    }\n\n    fun close() {\n        binding = null\n        request = null\n    }\n}\n":
        raise SystemExit("Main service publication differs from reviewed implementation")
    return expected


def reconstruct_dashboard_history_publication(expected, sources):
    for old, new in (
        ("        if (!state.connected) trafficRestoreJob?.cancel()\n        else if (previousSession != sessionId && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))\n            restoreDashboardHistory()", "        if (!state.connected) cancelDashboardHistory()\n        else if (previousSession != sessionId && historyPublication.started)\n            restoreDashboardHistory()"),
        ("    private var trafficRestoreJob: Job? = null\n\n    private fun restoreDashboardHistory() {\n        trafficRestoreJob?.cancel()\n        val binder = connection.service ?: return\n        val sessionId = trafficModel.state.value.trafficSessionId\n        if (sessionId == 0L) return\n        trafficRestoreJob = lifecycleScope.launch {", "    private val historyPublication = DashboardHistoryPublication()\n    private var trafficRestoreJob: Job? = null\n\n    private fun cancelDashboardHistory() {\n        historyPublication.invalidate()\n        trafficRestoreJob?.cancel()\n        trafficRestoreJob = null\n    }\n\n    private fun restoreDashboardHistory() {\n        cancelDashboardHistory()\n        val source = connection\n        if (!ownsConnection(source)) return\n        val binder = source.service ?: return\n        val state = trafficModel.state.value\n        if (!state.serviceState.connected) return\n        val sessionId = state.trafficSessionId\n        val ticket = historyPublication.begin(source, binder, sessionId) ?: return\n        trafficRestoreJob = lifecycleScope.launch {"),
        ("            if (connection.service === binder && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {\n                trafficModel.restoreTrafficHistory(sessionId, packed)", "            val latestState = trafficModel.state.value\n            if (ownsConnection(source) && historyPublication.consume(ticket, connection,\n                    connection.service, latestState.trafficSessionId, latestState.serviceState.connected)) {\n                trafficModel.restoreTrafficHistory(sessionId, packed)"),
        ("        val ticket = servicePublication.begin(source) ?: return\n        serviceSnapshotJob?.cancel()", "        val ticket = servicePublication.begin(source) ?: return\n        cancelDashboardHistory()\n        serviceSnapshotJob?.cancel()"),
        ("            if (!ownsConnection(source) || !servicePublication.accepts(source, ticket) ||\n                !source.noteStateSnapshot(service, at)) return@launch\n            changeState(state, sessionId = sessionId)", "            if (!ownsConnection(source) || !servicePublication.accepts(source, ticket) ||\n                source.service !== service) return@launch\n            if (!source.noteStateSnapshot(service, at)) {\n                // A newer live state won; use its current session for history restoration.\n                restoreDashboardHistory()\n                return@launch\n            }\n            val previousSession = trafficModel.state.value.trafficSessionId\n            changeState(state, sessionId = sessionId)\n            if (state.connected && previousSession == sessionId) restoreDashboardHistory()"),
        ("        servicePublication.close()\n        serviceSnapshotJob?.cancel()\n        trafficRestoreJob?.cancel()\n        val previous = connection", "        servicePublication.close()\n        serviceSnapshotJob?.cancel()\n        cancelDashboardHistory()\n        val previous = connection"),
        ("        super.onStart()\n        restoreDashboardHistory()\n        // The Room-backed preference", "        super.onStart()\n        historyPublication.start()\n        restoreDashboardHistory()\n        // The Room-backed preference"),
        ("        rootRecoveryDialog = null\n        trafficRestoreJob?.cancel()\n        foregroundConnection = false", "        rootRecoveryDialog = null\n        historyPublication.stop()\n        cancelDashboardHistory()\n        foregroundConnection = false"),
        ("        servicePublication.close()\n        serviceSnapshotJob?.cancel()\n        trafficRestoreJob?.cancel()\n        super.onDestroy()", "        servicePublication.close()\n        serviceSnapshotJob?.cancel()\n        historyPublication.stop()\n        cancelDashboardHistory()\n        super.onDestroy()"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing Dashboard history publication anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardHistoryPublication.kt") != "package com.niefigger.hub.ui.dashboard\n\n/** Main-thread permission for a visible Activity to restore one traffic history snapshot. */\ninternal class DashboardHistoryPublication {\n    class Ticket internal constructor(\n        internal val source: Any,\n        internal val binder: Any,\n        internal val session: Long,\n    )\n\n    var started = false\n        private set\n    private var pending: Ticket? = null\n\n    fun start() {\n        started = true\n        pending = null\n    }\n\n    fun stop() {\n        started = false\n        pending = null\n    }\n\n    fun invalidate() {\n        pending = null\n    }\n\n    fun begin(source: Any, binder: Any, session: Long): Ticket? {\n        if (!started || session <= 0L) return null\n        return Ticket(source, binder, session).also { pending = it }\n    }\n\n    fun consume(ticket: Ticket, source: Any, binder: Any?, session: Long, connected: Boolean): Boolean {\n        if (pending !== ticket) return false\n        pending = null\n        return started && connected && ticket.source === source &&\n            ticket.binder === binder && ticket.session == session\n    }\n}\n":
        raise SystemExit("Dashboard history publication differs from reviewed implementation")
    return expected


def reconstruct_root_recovery_publication(expected, sources):
    for old, new in (
        ("        ProcessRuntimeState.serviceState = state\n\n        val previousSession", "        ProcessRuntimeState.serviceState = state\n        if (state != BaseService.State.Stopped) cancelRootRecovery()\n\n        val previousSession"),
        ("        val ticket = servicePublication.begin(source) ?: return\n        cancelDashboardHistory()", "        val ticket = servicePublication.begin(source) ?: return\n        cancelRootRecovery()\n        cancelDashboardHistory()"),
        ("    private var rootRecoveryJob: Job? = null\n    private var rootRecoveryDialog: androidx.appcompat.app.AlertDialog? = null\n\n    private fun checkDetachedRootSession() {\n        if (HubConnection.serviceClass != io.nekohasekai.sagernet.bg.RootService::class.java ||\n            ProcessRuntimeState.serviceState.started || ProcessRuntimeState.serviceState == BaseService.State.Stopping ||\n            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||\n            rootRecoveryJob?.isActive == true || rootRecoveryDialog?.isShowing == true) return\n        val binder = connection.service ?: return\n        rootRecoveryJob = lifecycleScope.launch {\n            val profileId = DataStore.selectedProxy\n            val result = withContext(Dispatchers.IO) {\n                if (runCatching { binder.state }.getOrNull() != BaseService.State.Stopped.ordinal)\n                    return@withContext null\n                if (!com.niefigger.hub.bg.root.RootRuntimeLayout.base.isDirectory)\n                    return@withContext null\n                val daemon = com.niefigger.hub.bg.root.RootDaemon\n                val live = daemon.bootSession(profileId)\n                if (live != null) live.pid to true\n                else daemon.ownedSupervisorPid()?.let { it to false }\n            } ?: return@launch\n            if (connection.service !== binder ||\n                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||\n                HubConnection.serviceClass != io.nekohasekai.sagernet.bg.RootService::class.java ||\n                ProcessRuntimeState.serviceState.started || ProcessRuntimeState.serviceState == BaseService.State.Stopping ||\n                DataStore.selectedProxy != profileId) return@launch\n            if (result.second) {\n                NieFiggerHub.requestRootBootAdoption()\n            } else {\n                rootRecoveryDialog = MaterialAlertDialogBuilder(this@MainActivity)\n                    .setTitle(R.string.root_recovery_title)\n                    .setMessage(R.string.root_recovery_message)\n                    .setPositiveButton(R.string.stop) { _, _ ->\n                        NieFiggerHub.requestRootRecoveryStop(result.first)\n                    }\n                    .setNegativeButton(android.R.string.cancel, null)\n                    .show()\n            }\n        }\n    }\n\n    override fun onResume() {\n        super.onResume()\n        checkDetachedRootSession()\n    }\n\n    override fun onPostResume() {\n        super.onPostResume()\n        importResumed = true\n        pumpImports()\n    }\n\n    override fun onPause() {\n        releaseImports()\n        super.onPause()\n    }\n\n", "    private val rootRecoveryPublication = RootRecoveryPublication()\n    private var rootRecoveryJob: Job? = null\n    private var rootRecoveryDialog: androidx.appcompat.app.AlertDialog? = null\n\n    private fun rootRecoveryIdle(): Boolean =\n        !isFinishing && !isDestroyed &&\n            HubConnection.serviceClass == io.nekohasekai.sagernet.bg.RootService::class.java &&\n            !ProcessRuntimeState.serviceState.started &&\n            ProcessRuntimeState.serviceState != BaseService.State.Stopping\n\n    private fun acceptsRootRecovery(ticket: RootRecoveryPublication.Ticket): Boolean =\n        ownsConnection(connection) && rootRecoveryPublication.accepts(ticket, connection,\n            connection.service, DataStore.selectedProxy, DataStore.serviceMode, rootRecoveryIdle())\n\n    private fun cancelRootRecovery() {\n        rootRecoveryPublication.invalidate()\n        rootRecoveryJob?.cancel()\n        rootRecoveryJob = null\n        val previous = rootRecoveryDialog\n        rootRecoveryDialog = null\n        previous?.dismiss()\n    }\n\n    private fun checkDetachedRootSession() {\n        if (!rootRecoveryPublication.resumed || !rootRecoveryIdle() || !ownsConnection(connection)) return\n        val source = connection\n        val binder = source.service ?: return\n        val profileId = DataStore.selectedProxy\n        val ticket = rootRecoveryPublication.begin(source, binder, profileId, DataStore.serviceMode) ?: return\n        rootRecoveryJob = lifecycleScope.launch {\n            var retain = false\n            try {\n                val result = withContext(Dispatchers.IO) {\n                    if (runCatching { binder.state }.getOrNull() != BaseService.State.Stopped.ordinal)\n                        return@withContext null\n                    if (!com.niefigger.hub.bg.root.RootRuntimeLayout.base.isDirectory)\n                        return@withContext null\n                    val daemon = com.niefigger.hub.bg.root.RootDaemon\n                    val live = daemon.bootSession(profileId)\n                    if (live != null) live.pid to true\n                    else daemon.ownedSupervisorPid()?.let { it to false }\n                } ?: return@launch\n                if (!acceptsRootRecovery(ticket)) return@launch\n                if (result.second) {\n                    NieFiggerHub.requestRootBootAdoption()\n                } else {\n                    var confirmed = false\n                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)\n                        .setTitle(R.string.root_recovery_title)\n                        .setMessage(R.string.root_recovery_message)\n                        .setPositiveButton(R.string.stop) { _, _ ->\n                            if (acceptsRootRecovery(ticket)) {\n                                confirmed = true\n                                confirmRootRecovery(ticket, binder, result.first)\n                            }\n                        }\n                        .setNegativeButton(android.R.string.cancel, null)\n                        .create()\n                    rootRecoveryDialog = dialog\n                    dialog.setOnDismissListener {\n                        if (rootRecoveryDialog === dialog) {\n                            rootRecoveryDialog = null\n                            if (!confirmed) rootRecoveryPublication.finish(ticket)\n                        }\n                    }\n                    dialog.show()\n                    retain = true\n                }\n            } finally {\n                if (!retain) rootRecoveryPublication.finish(ticket)\n            }\n        }\n    }\n\n    private fun confirmRootRecovery(ticket: RootRecoveryPublication.Ticket, binder: IHubService, pid: Int) {\n        rootRecoveryJob = lifecycleScope.launch {\n            try {\n                val verified = withContext(Dispatchers.IO) {\n                    runCatching { binder.state }.getOrNull() == BaseService.State.Stopped.ordinal &&\n                        com.niefigger.hub.bg.root.RootDaemon.ownedSupervisorPid() == pid\n                }\n                if (!acceptsRootRecovery(ticket)) return@launch\n                if (verified) NieFiggerHub.requestRootRecoveryStop(pid)\n                else snackbar(R.string.root_cleanup_unconfirmed).show()\n            } finally {\n                rootRecoveryPublication.finish(ticket)\n            }\n        }\n    }\n\n    override fun onPostResume() {\n        super.onPostResume()\n        rootRecoveryPublication.resume()\n        checkDetachedRootSession()\n        importResumed = true\n        pumpImports()\n    }\n\n    override fun onPause() {\n        rootRecoveryPublication.pause()\n        cancelRootRecovery()\n        releaseImports()\n        super.onPause()\n    }\n\n"),
        ("        rootRecoveryJob?.cancel()\n        rootRecoveryDialog?.dismiss()\n        rootRecoveryDialog = null\n        historyPublication.stop()", "        rootRecoveryPublication.pause()\n        cancelRootRecovery()\n        historyPublication.stop()"),
        ("        releaseImports()\n        navigationPublication.close()\n        serviceConnectionClosed = true", "        releaseImports()\n        rootRecoveryPublication.pause()\n        cancelRootRecovery()\n        navigationPublication.close()\n        serviceConnectionClosed = true"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing ROOT recovery publication anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/recovery/RootRecoveryPublication.kt") != "package com.niefigger.hub.ui.recovery\n\n/** UI-only ownership of discovery and explicit recovery confirmation. */\ninternal class RootRecoveryPublication {\n    class Ticket internal constructor(\n        internal val source: Any,\n        internal val binder: Any,\n        internal val profile: Long,\n        internal val mode: String,\n    )\n\n    var resumed = false\n        private set\n    private var current: Ticket? = null\n\n    fun resume() { resumed = true }\n\n    fun pause() {\n        resumed = false\n        invalidate()\n    }\n\n    fun invalidate() { current = null }\n\n    fun begin(source: Any, binder: Any, profile: Long, mode: String): Ticket? {\n        if (!resumed || current != null) return null\n        return Ticket(source, binder, profile, mode).also { current = it }\n    }\n\n    fun accepts(ticket: Ticket, source: Any, binder: Any?, profile: Long, mode: String, idle: Boolean): Boolean =\n        resumed && current === ticket && idle && ticket.source === source &&\n            ticket.binder === binder && ticket.profile == profile && ticket.mode == mode\n\n    fun finish(ticket: Ticket): Boolean {\n        if (current !== ticket) return false\n        current = null\n        return true\n    }\n}\n":
        raise SystemExit("ROOT recovery publication differs from reviewed implementation")
    return expected


def reconstruct_group_ui_owner(expected, sources):
    for old, new in (
        ("    private val navigationPublication = MainNavigationPublication()\n", "    private val navigationPublication = MainNavigationPublication()\n    private val groupInterface by lazy { GroupInterfaceAdapter(this) }\n"),
        ("        GroupManager.userInterface = GroupInterfaceAdapter(this)", "        GroupManager.userInterface = groupInterface"),
        ("        super.onPostResume()\n        rootRecoveryPublication.resume()", "        super.onPostResume()\n        GroupManager.userInterface = groupInterface\n        groupInterface.resume()\n        rootRecoveryPublication.resume()"),
        ("    override fun onPause() {\n        rootRecoveryPublication.pause()", "    override fun onPause() {\n        groupInterface.pause()\n        rootRecoveryPublication.pause()"),
        ("    override fun onDestroy() {\n        releaseImports()", "    override fun onDestroy() {\n        groupInterface.close()\n        if (GroupManager.userInterface === groupInterface) GroupManager.userInterface = null\n        releaseImports()"),
        ("        super.onDestroy()\n        GroupManager.userInterface = null\n        DataStore.configurationStore.unregisterChangeListener(this)", "        super.onDestroy()\n        DataStore.configurationStore.unregisterChangeListener(this)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing group UI ownership anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/subscription/GroupUiPublication.kt") != "package com.niefigger.hub.ui.subscription\n\n/** Main-thread visibility epochs for subscription UI delivery. */\ninternal class GroupUiPublication {\n    class Epoch internal constructor()\n    private var current: Epoch? = null\n\n    fun resume() { current = Epoch() }\n\n    fun pause() { current = null }\n\n    fun capture(): Epoch? = current\n\n    fun accepts(epoch: Epoch): Boolean = current === epoch\n}\n":
        raise SystemExit("Group UI publication differs from reviewed implementation")
    return expected


def reconstruct_main_preference_publication(expected, sources):
    for old, new in (
        ("    private val navigationPublication = MainNavigationPublication()\n", "    private val navigationPublication = MainNavigationPublication()\n    private val preferencePublication = MainPreferencePublication()\n    private var reloadNotice: Snackbar? = null\n"),
        ("        val show = MainNavigationPresentation.showBottomBar(\n            configuration = fragment is ConfigurationFragment,", "        refreshBottomBar(fragment)\n    }\n\n    private fun refreshBottomBar(fragment: ToolbarFragment) {\n        val show = MainNavigationPresentation.showBottomBar(\n            configuration = fragment is ConfigurationFragment,"),
        ("        if (state != BaseService.State.Stopped) cancelRootRecovery()\n", "        if (state != BaseService.State.Stopped) cancelRootRecovery()\n        if (!state.canStop) clearReloadNotice()\n"),
        ("        servicePublication.attach(source)\n        source.connect(this, object : HubConnection.Callback {", "        servicePublication.attach(source)\n        preferencePublication.noteBinding(DataStore.serviceMode)\n        source.connect(this, object : HubConnection.Callback {"),
        ("    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        when (key) {\n            Key.SERVICE_MODE -> runOnUiThread { onBinderDied() }\n            Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {\n                if (ProcessRuntimeState.serviceState.canStop) {\n                    snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {\n                        NieFiggerHub.reloadService()\n                    }.show()\n                }\n            }\n        }\n    }\n\n", "    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {\n        if (store !== DataStore.configurationStore) return\n        runOnUiThread {\n            if (serviceConnectionClosed || isFinishing || isDestroyed) return@runOnUiThread\n            when (key) {\n                Key.SERVICE_MODE -> reconcileServiceMode()\n                Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {\n                    if (ProcessRuntimeState.serviceState.canStop) {\n                        preferencePublication.requestReload()\n                        showReloadNotice()\n                    }\n                }\n                Key.ENABLE_CLASH_API -> refreshNavMenu(DataStore.enableClashAPI)\n                Key.SHOW_BOTTOM_BAR -> refreshCurrentBottomBar()\n            }\n        }\n    }\n\n    private fun reconcileServiceMode() {\n        if (preferencePublication.needsBinding(DataStore.serviceMode)) onBinderDied()\n    }\n\n    private fun refreshCurrentBottomBar() {\n        if (!navigationPublication.hasPending) {\n            (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment)\n                ?.let(::refreshBottomBar)\n        }\n    }\n\n    private fun dismissReloadNotice() {\n        reloadNotice?.dismiss()\n        reloadNotice = null\n    }\n\n    private fun clearReloadNotice() {\n        preferencePublication.clearReload()\n        dismissReloadNotice()\n    }\n\n    private fun showReloadNotice() {\n        if (!ProcessRuntimeState.serviceState.canStop) {\n            clearReloadNotice()\n            return\n        }\n        val ticket = preferencePublication.takeReload() ?: return\n        dismissReloadNotice()\n        val source = connection\n        val mode = DataStore.serviceMode\n        reloadNotice = snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {\n            if (preferencePublication.consumeReload(ticket) && ownsConnection(source) &&\n                !isFinishing && DataStore.serviceMode == mode && ProcessRuntimeState.serviceState.canStop) {\n                NieFiggerHub.reloadService()\n            }\n        }.also { it.show() }\n    }\n\n"),
        ("        super.onPostResume()\n        GroupManager.userInterface = groupInterface", "        super.onPostResume()\n        preferencePublication.resume()\n        reconcileServiceMode()\n        refreshNavMenu(DataStore.enableClashAPI)\n        refreshCurrentBottomBar()\n        showReloadNotice()\n        GroupManager.userInterface = groupInterface"),
        ("    override fun onPause() {\n        groupInterface.pause()", "    override fun onPause() {\n        preferencePublication.pause()\n        dismissReloadNotice()\n        groupInterface.pause()"),
        ("    override fun onDestroy() {\n        groupInterface.close()", "    override fun onDestroy() {\n        preferencePublication.close()\n        dismissReloadNotice()\n        groupInterface.close()"),
        ("        serviceConnectionClosed = true\n        servicePublication.close()", "        serviceConnectionClosed = true\n        DataStore.configurationStore.unregisterChangeListener(this)\n        servicePublication.close()"),
        ("        super.onDestroy()\n        DataStore.configurationStore.unregisterChangeListener(this)\n        connection.disconnect(this)", "        super.onDestroy()\n        connection.disconnect(this)"),
    ):
        if expected.count(old) != 1:
            raise SystemExit("Missing MainActivity preference publication anchor")
        expected = expected.replace(old, new, 1)
    if sources.get("app/src/main/java/com/niefigger/hub/ui/preferences/MainPreferencePublication.kt") != "package com.niefigger.hub.ui.preferences\n\n/** Main-thread preference UI admission. Reload is always explicitly confirmed. */\ninternal class MainPreferencePublication {\n    class Ticket internal constructor()\n    private var resumed = false\n    private var closed = false\n    private var pending = false\n    private var current: Ticket? = null\n    private var boundMode: String? = null\n\n    fun noteBinding(mode: String) { boundMode = mode }\n\n    fun needsBinding(mode: String): Boolean = !closed && boundMode != mode\n\n    fun resume() { if (!closed) resumed = true }\n\n    fun pause() {\n        resumed = false\n        current = null\n    }\n\n    fun close() {\n        pause()\n        clearReload()\n        closed = true\n    }\n\n    fun requestReload() {\n        if (!closed) {\n            pending = true\n            current = null\n        }\n    }\n\n    fun takeReload(): Ticket? {\n        if (closed || !resumed || !pending) return null\n        pending = false\n        return Ticket().also { current = it }\n    }\n\n    fun consumeReload(ticket: Ticket): Boolean {\n        if (closed || !resumed || current !== ticket) return false\n        current = null\n        return true\n    }\n\n    fun clearReload() {\n        pending = false\n        current = null\n    }\n}\n":
        raise SystemExit("Main preference publication differs from reviewed implementation")
    return expected


def reconstruct_main_import_suspend_signature(expected):
    old = "    private fun prepareImport(request: MainImportInbox.Request): PreparedImport? {"
    if expected.count(old) != 1:
        raise SystemExit("Missing import suspend signature anchor")
    return expected.replace(old, "    private suspend fun prepareImport(request: MainImportInbox.Request): PreparedImport? {", 1)


def verify_navigation_file_layout(sources):
    # The tested checkpoint remains the source of truth for moved file bodies.
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/MainNavigationPublication.kt", "app/src/main/java/com/niefigger/hub/ui/navigation/MainNavigationPublication.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/MainNavigationPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/navigation/MainNavigationPublicationTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/MainNavigationPresentation.kt", "app/src/main/java/com/niefigger/hub/ui/navigation/MainNavigationPresentation.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/MainNavigationPresentationTest.kt", "app/src/test/java/com/niefigger/hub/ui/navigation/MainNavigationPresentationTest.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old navigation path still exists: " + old)
        original = git("show", checkpoint + ":" + old)
        expected = original.replace("package com.niefigger.hub.ui\n",
                                    "package com.niefigger.hub.ui.navigation\n", 1)
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Navigation relocation changed reviewed content: " + new)
    print("Navigation layout verified: two policies and two tests moved without logic changes")


def verify_main_activity_file_layout():
    # Keep the signed and device-tested checkpoint as the exact relocation baseline.
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    for old, new, package in (
        ("app/src/main/java/com/niefigger/hub/ui/MainImportInbox.kt", "app/src/main/java/com/niefigger/hub/ui/importing/MainImportInbox.kt", "com.niefigger.hub.ui.importing"),
        ("app/src/test/java/com/niefigger/hub/ui/MainImportInboxTest.kt", "app/src/test/java/com/niefigger/hub/ui/importing/MainImportInboxTest.kt", "com.niefigger.hub.ui.importing"),
        ("app/src/main/java/com/niefigger/hub/ui/MainImportResultPublication.kt", "app/src/main/java/com/niefigger/hub/ui/importing/MainImportResultPublication.kt", "com.niefigger.hub.ui.importing"),
        ("app/src/test/java/com/niefigger/hub/ui/MainImportResultPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/importing/MainImportResultPublicationTest.kt", "com.niefigger.hub.ui.importing"),
        ("app/src/main/java/com/niefigger/hub/ui/MainImportViewModel.kt", "app/src/main/java/com/niefigger/hub/ui/importing/MainImportViewModel.kt", "com.niefigger.hub.ui.importing"),
        ("app/src/main/java/com/niefigger/hub/ui/MainServicePublication.kt", "app/src/main/java/com/niefigger/hub/ui/connection/MainServicePublication.kt", "com.niefigger.hub.ui.connection"),
        ("app/src/test/java/com/niefigger/hub/ui/MainServicePublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/connection/MainServicePublicationTest.kt", "com.niefigger.hub.ui.connection"),
        ("app/src/main/java/com/niefigger/hub/ui/MainPreferencePublication.kt", "app/src/main/java/com/niefigger/hub/ui/preferences/MainPreferencePublication.kt", "com.niefigger.hub.ui.preferences"),
        ("app/src/test/java/com/niefigger/hub/ui/MainPreferencePublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/preferences/MainPreferencePublicationTest.kt", "com.niefigger.hub.ui.preferences"),
        ("app/src/main/java/com/niefigger/hub/ui/RootRecoveryPublication.kt", "app/src/main/java/com/niefigger/hub/ui/recovery/RootRecoveryPublication.kt", "com.niefigger.hub.ui.recovery"),
        ("app/src/test/java/com/niefigger/hub/ui/RootRecoveryPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/recovery/RootRecoveryPublicationTest.kt", "com.niefigger.hub.ui.recovery"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old MainActivity policy path still exists: " + old)
        original = git("show", checkpoint + ":" + old)
        expected = original.replace("package com.niefigger.hub.ui\n", "package " + package + "\n", 1)
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("MainActivity policy relocation changed reviewed content: " + new)
    print("MainActivity layout verified: six internal classes and five test files moved without logic changes")


def verify_dashboard_policy_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    host = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/DashboardHistoryPublication.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardHistoryPublication.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DashboardHistoryPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardHistoryPublicationTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardConnectionPolicy.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardConnectionPolicy.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DashboardConnectionPolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardConnectionPolicyTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardRulePolicy.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardRulePolicy.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DashboardRulePolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardRulePolicyTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/ChainStatisticsPollingPolicy.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/ChainStatisticsPollingPolicy.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/ChainStatisticsPollingPolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/ChainStatisticsPollingPolicyTest.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old Dashboard policy path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.dashboard\n", 1)
        if old.endswith("/ChainStatisticsPollingPolicyTest.kt"):
            expected = expected.replace("import com.niefigger.hub.ui.ChainStatisticsPollingPolicy.Outcome", "import com.niefigger.hub.ui.dashboard.ChainStatisticsPollingPolicy.Outcome", 1)
        expected = apply_reviewed_dashboard_srs_changes(expected, new.split("/java/com/niefigger/hub/", 1)[1])
        if not (ROOT / new).is_file() or not source_matches((ROOT / new).read_text(encoding="utf-8"), expected, new):
            raise SystemExit("Dashboard policy relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Dashboard policy trigger differs: " + new)
        if "DashboardHistoryPublication" not in new:
            if new.split("/java/", 1)[1] not in host or old.split("/java/", 1)[1] in host:
                raise SystemExit("Dashboard host source registration differs: " + new)
            if new.endswith("Test.kt"):
                name = new.rsplit("/", 1)[1].removesuffix(".kt")
                if "com.niefigger.hub.ui.dashboard." + name not in host or "com.niefigger.hub.ui." + name in host:
                    raise SystemExit("Dashboard host test filter differs: " + name)
    for name, policy in (
        ("DashboardLiveTab", "DashboardConnectionPolicy"),
        ("DashboardRulesTab", "DashboardRulePolicy"),
        ("DashboardChainStatistics", "ChainStatisticsPollingPolicy"),
    ):
        old = SOURCE + "ui/" + name + ".kt"
        path = SOURCE + "ui/dashboard/" + name + ".kt"
        previous = git("show", "abb35433985209cede756c899238e4d4c41f8b0d:" + old)
        expected_previous = git("show", "72b807659e2a732659d68b55844e6c1b4b6bc1c2:" + old).replace("package com.niefigger.hub.ui\n\n", "package com.niefigger.hub.ui\n\nimport com.niefigger.hub.ui.dashboard." + policy + "\n", 1)
        if previous != expected_previous:
            raise SystemExit("Historical Dashboard policy consumer changed beyond import: " + old)
        expected = previous.replace("import com.niefigger.hub.ui.dashboard." + policy + "\n", "", 1).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.dashboard\n", 1)
        expected = apply_reviewed_dashboard_srs_changes(expected, path.removeprefix(SOURCE))
        if (ROOT / old).exists() or (ROOT / path).read_text(encoding="utf-8") != expected:
            raise SystemExit("Dashboard policy consumer changed beyond relocation: " + path)
    print("Dashboard policy layout verified: four policies and four test files; host and trigger registration retained")


def verify_dashboard_presentation_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/DashboardSessionCache.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardSessionCache.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DashboardSessionCacheTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardSessionCacheTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardTabState.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardTabState.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DashboardTabStateTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardTabStateTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardProxyPolicy.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardProxyPolicy.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DashboardProxyPolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardProxyPolicyTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardLiveTab.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardLiveTab.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardProxiesTab.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardProxiesTab.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardRulesTab.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardRulesTab.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardChainStatistics.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardChainStatistics.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DashboardBrandIcon.kt", "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardBrandIcon.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old Dashboard presentation path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.dashboard\n", 1)
        expected = apply_reviewed_dashboard_srs_changes(expected, new.split("/java/com/niefigger/hub/", 1)[1])
        actual = historical_working_source(new, (ROOT / new).read_text(encoding="utf-8")) if (ROOT / new).is_file() else None
        if not source_matches(actual, expected, new):
            raise SystemExit("Dashboard presentation relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Dashboard presentation trigger differs: " + new)
    print("Dashboard presentation layout verified: eight sources and three test files; tested bodies unchanged")


def verify_assets_file_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/AssetListPublication.kt", "app/src/main/java/com/niefigger/hub/ui/assets/AssetListPublication.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/AssetListPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/assets/AssetListPublicationTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/AssetOperationAdmission.kt", "app/src/main/java/com/niefigger/hub/ui/assets/AssetOperationAdmission.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/AssetOperationAdmissionTest.kt", "app/src/test/java/com/niefigger/hub/ui/assets/AssetOperationAdmissionTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/OnlineSrsPicker.kt", "app/src/main/java/com/niefigger/hub/ui/assets/OnlineSrsPicker.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old Assets policy/picker path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.assets\n", 1)
        if old.endswith("/OnlineSrsPicker.kt"):
            expected = expected.replace("import com.niefigger.hub.fmt.SrsSourcePolicy\n", "import com.niefigger.hub.fmt.SrsSourcePolicy\nimport com.niefigger.hub.ui.ThemedActivity\n", 1)
        expected = apply_reviewed_dashboard_srs_changes(expected, new.split("/java/com/niefigger/hub/", 1)[1])
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Assets relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Assets relocation trigger differs: " + new)
    route = "app/src/main/java/com/niefigger/hub/ui/RouteSettingsActivity.kt"
    expected = git("show", checkpoint + ":" + route).replace("import com.niefigger.hub.ui.EditConfigPreference\n", "import com.niefigger.hub.ui.EditConfigPreference\nimport com.niefigger.hub.ui.assets.OnlineSrsPicker\n", 1)
    expected = apply_coroutine_ui_imports(expected, "ui/RouteSettingsActivity.kt")
    expected = apply_logging_ui_d1(expected, "ui/RouteSettingsActivity.kt")
    expected = apply_logging_wildcard_d4(expected, "ui/RouteSettingsActivity.kt")
    expected = apply_logging_final_d5(expected, "ui/RouteSettingsActivity.kt")
    expected = apply_reviewed_dashboard_srs_changes(apply_utils_caller(expected, route), route.removeprefix(SOURCE))
    current = historical_working_source(route, (ROOT / route).read_text(encoding="utf-8"))
    if current != expected or "- " + route not in workflow:
        raise SystemExit("Route settings SRS picker consumer changed beyond import")
    print("Assets layout verified: three sources and two tests; shared SRS picker and provider labels unchanged")


def verify_dns_editor_file_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/DnsRuleEditorState.kt", "app/src/main/java/com/niefigger/hub/ui/dns/DnsRuleEditorState.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DnsRuleEditorStateTest.kt", "app/src/test/java/com/niefigger/hub/ui/dns/DnsRuleEditorStateTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/DnsRuleEditorSession.kt", "app/src/main/java/com/niefigger/hub/ui/dns/DnsRuleEditorSession.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/DnsRuleEditorSessionTest.kt", "app/src/test/java/com/niefigger/hub/ui/dns/DnsRuleEditorSessionTest.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old DNS editor path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.dns\n", 1)
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("DNS editor relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("DNS editor relocation trigger differs: " + new)
    print("DNS editor layout verified: two sources and two test files; session and drafts unchanged")


def verify_backup_ui_file_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/BackupExportState.kt", "app/src/main/java/com/niefigger/hub/ui/backup/BackupExportState.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/BackupExportStateTest.kt", "app/src/test/java/com/niefigger/hub/ui/backup/BackupExportStateTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/BackupImportState.kt", "app/src/main/java/com/niefigger/hub/ui/backup/BackupImportState.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/BackupImportStateTest.kt", "app/src/test/java/com/niefigger/hub/ui/backup/BackupImportStateTest.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old Backup UI state path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.backup\n", 1)
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Backup UI relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Backup UI relocation trigger differs: " + new)
    print("Backup UI layout verified: two sources and two test files; import/export state unchanged")


def verify_service_control_ui_file_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ui/ServiceControlPublication.kt", "app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlPublication.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/ServiceControlPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/servicecontrol/ServiceControlPublicationTest.kt"),
        ("app/src/main/java/com/niefigger/hub/ui/ServiceControlFieldEdit.kt", "app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlFieldEdit.kt"),
        ("app/src/test/java/com/niefigger/hub/ui/ServiceControlFieldEditTest.kt", "app/src/test/java/com/niefigger/hub/ui/servicecontrol/ServiceControlFieldEditTest.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old Service Control UI path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.servicecontrol\n", 1)
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Service Control UI relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Service Control UI relocation trigger differs: " + new)
    print("Service Control UI layout verified: two sources and two test files; publication and field admission unchanged")


def verify_profile_list_file_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new, package in (
        ("app/src/main/java/com/niefigger/hub/ui/DragCommitQueue.kt", "app/src/main/java/com/niefigger/hub/ui/reorder/DragCommitQueue.kt", "com.niefigger.hub.ui.reorder"),
        ("app/src/test/java/com/niefigger/hub/ui/DragCommitQueueTest.kt", "app/src/test/java/com/niefigger/hub/ui/reorder/DragCommitQueueTest.kt", "com.niefigger.hub.ui.reorder"),
        ("app/src/main/java/com/niefigger/hub/ui/DragOrderPolicy.kt", "app/src/main/java/com/niefigger/hub/ui/reorder/DragOrderPolicy.kt", "com.niefigger.hub.ui.reorder"),
        ("app/src/test/java/com/niefigger/hub/ui/DragOrderPolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/reorder/DragOrderPolicyTest.kt", "com.niefigger.hub.ui.reorder"),
        ("app/src/main/java/com/niefigger/hub/ui/GroupPagerSelectionPolicy.kt", "app/src/main/java/com/niefigger/hub/ui/profile/list/GroupPagerSelectionPolicy.kt", "com.niefigger.hub.ui.profile.list"),
        ("app/src/test/java/com/niefigger/hub/ui/GroupPagerSelectionPolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/profile/list/GroupPagerSelectionPolicyTest.kt", "com.niefigger.hub.ui.profile.list"),
        ("app/src/main/java/com/niefigger/hub/ui/ProfileListPresentationPolicy.kt", "app/src/main/java/com/niefigger/hub/ui/profile/list/ProfileListPresentationPolicy.kt", "com.niefigger.hub.ui.profile.list"),
        ("app/src/test/java/com/niefigger/hub/ui/ProfileListPresentationPolicyTest.kt", "app/src/test/java/com/niefigger/hub/ui/profile/list/ProfileListPresentationPolicyTest.kt", "com.niefigger.hub.ui.profile.list"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old profile/group list helper path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package " + package + "\n", 1)
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Profile/group list relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Profile/group list relocation trigger differs: " + new)
    print("Profile/group list layout verified: four sources and four test files; selection and reorder unchanged")


def verify_profile_testing_subscription_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new, package in (
        ("app/src/main/java/com/niefigger/hub/ui/LegacyPingResults.kt", "app/src/main/java/com/niefigger/hub/ui/profile/testing/LegacyPingResults.kt", "com.niefigger.hub.ui.profile.testing"),
        ("app/src/test/java/com/niefigger/hub/ui/LegacyPingResultsTest.kt", "app/src/test/java/com/niefigger/hub/ui/profile/testing/LegacyPingResultsTest.kt", "com.niefigger.hub.ui.profile.testing"),
        ("app/src/main/java/com/niefigger/hub/ui/UrlTestBatch.kt", "app/src/main/java/com/niefigger/hub/ui/profile/testing/UrlTestBatch.kt", "com.niefigger.hub.ui.profile.testing"),
        ("app/src/test/java/com/niefigger/hub/ui/UrlTestBatchTest.kt", "app/src/test/java/com/niefigger/hub/ui/profile/testing/UrlTestBatchTest.kt", "com.niefigger.hub.ui.profile.testing"),
        ("app/src/main/java/com/niefigger/hub/ui/GroupUiPublication.kt", "app/src/main/java/com/niefigger/hub/ui/subscription/GroupUiPublication.kt", "com.niefigger.hub.ui.subscription"),
        ("app/src/test/java/com/niefigger/hub/ui/GroupUiPublicationTest.kt", "app/src/test/java/com/niefigger/hub/ui/subscription/GroupUiPublicationTest.kt", "com.niefigger.hub.ui.subscription"),
        ("app/src/main/java/com/niefigger/hub/ui/GroupInterfaceAdapter.kt", "app/src/main/java/com/niefigger/hub/ui/subscription/GroupInterfaceAdapter.kt", "com.niefigger.hub.ui.subscription"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old profile testing/subscription helper path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package " + package + "\n", 1)
        if old.endswith("/GroupInterfaceAdapter.kt"):
            expected = expected.replace("import com.niefigger.hub.database.ProxyGroup\n", "import com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.ui.ThemedActivity\n", 1)
        # Compare the relocated sources after reversing only exact reviewed
        # maintenance outputs (including the Auto Select URL-test skip).
        actual = historical_working_source(new, (ROOT / new).read_text(encoding="utf-8")) if (ROOT / new).is_file() else None
        if not source_matches(actual, expected, new):
            raise SystemExit("Profile testing/subscription relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Profile testing/subscription relocation trigger differs: " + new)
    print("Profile testing/subscription layout verified: four sources and three test files; behavior unchanged")


def verify_remaining_ui_helper_layout():
    checkpoint = "98af2960788f494923703b4f32860981cbec4ed3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for old, new, package in (
        ("app/src/main/java/com/niefigger/hub/ui/ServiceControlSnapshot.kt", "app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlSnapshot.kt", "com.niefigger.hub.ui.servicecontrol"),
        ("app/src/test/java/com/niefigger/hub/ui/ServiceControlSnapshotTest.kt", "app/src/test/java/com/niefigger/hub/ui/servicecontrol/ServiceControlSnapshotTest.kt", "com.niefigger.hub.ui.servicecontrol"),
        ("app/src/main/java/com/niefigger/hub/ui/ConnectionTestNotification.kt", "app/src/main/java/com/niefigger/hub/ui/profile/testing/ConnectionTestNotification.kt", "com.niefigger.hub.ui.profile.testing"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old UI helper path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ui\n", "package " + package + "\n", 1)
        expected = apply_logging_ui_d1(expected, new.removeprefix(SOURCE))
        if not (ROOT / new).is_file() or (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Remaining UI helper relocation changed reviewed content: " + new)
        if "- " + new not in workflow or "- " + old in workflow:
            raise SystemExit("Remaining UI helper relocation trigger differs: " + new)
    print("Remaining UI helper layout verified: two sources and one test file; snapshot and notification unchanged")


def reconstruct_backup_ui_layout(expected, sources):
    expected = reconstruct_backup_export_state(expected, sources)
    expected = reconstruct_backup_import_state(expected, sources)
    anchor = "import com.niefigger.hub.ui.compose.HubTopAppBar\n"
    if expected.count(anchor) != 1:
        raise SystemExit("Missing Backup Fragment imports anchor")
    expected = expected.replace(anchor, anchor + "import com.niefigger.hub.ui.backup.BackupExportState\nimport com.niefigger.hub.ui.backup.BackupImportState\n", 1)
    return expected


def verify_ui_entry_checkpoint(sources):
    """12.10a reviewed entry sources; replace each freeze with exact extraction checks."""
    ref = "031ea4ddfdfc3a7c3de7cb3edb167e8099d8900a"
    paths = (
        "ui/compose/ConnectionViewModel.kt",
        "ui/compose/DrawerViewModel.kt",
        "ui/compose/SettingsViewModel.kt",
        "ui/compose/ProfileUiState.kt",
        "ui/MainActivity.kt",
        "ui/GroupInterfaceAdapter.kt",
        "ui/compose/HubDrawer.kt",
        "ui/DashboardFragment.kt",
        "ui/NativeSettingsFragment.kt",
        "ui/ConfigurationFragment.kt",
        "ui/GroupFragment.kt",
        "ui/RouteFragment.kt",
        "ui/profile/ProfileSettingsActivity.kt",
        "ui/AssetsActivity.kt",
        "ui/DnsRulesActivity.kt",
        "ui/ServiceControlActivity.kt",
        "ui/BackupFragment.kt",
    )
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in paths:
        path = SOURCE + relative
        expected = git("show", ref + ":" + path)
        if relative == "ui/compose/ConnectionViewModel.kt":
            expected = reconstruct_connection_reducer(expected, sources)
            if expected.count("com.niefigger.hub.ui.DashboardSessionCache()") != 1:
                raise SystemExit("Missing Dashboard ViewModel relocation anchor: DashboardSessionCache")
            expected = expected.replace("com.niefigger.hub.ui.DashboardSessionCache()", "com.niefigger.hub.ui.dashboard.DashboardSessionCache()", 1)
            if expected.count("com.niefigger.hub.ui.DashboardTabState()") != 1:
                raise SystemExit("Missing Dashboard ViewModel relocation anchor: DashboardTabState")
            expected = expected.replace("com.niefigger.hub.ui.DashboardTabState()", "com.niefigger.hub.ui.dashboard.DashboardTabState()", 1)
        elif relative == "ui/compose/SettingsViewModel.kt":
            expected = reconstruct_settings_visibility(expected, sources)
        elif relative == "ui/MainActivity.kt":
            expected = reconstruct_main_navigation(expected, sources)
            expected = reconstruct_main_navigation_presentation(expected, sources)
            expected = reconstruct_main_import_inbox(expected, sources)
            expected = reconstruct_main_import_resume_owner(expected)
            expected = reconstruct_main_import_result_publication(expected, sources)
            expected = reconstruct_main_service_publication(expected, sources)
            expected = reconstruct_dashboard_history_publication(expected, sources)
            expected = reconstruct_root_recovery_publication(expected, sources)
            expected = reconstruct_group_ui_owner(expected, sources)
            expected = reconstruct_main_preference_publication(expected, sources)
            expected = reconstruct_main_import_suspend_signature(expected)
            anchor = "import com.niefigger.hub.utils.Util\n"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing navigation imports anchor")
            expected = expected.replace(anchor, "import com.niefigger.hub.utils.Util\nimport com.niefigger.hub.ui.navigation.MainNavigationPublication\nimport com.niefigger.hub.ui.navigation.MainNavigationPresentation\nimport com.niefigger.hub.ui.importing.MainImportInbox\nimport com.niefigger.hub.ui.importing.MainImportResultPublication\nimport com.niefigger.hub.ui.importing.MainImportViewModel\nimport com.niefigger.hub.ui.connection.MainServicePublication\nimport com.niefigger.hub.ui.preferences.MainPreferencePublication\nimport com.niefigger.hub.ui.recovery.RootRecoveryPublication\nimport com.niefigger.hub.ui.dashboard.DashboardHistoryPublication\nimport com.niefigger.hub.ui.subscription.GroupInterfaceAdapter\n", 1)
        elif relative == "ui/DashboardFragment.kt":
            anchor = "import com.niefigger.hub.ui.compose.*\n"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing Dashboard Fragment imports anchor")
            expected = expected.replace(anchor, anchor + "import com.niefigger.hub.ui.dashboard.DashboardChainStatistics\nimport com.niefigger.hub.ui.dashboard.DashboardLiveProxies\nimport com.niefigger.hub.ui.dashboard.DashboardLiveRules\nimport com.niefigger.hub.ui.dashboard.DashboardLiveTab\nimport com.niefigger.hub.ui.dashboard.DashboardTabState\nimport com.niefigger.hub.ui.dashboard.rememberDashboardOverviewScroll\n", 1)
        elif relative == "ui/GroupInterfaceAdapter.kt":
            if expected != "package com.niefigger.hub.ui\n\nimport com.google.android.material.dialog.MaterialAlertDialogBuilder\nimport com.niefigger.hub.R\nimport com.niefigger.hub.database.GroupManager\nimport com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.ktx.onMainDispatcher\nimport com.niefigger.hub.ktx.runOnMainDispatcher\nimport kotlinx.coroutines.delay\nimport kotlin.coroutines.resume\nimport kotlin.coroutines.suspendCoroutine\n\nclass GroupInterfaceAdapter(val context: ThemedActivity) : GroupManager.Interface {\n\n    override suspend fun confirm(message: String): Boolean {\n        return suspendCoroutine {\n            runOnMainDispatcher {\n                MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)\n                    .setMessage(message)\n                    .setPositiveButton(R.string.yes) { _, _ -> it.resume(true) }\n                    .setNegativeButton(R.string.no) { _, _ -> it.resume(false) }\n                    .setOnCancelListener { _ -> it.resume(false) }\n                    .show()\n            }\n        }\n    }\n\n    override suspend fun onUpdateSuccess(\n        group: ProxyGroup,\n        changed: Int,\n        added: List<String>,\n        updated: Map<String, String>,\n        deleted: List<String>,\n        duplicate: List<String>,\n        byUser: Boolean\n    ) {\n        if (changed == 0 && duplicate.isEmpty()) {\n            if (byUser) context.snackbar(\n                    context.getString(\n                            R.string.group_no_difference, group.displayName()\n                    )\n            ).show()\n        } else {\n            context.snackbar(context.getString(R.string.group_updated, group.name, changed)).show()\n\n            var status = \"\"\n            if (added.isNotEmpty()) {\n                status += context.getString(\n                        R.string.group_added, added.joinToString(\"\\n\", postfix = \"\\n\\n\")\n                )\n            }\n            if (updated.isNotEmpty()) {\n                status += context.getString(R.string.group_changed,\n                        updated.map { it }.joinToString(\"\\n\", postfix = \"\\n\\n\") {\n                            if (it.key == it.value) it.key else \"${it.key} => ${it.value}\"\n                        })\n            }\n            if (deleted.isNotEmpty()) {\n                status += context.getString(\n                        R.string.group_deleted, deleted.joinToString(\"\\n\", postfix = \"\\n\\n\")\n                )\n            }\n            if (duplicate.isNotEmpty()) {\n                status += context.getString(\n                        R.string.group_duplicate, duplicate.joinToString(\"\\n\", postfix = \"\\n\\n\")\n                )\n            }\n\n            onMainDispatcher {\n                delay(1000L)\n\n                MaterialAlertDialogBuilder(context).setTitle(\n                        context.getString(\n                                R.string.group_diff, group.displayName()\n                        )\n                ).setMessage(status.trim()).setPositiveButton(android.R.string.ok, null).show()\n            }\n\n        }\n\n    }\n\n    override suspend fun onUpdateFailure(group: ProxyGroup, message: String) {\n        onMainDispatcher {\n            context.snackbar(message).show()\n        }\n    }\n\n    override suspend fun alert(message: String) {\n        return suspendCoroutine {\n            runOnMainDispatcher {\n                MaterialAlertDialogBuilder(context).setTitle(R.string.ooc_warning)\n                    .setMessage(message)\n                    .setPositiveButton(android.R.string.ok) { _, _ -> it.resume(Unit) }\n                    .setOnCancelListener { _ -> it.resume(Unit) }\n                    .show()\n            }\n        }\n    }\n\n}":
                raise SystemExit("Historical subscription adapter differs")
            expected = "package com.niefigger.hub.ui\n\nimport androidx.appcompat.app.AlertDialog\nimport com.google.android.material.dialog.MaterialAlertDialogBuilder\nimport com.niefigger.hub.R\nimport com.niefigger.hub.database.GroupManager\nimport com.niefigger.hub.database.ProxyGroup\nimport kotlinx.coroutines.CompletableDeferred\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.NonCancellable\nimport kotlinx.coroutines.delay\nimport kotlinx.coroutines.withContext\nimport java.lang.ref.WeakReference\n\nclass GroupInterfaceAdapter(context: ThemedActivity) : GroupManager.Interface {\n    private val activity = WeakReference(context)\n    private val publication = GroupUiPublication()\n    private val dialogs = linkedSetOf<AlertDialog>()\n\n    fun resume() { publication.resume() }\n\n    fun pause() {\n        publication.pause()\n        val previous = dialogs.toList()\n        dialogs.clear()\n        previous.forEach { it.dismiss() }\n    }\n\n    fun close() {\n        pause()\n        activity.clear()\n    }\n\n    private fun current(epoch: GroupUiPublication.Epoch): ThemedActivity? =\n        activity.get()?.takeIf {\n            publication.accepts(epoch) && GroupManager.userInterface === this &&\n                !it.isFinishing && !it.isDestroyed\n        }\n\n    private fun show(dialog: AlertDialog, onDismiss: () -> Unit = {}) {\n        dialogs.add(dialog)\n        dialog.setOnDismissListener {\n            dialogs.remove(dialog)\n            onDismiss()\n        }\n        try {\n            dialog.show()\n        } catch (e: Exception) {\n            dialogs.remove(dialog)\n            throw e\n        }\n    }\n\n    private suspend fun awaitDialog(\n        epoch: GroupUiPublication.Epoch,\n        build: (ThemedActivity, CompletableDeferred<Boolean>) -> AlertDialog,\n    ): Boolean {\n        val context = current(epoch) ?: return false\n        val answer = CompletableDeferred<Boolean>()\n        val dialog = build(context, answer)\n        try {\n            show(dialog) { answer.complete(false) }\n            return answer.await() && current(epoch) != null\n        } finally {\n            withContext(NonCancellable + Dispatchers.Main.immediate) {\n                dialogs.remove(dialog)\n                dialog.dismiss()\n            }\n        }\n    }\n\n    override suspend fun confirm(message: String): Boolean = withContext(Dispatchers.Main.immediate) {\n        val epoch = publication.capture() ?: return@withContext false\n        awaitDialog(epoch) { context, answer ->\n            MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)\n                .setMessage(message)\n                .setPositiveButton(R.string.yes) { _, _ -> answer.complete(true) }\n                .setNegativeButton(R.string.no) { _, _ -> answer.complete(false) }\n                .create()\n        }\n    }\n\n    override suspend fun onUpdateSuccess(\n        group: ProxyGroup,\n        changed: Int,\n        added: List<String>,\n        updated: Map<String, String>,\n        deleted: List<String>,\n        duplicate: List<String>,\n        byUser: Boolean\n    ) = withContext(Dispatchers.Main.immediate) {\n        val epoch = publication.capture() ?: return@withContext\n        val status = publishUpdateSummary(epoch, group, changed, added, updated, deleted, duplicate, byUser)\n            ?: return@withContext\n        delay(1000L)\n        val context = current(epoch) ?: return@withContext\n        show(MaterialAlertDialogBuilder(context)\n            .setTitle(context.getString(R.string.group_diff, group.displayName()))\n            .setMessage(status.trim()).setPositiveButton(android.R.string.ok, null).create())\n    }\n\n    private fun publishUpdateSummary(\n        epoch: GroupUiPublication.Epoch,\n        group: ProxyGroup,\n        changed: Int,\n        added: List<String>,\n        updated: Map<String, String>,\n        deleted: List<String>,\n        duplicate: List<String>,\n        byUser: Boolean,\n    ): String? {\n        val context = current(epoch) ?: return null\n        if (changed == 0 && duplicate.isEmpty()) {\n            if (byUser) context.snackbar(context.getString(R.string.group_no_difference, group.displayName())).show()\n            return null\n        }\n\n        context.snackbar(context.getString(R.string.group_updated, group.name, changed)).show()\n        var status = \"\"\n        if (added.isNotEmpty()) {\n            status += context.getString(R.string.group_added, added.joinToString(\"\\n\", postfix = \"\\n\\n\"))\n        }\n        if (updated.isNotEmpty()) {\n            status += context.getString(R.string.group_changed,\n                updated.map { it }.joinToString(\"\\n\", postfix = \"\\n\\n\") {\n                    if (it.key == it.value) it.key else \"${it.key} => ${it.value}\"\n                })\n        }\n        if (deleted.isNotEmpty()) {\n            status += context.getString(R.string.group_deleted, deleted.joinToString(\"\\n\", postfix = \"\\n\\n\"))\n        }\n        if (duplicate.isNotEmpty()) {\n            status += context.getString(R.string.group_duplicate, duplicate.joinToString(\"\\n\", postfix = \"\\n\\n\"))\n        }\n        return status\n    }\n\n    override suspend fun onUpdateFailure(group: ProxyGroup, message: String) = withContext(Dispatchers.Main.immediate) {\n        publication.capture()?.let { current(it)?.snackbar(message)?.show() }\n        Unit\n    }\n\n    override suspend fun alert(message: String) = withContext(Dispatchers.Main.immediate) {\n        val epoch = publication.capture() ?: return@withContext\n        awaitDialog(epoch) { context, answer ->\n            MaterialAlertDialogBuilder(context).setTitle(R.string.ooc_warning)\n                .setMessage(message)\n                .setPositiveButton(android.R.string.ok) { _, _ -> answer.complete(true) }\n                .create()\n        }\n        Unit\n    }\n}\n"
            expected = expected.replace("package com.niefigger.hub.ui\n", "package com.niefigger.hub.ui.subscription\n", 1)
            expected = expected.replace("import com.niefigger.hub.database.ProxyGroup\n", "import com.niefigger.hub.database.ProxyGroup\nimport com.niefigger.hub.ui.ThemedActivity\n", 1)
            path = SOURCE + "ui/subscription/GroupInterfaceAdapter.kt"
        elif relative == "ui/compose/HubDrawer.kt":
            old = "onClick = { if (id == selected) drawer.closeDrawers() else activity.displayFragmentWithId(id) }"
            if expected.count(old) != 1:
                raise SystemExit("Missing drawer navigation anchor")
            expected = expected.replace(old, "onClick = { activity.selectDrawerDestination(id) }", 1)
        elif relative == "ui/profile/ProfileSettingsActivity.kt":
            expected = reconstruct_profile_editor_menu(expected, sources)
            expected = reconstruct_profile_editor_save_gate(expected, sources)
            expected = reconstruct_profile_editor_persistence(expected, sources)
            expected = reconstruct_profile_editor_move(expected)
            expected = reconstruct_profile_editor_actions(expected, sources)
            old = "                ProfileManager.deleteProfile(confirmed.groupId, confirmed.profileId)"
            if expected.count(old) != 1:
                raise SystemExit("Missing confirmed editor deletion anchor")
            expected = expected.replace(old, "                ProfileManager.deleteEditedProfile(confirmed.groupId, confirmed.profileId)", 1)
            expected = reconstruct_profile_editor_dirty_state(expected, sources)
            expected = reconstruct_profile_editor_session(expected, sources)
            expected = reconstruct_chain_editor_session(expected, sources)
            expected = reconstruct_v2ray_editor_session(expected)
            expected = reconstruct_profile_json_request(expected, sources)
            expected = reconstruct_custom_config_session(expected, sources)
            expected = reconstruct_wireguard_file_session(expected, sources)
        elif relative == "ui/AssetsActivity.kt":
            expected = reconstruct_assets_admission(expected, sources)
            expected = reconstruct_assets_publication(expected, sources)
            anchor = "import com.niefigger.hub.fmt.SrsCoreValidation\n"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing AssetsActivity imports anchor")
            expected = expected.replace(anchor, anchor + "import com.niefigger.hub.ui.assets.AssetListPublication\nimport com.niefigger.hub.ui.assets.AssetOperationAdmission\nimport com.niefigger.hub.ui.assets.OnlineSrsPicker\n", 1)
        elif relative == "ui/DnsRulesActivity.kt":
            expected = reconstruct_dns_rule_editor(expected, sources)
            expected = reconstruct_dns_rule_session(expected, sources)
            anchor = "import com.niefigger.hub.ui.compose.HubTheme\n"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing DNS Rules Activity imports anchor")
            expected = expected.replace(anchor, anchor + "import com.niefigger.hub.ui.dns.DnsRuleEditorSession\nimport com.niefigger.hub.ui.dns.DnsRuleDialogDraft\nimport com.niefigger.hub.ui.dns.DnsIpWizardDraft\n", 1)
        elif relative == "ui/ServiceControlActivity.kt":
            expected = reconstruct_service_control_publication(expected, sources)
            expected = reconstruct_service_control_preferences(expected, sources)
            anchor = "import com.niefigger.hub.ui.compose.HubTheme\n"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing Service Control Activity imports anchor")
            expected = expected.replace(anchor, anchor + "import com.niefigger.hub.ui.servicecontrol.ServiceControlPublication\nimport com.niefigger.hub.ui.servicecontrol.ServiceControlFieldEdit\nimport com.niefigger.hub.ui.servicecontrol.ServiceControlSnapshot\n", 1)
        elif relative == "ui/BackupFragment.kt":
            expected = reconstruct_backup_ui_layout(expected, sources)
        elif relative == "ui/RouteFragment.kt":
            expected = reconstruct_route_reset(expected, sources)
            expected = reconstruct_bound_rule_mutations(expected)
        elif relative in ("ui/ConfigurationFragment.kt", "ui/GroupFragment.kt"):
            expected = reconstruct_profile_group_list_persistence(expected, relative, sources)
            expected = reconstruct_drag_order(expected, relative, sources)
            expected = reconstruct_async_drag_commit(expected, relative, sources)
            if relative == "ui/ConfigurationFragment.kt":
                expected = reconstruct_configuration_presentation(expected, sources)
                expected = reconstruct_group_pager_selection(expected, sources)
                expected = reconstruct_profile_test_result_persistence(expected, sources)
                expected = reconstruct_legacy_ping_results(expected, sources)
                expected = reconstruct_url_test_batch(expected, sources)
            anchor = "package com.niefigger.hub.ui\n\n"
            if expected.count(anchor) != 1:
                raise SystemExit("Missing profile/group list imports anchor")
            imports = "import com.niefigger.hub.ui.reorder.DragCommitQueue\nimport com.niefigger.hub.ui.reorder.DragOrderPolicy\n"
            if relative == "ui/ConfigurationFragment.kt":
                imports += "import com.niefigger.hub.ui.profile.list.GroupPagerSelectionPolicy\nimport com.niefigger.hub.ui.profile.list.ProfileListPresentationPolicy\nimport com.niefigger.hub.ui.profile.testing.LegacyPingResults\nimport com.niefigger.hub.ui.profile.testing.UrlTestBatch\nimport com.niefigger.hub.ui.profile.testing.UrlTestOutcome\n"
            expected = expected.replace(anchor, anchor + imports, 1)
            if relative == "ui/ConfigurationFragment.kt":
                if expected.count("import com.niefigger.hub.ui.ConnectionTestNotification") != 1:
                    raise SystemExit("Missing connection test notification import anchor")
                expected = expected.replace("import com.niefigger.hub.ui.ConnectionTestNotification", "import com.niefigger.hub.ui.profile.testing.ConnectionTestNotification", 1)
                if expected.count("import com.niefigger.hub.ktx.parcelableCompat") != 1:
                    raise SystemExit("Missing Parcelable compatibility import anchor")
                expected = expected.replace("import com.niefigger.hub.ktx.parcelableCompat", "import com.niefigger.hub.extensions.parcelableCompat", 1)
        expected = apply_small_ui_helper_imports(expected, relative)
        expected = apply_dialog_extension_imports(expected, relative)
        expected = apply_coroutine_ui_imports(expected, relative)
        expected = apply_logging_ui_d1(expected, relative)
        expected = apply_logging_wildcard_d4(expected, relative)
        expected = apply_logging_final_d5(expected, relative)
        expected = apply_network_explicit_d2(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_format_profile_caller(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        expected = apply_reviewed_ui_changes(expected, relative)
        if not source_matches(sources.get(path), expected, path):
            raise SystemExit("UI entry changed without review: " + path)
        if "- " + path not in workflow:
            raise SystemExit("Missing UI entry regression trigger: " + path)
    for path in ("app/src/main/java/com/niefigger/hub/ui/compose/ConnectionStateReducer.kt", "app/src/test/java/com/niefigger/hub/ui/compose/ConnectionStateReducerTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/compose/SettingsVisibilityPolicy.kt", "app/src/test/java/com/niefigger/hub/ui/compose/SettingsVisibilityPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/RouteRuleReset.kt", "app/src/test/java/com/niefigger/hub/database/RouteRuleResetTest.kt",
                 "app/src/test/java/com/niefigger/hub/database/RouteBoundRuleMutationTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/ProfileGroupListPersistence.kt", "app/src/test/java/com/niefigger/hub/database/ProfileGroupListPersistenceTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/list/ProfileListPresentationPolicy.kt", "app/src/test/java/com/niefigger/hub/ui/profile/list/ProfileListPresentationPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/list/GroupPagerSelectionPolicy.kt", "app/src/test/java/com/niefigger/hub/ui/profile/list/GroupPagerSelectionPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/reorder/DragOrderPolicy.kt", "app/src/test/java/com/niefigger/hub/ui/reorder/DragOrderPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/reorder/DragCommitQueue.kt", "app/src/test/java/com/niefigger/hub/ui/reorder/DragCommitQueueTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/ProfileTestResultPersistence.kt", "app/src/test/java/com/niefigger/hub/database/ProfileTestResultPersistenceTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/testing/LegacyPingResults.kt", "app/src/test/java/com/niefigger/hub/ui/profile/testing/LegacyPingResultsTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/testing/UrlTestBatch.kt", "app/src/test/java/com/niefigger/hub/ui/profile/testing/UrlTestBatchTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorMenuPolicy.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorMenuPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorSaveGate.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorSaveGateTest.kt",
                 "app/src/main/java/com/niefigger/hub/database/ProfileEditorPersistence.kt", "app/src/test/java/com/niefigger/hub/database/ProfileEditorPersistenceTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorActionPolicy.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorActionPolicyTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorDirtyState.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorDirtyStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ProfileEditorSession.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorSessionTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ChainEditorState.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ChainEditorStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/ProfileJsonEditRequest.kt", "app/src/test/java/com/niefigger/hub/ui/profile/ProfileJsonEditRequestTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/CustomConfigEditorState.kt", "app/src/test/java/com/niefigger/hub/ui/profile/CustomConfigEditorStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardFileEditState.kt", "app/src/test/java/com/niefigger/hub/ui/profile/WireGuardFileEditStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/profile/WireGuardEditorBindings.kt", "app/src/test/java/com/niefigger/hub/ui/profile/WireGuardEditorBindingsTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/assets/AssetOperationAdmission.kt", "app/src/test/java/com/niefigger/hub/ui/assets/AssetOperationAdmissionTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/assets/AssetListPublication.kt", "app/src/test/java/com/niefigger/hub/ui/assets/AssetListPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/dns/DnsRuleEditorState.kt", "app/src/test/java/com/niefigger/hub/ui/dns/DnsRuleEditorStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/dns/DnsRuleEditorSession.kt", "app/src/test/java/com/niefigger/hub/ui/dns/DnsRuleEditorSessionTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/backup/BackupExportState.kt", "app/src/test/java/com/niefigger/hub/ui/backup/BackupExportStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/backup/BackupImportState.kt", "app/src/test/java/com/niefigger/hub/ui/backup/BackupImportStateTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlPublication.kt", "app/src/test/java/com/niefigger/hub/ui/servicecontrol/ServiceControlPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/servicecontrol/ServiceControlFieldEdit.kt", "app/src/test/java/com/niefigger/hub/ui/servicecontrol/ServiceControlFieldEditTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/navigation/MainNavigationPublication.kt", "app/src/test/java/com/niefigger/hub/ui/navigation/MainNavigationPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/navigation/MainNavigationPresentation.kt", "app/src/test/java/com/niefigger/hub/ui/navigation/MainNavigationPresentationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/importing/MainImportInbox.kt", "app/src/main/java/com/niefigger/hub/ui/importing/MainImportViewModel.kt", "app/src/test/java/com/niefigger/hub/ui/importing/MainImportInboxTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/importing/MainImportResultPublication.kt", "app/src/test/java/com/niefigger/hub/ui/importing/MainImportResultPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/connection/MainServicePublication.kt", "app/src/test/java/com/niefigger/hub/ui/connection/MainServicePublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/dashboard/DashboardHistoryPublication.kt", "app/src/test/java/com/niefigger/hub/ui/dashboard/DashboardHistoryPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/recovery/RootRecoveryPublication.kt", "app/src/test/java/com/niefigger/hub/ui/recovery/RootRecoveryPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/subscription/GroupUiPublication.kt", "app/src/test/java/com/niefigger/hub/ui/subscription/GroupUiPublicationTest.kt",
                 "app/src/main/java/com/niefigger/hub/ui/preferences/MainPreferencePublication.kt", "app/src/test/java/com/niefigger/hub/ui/preferences/MainPreferencePublicationTest.kt"):
        if not (ROOT / path).is_file() or "- " + path not in workflow:
            raise SystemExit("Missing UI policy regression source or trigger: " + path)
    verify_profile_editor_inventory(sources, workflow)
    verify_wireguard_compose_bindings(sources, workflow)
    # Inventory references, not resolved lifecycle ownership or a call graph.
    pattern = re.compile(r"\b(?:ViewModelProvider|viewModels|activityViewModels|lifecycleScope|viewLifecycleOwner|repeatOnLifecycle|registerChangeListener|unregisterChangeListener|onDestroyView|onDestroy|onStart|onStop)\b")
    ui_sources = {p: s for p, s in sources.items() if p.startswith(SOURCE + "ui/")}
    for path, source in sorted(ui_sources.items()):
        refs = collections.Counter(pattern.findall(source))
        if refs:
            print("UI_LIFECYCLE_REFERENCE", path.removeprefix(SOURCE), dict(sorted(refs.items())))
    print("UI entry verified:", len(paths), "reviewed sources;", len(ui_sources), "UI sources in inventory")


def verify_editor_checkpoint_fixtures():
    """12.10f5: reviewed JVM fixture inventory, not evidence of execution."""
    ref = "2aa3e0a5b2620d05728801ec62b281845083d25a"
    previous = "031ea4ddfdfc3a7c3de7cb3edb167e8099d8900a"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    total = 0
    for path, count in (
        ("app/src/test/java/com/niefigger/hub/database/ProfileEditorPersistenceTest.kt", 11),
        ("app/src/test/java/com/niefigger/hub/database/ProfileGroupListPersistenceTest.kt", 8),
        ("app/src/test/java/com/niefigger/hub/database/ProfileRemovalTest.kt", 10),
        ("app/src/test/java/com/niefigger/hub/database/ProfileTestResultPersistenceTest.kt", 6),
        ("app/src/test/java/com/niefigger/hub/database/RouteBoundRuleMutationTest.kt", 6),
        ("app/src/test/java/com/niefigger/hub/database/RouteRuleResetTest.kt", 5),
        ("app/src/test/java/com/niefigger/hub/ui/DragCommitQueueTest.kt", 4),
        ("app/src/test/java/com/niefigger/hub/ui/DragOrderPolicyTest.kt", 5),
        ("app/src/test/java/com/niefigger/hub/ui/GroupPagerSelectionPolicyTest.kt", 7),
        ("app/src/test/java/com/niefigger/hub/ui/LegacyPingResultsTest.kt", 4),
        ("app/src/test/java/com/niefigger/hub/ui/ProfileListPresentationPolicyTest.kt", 7),
        ("app/src/test/java/com/niefigger/hub/ui/UrlTestBatchTest.kt", 7),
        ("app/src/test/java/com/niefigger/hub/ui/compose/ConnectionStateReducerTest.kt", 7),
        ("app/src/test/java/com/niefigger/hub/ui/compose/SettingsVisibilityPolicyTest.kt", 8),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ChainEditorStateTest.kt", 6),
        ("app/src/test/java/com/niefigger/hub/ui/profile/CustomConfigEditorStateTest.kt", 6),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorActionPolicyTest.kt", 3),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorDirtyStateTest.kt", 5),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorMenuPolicyTest.kt", 4),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorSaveGateTest.kt", 5),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ProfileEditorSessionTest.kt", 10),
        ("app/src/test/java/com/niefigger/hub/ui/profile/ProfileJsonEditRequestTest.kt", 5),
        ("app/src/test/java/com/niefigger/hub/ui/profile/WireGuardEditorBindingsTest.kt", 4),
        ("app/src/test/java/com/niefigger/hub/ui/profile/WireGuardFileEditStateTest.kt", 5),
    ):
        relocated = {
            "app/src/test/java/com/niefigger/hub/ui/DragCommitQueueTest.kt": ("app/src/test/java/com/niefigger/hub/ui/reorder/DragCommitQueueTest.kt", "com.niefigger.hub.ui.reorder"),
            "app/src/test/java/com/niefigger/hub/ui/DragOrderPolicyTest.kt": ("app/src/test/java/com/niefigger/hub/ui/reorder/DragOrderPolicyTest.kt", "com.niefigger.hub.ui.reorder"),
            "app/src/test/java/com/niefigger/hub/ui/GroupPagerSelectionPolicyTest.kt": ("app/src/test/java/com/niefigger/hub/ui/profile/list/GroupPagerSelectionPolicyTest.kt", "com.niefigger.hub.ui.profile.list"),
            "app/src/test/java/com/niefigger/hub/ui/ProfileListPresentationPolicyTest.kt": ("app/src/test/java/com/niefigger/hub/ui/profile/list/ProfileListPresentationPolicyTest.kt", "com.niefigger.hub.ui.profile.list"),
            "app/src/test/java/com/niefigger/hub/ui/LegacyPingResultsTest.kt": ("app/src/test/java/com/niefigger/hub/ui/profile/testing/LegacyPingResultsTest.kt", "com.niefigger.hub.ui.profile.testing"),
            "app/src/test/java/com/niefigger/hub/ui/UrlTestBatchTest.kt": ("app/src/test/java/com/niefigger/hub/ui/profile/testing/UrlTestBatchTest.kt", "com.niefigger.hub.ui.profile.testing"),
        }
        current_path, package = relocated.get(path, (path, None))
        expected = git("show", ref + ":" + path)
        if package is not None:
            expected = expected.replace("package com.niefigger.hub.ui\n", "package " + package + "\n", 1)
        current = (ROOT / current_path).read_text(encoding="utf-8")
        if historical_working_source(current_path, current) != apply_parent_moves(expected, path):
            raise SystemExit("UI/editor checkpoint fixture changed without review: " + current_path)
        if len(re.findall(r"@Test\b", current)) != count or "- " + current_path not in workflow:
            raise SystemExit("UI/editor checkpoint fixture registration changed: " + current_path)
        total += count
    old_removal = git("show", previous + ":app/src/test/java/com/niefigger/hub/database/ProfileRemovalTest.kt")
    old_count = len(re.findall(r"@Test\b", old_removal))
    if total != 148 or old_count != 5:
        raise SystemExit("UI/editor checkpoint declaration inventory differs")
    print("UI/editor checkpoint verified: 148 JVM fixture declarations across 24 classes (5 pre-existing)")


def relocate_logging_owner(expected):
    marker = "\n\nfun InputStream.use(out: OutputStream) {"
    if expected.count(marker) != 1:
        raise SystemExit("Missing reviewed logging/stream helper boundary")
    return expected.split(marker, 1)[0].replace(
        "package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.logging\n", 1).replace(
        "import com.niefigger.hub.util.logging.LogRedactor\nimport libcore.Libcore\nimport java.io.InputStream\nimport java.io.OutputStream\n",
        "import libcore.Libcore\n", 1) + "\n"


def apply_logging_java_import(expected, path):
    if path in (SOURCE + "fmt/KryoConverters.java", SOURCE + "proxy/legacy/LegacyPluginBean.java", SOURCE + "utils/JavaUtil.java"):
        old = "import com.niefigger.hub.ktx.Logs;"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed Java logging import: " + path)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs;", 1)
    return expected


def apply_logging_root_imports(expected, relative):
    """13.5a8b1: only reviewed explicit ROOT logging imports."""
    if relative in ("bg/root/RootBoot.kt", "bg/root/RootConfigurationStaging.kt", "bg/root/RootCore.kt", "bg/root/RootDownstreamDiscovery.kt", "bg/root/RootPersistentDnsCache.kt", "bg/root/RootShell.kt", "bg/root/RootSupervisorConfig.kt", "bg/root/RootTetherReconciliation.kt"):
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed ROOT logging import: " + relative)
        expected = expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_root_callers_b1(sources):
    checkpoint = "e5f3292b70500912fde2f4bff639f926549d017e"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in ("bg/root/RootBoot.kt", "bg/root/RootConfigurationStaging.kt", "bg/root/RootCore.kt", "bg/root/RootDownstreamDiscovery.kt", "bg/root/RootPersistentDnsCache.kt", "bg/root/RootShell.kt", "bg/root/RootSupervisorConfig.kt", "bg/root/RootTetherReconciliation.kt"):
        path = SOURCE + relative
        expected = apply_logging_root_imports(git("show", checkpoint + ":" + path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("ROOT logging caller changed beyond reviewed import or trigger: " + path)
    print("ROOT logging callers b1 verified: eight exact import-only changes")


LOGGING_ROOT_B2 = ("bg/root/RootDaemon.kt", "bg/root/RootLogForwardWorker.kt", "bg/root/RootShutdownRetry.kt", "bg/root/RootTunDiagnosticsWorker.kt", "bg/root/RootVerifiedShutdown.kt", "bg/root/RootTunNetworkMonitor.kt", "bg/root/RootUnderlayObserver.kt")


def apply_logging_root_b2(expected, relative):
    if relative in LOGGING_ROOT_B2:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed ROOT b2 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_root_callers_b2(sources):
    checkpoint = "0a1d595b4094b66972dad563c64606264d7b88ed"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_ROOT_B2:
        path = SOURCE + relative
        expected = apply_logging_root_b2(git("show", checkpoint + ":" + path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("ROOT b2 logging caller changed beyond reviewed import or trigger: " + path)
    print("ROOT logging callers b2 verified: seven exact import-only changes")


LOGGING_ROOT_B3 = ("bg/root/RootTetherIpv6Guard.kt", "bg/root/RootTunForwarding.kt", "bg/root/ServiceControl.kt", "bg/root/TetherCrashWatchdog.kt", "bg/root/TetherLeakGuard.kt", "bg/root/TetherNetworkMonitor.kt", "bg/root/TetherResourceJournal.kt", "bg/root/TetherVpn.kt")


def apply_logging_root_b3(expected, relative):
    if relative in LOGGING_ROOT_B3:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed ROOT b3 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_root_callers_b3(sources):
    checkpoint = "5c68192168918f947cb41de45d6e93cb1282dce5"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_ROOT_B3:
        path = SOURCE + relative
        expected = apply_logging_root_b3(git("show", checkpoint + ":" + path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("ROOT b3 logging caller changed beyond reviewed import or trigger: " + path)
    print("ROOT logging callers b3 verified: eight exact import-only changes")


LOGGING_ROOT_B4 = ("bg/root/TetherConntrack.kt", "bg/root/TetherIpv6.kt")


def verify_logging_root_callers_b4(sources):
    checkpoint = "f044a65d147b5ea4edbff53ff9cfbb2e0642f8e3"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    old = "import com.niefigger.hub.ktx.Logs\n"
    new = "import com.niefigger.hub.util.logging.Logs\n"
    for relative in LOGGING_ROOT_B4:
        path = SOURCE + relative
        original = git("show", checkpoint + ":" + path)
        if original.count(old) != 1:
            raise SystemExit("Missing reviewed ROOT b4 logging import: " + relative)
        if sources.get(path) != original.replace(old, new, 1) or "- " + path not in workflow:
            raise SystemExit("ROOT b4 logging caller changed beyond reviewed import or trigger: " + path)
    stale = []
    unresolved = []
    for path, value in sources.items():
        if not path.startswith(SOURCE + "bg/root/"):
            continue
        if re.search(r"com\.niefigger\.hub\.ktx\.(?:Logs|LogsKt)\b", value):
            stale.append(path)
        if re.search(r"\bLogs\s*\.", value) and new not in value:
            unresolved.append(path)
    if stale or unresolved:
        raise SystemExit("Review ROOT logging references: legacy=" + ", ".join(stale) + "; missing direct import=" + ", ".join(unresolved))
    print("ROOT logging callers b4 verified: two exact import-only changes; no legacy ROOT logging references or implicit Logs calls")


LOGGING_SERVICE_C1 = ("NativeInterface.kt", "NieFiggerHub.kt", "bg/Executable.kt", "bg/GuardedProcessPool.kt", "bg/RootService.kt", "bg/ServiceNetworkMonitor.kt", "bg/ServiceNotification.kt", "bg/ServiceResourceCleanup.kt")


def apply_logging_service_c1(expected, relative):
    if relative in LOGGING_SERVICE_C1:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed service c1 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def apply_logging_hub_qualified_followup(expected, relative):
    if relative == "NieFiggerHub.kt":
        old = "com.niefigger.hub.ktx.Logs"
        if expected.count(old) != 3:
            raise SystemExit("Missing three reviewed application logging references")
        return expected.replace(old, "com.niefigger.hub.util.logging.Logs")
    return expected


def verify_logging_hub_qualified_followup(sources):
    path = SOURCE + "NieFiggerHub.kt"
    expected = apply_logging_hub_qualified_followup(git("show", "a0dacd811707dcf76629bdc3938e4f7e8e7b4f92:" + path), "NieFiggerHub.kt")
    if sources.get(path) != apply_utils_caller(expected, path):
        raise SystemExit("Application logging references changed beyond three reviewed owner names")
    print("Application logging follow-up verified: three qualified references only")


def verify_logging_service_callers_c1(sources):
    checkpoint = "e9012b029d157e2ebf8808d9900801c637cda880"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_SERVICE_C1:
        path = SOURCE + relative
        expected = apply_logging_service_c1(git("show", checkpoint + ":" + path), relative)
        expected = apply_logging_hub_qualified_followup(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Service c1 logging caller changed beyond reviewed import or trigger: " + path)
    print("Service logging callers c1 verified: eight exact import-only changes")


LOGGING_SERVICE_C2 = ("bg/SubscriptionUpdater.kt", "bg/proto/ProxyInstance.kt", "bg/proto/RootProxyInstance.kt", "bg/proto/RootRecoveryPowerDelivery.kt", "bg/proto/RootTrafficLooper.kt", "bg/proto/RootUnderlayRecoveryDelivery.kt", "bg/proto/TestInstance.kt", "bg/proto/TrafficLooper.kt")


def apply_logging_service_c2(expected, relative):
    if relative in LOGGING_SERVICE_C2:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed service c2 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_service_callers_c2(sources):
    checkpoint = "d80a24bc9c235dd5528077f67d5e146cfa68459a"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_SERVICE_C2:
        path = SOURCE + relative
        expected = apply_logging_service_c2(git("show", checkpoint + ":" + path), relative)
        if sources.get(path) != apply_utils_caller(expected, path) or "- " + path not in workflow:
            raise SystemExit("Service c2 logging caller changed beyond reviewed import or trigger: " + path)
    print("Service logging callers c2 verified: eight exact import-only changes")


LOGGING_INFRA_C3 = ("database/ProfileManager.kt", "extensions/Dialogs.kt", "fmt/ConfigBuilder.kt", "net/LocalResolverImpl.kt", "plugin/PluginManager.kt", "proxy/PreferenceBinding.kt", "utils/DefaultNetworkListener.kt")


def apply_logging_infra_c3(expected, relative):
    if relative in LOGGING_INFRA_C3:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed infrastructure c3 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_infra_callers_c3(sources):
    checkpoint = "8e05af56a4847fc4ddcf6545d8da400f6306ed59"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_INFRA_C3:
        path = SOURCE + relative
        expected = apply_logging_infra_c3(git("show", checkpoint + ":" + path), relative)
        expected = apply_network_explicit_d1(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_utils_caller(expected, path)
        if sources.get(layout_path(path)) != expected or "- " + layout_path(path) not in workflow:
            raise SystemExit("Infrastructure c3 logging caller changed beyond reviewed import or trigger: " + path)
    print("Infrastructure logging callers c3 verified: seven exact import-only changes")


LOGGING_UTIL_C4 = ("utils/CrashHandler.kt", "utils/KotlinUtil.kt", "utils/SendLog.kt", "utils/V2RayNgCompat.kt", "utils/WebViewUtil.kt")


def apply_logging_util_c4(expected, relative):
    if relative in LOGGING_UTIL_C4:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed utility c4 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_util_callers_c4(sources):
    checkpoint = "1fe3e25061025da07a93c01ff9ec19cd393a063a"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_UTIL_C4:
        path = SOURCE + relative
        expected = apply_logging_util_c4(git("show", checkpoint + ":" + path), relative)
        expected = apply_utils_caller(expected, path)
        if sources.get(layout_path(path)) != expected or "- " + layout_path(path) not in workflow:
            raise SystemExit("Utility c4 logging caller changed beyond reviewed import or trigger: " + path)
    print("Utility logging callers c4 verified: five exact import-only changes")


LOGGING_UI_D1 = ("ui/AppManagerActivity.kt", "ui/ConfigurationFragment.kt", "ui/EditConfigPreference.kt", "ui/GroupSettingsActivity.kt", "ui/RouteSettingsActivity.kt", "ui/VpnRequestActivity.kt", "ui/profile/testing/ConnectionTestNotification.kt")


def apply_logging_ui_d1(expected, relative):
    if relative in LOGGING_UI_D1:
        old = "import com.niefigger.hub.ktx.Logs\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing reviewed UI d1 logging import: " + relative)
        return expected.replace(old, "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_ui_callers_d1(sources):
    checkpoint = "02e838ba760039f28fd64af86b2a868250ad29bc"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_UI_D1:
        path = SOURCE + relative
        expected = apply_logging_ui_d1(git("show", checkpoint + ":" + path), relative)
        expected = apply_network_explicit_d2(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_format_profile_caller(expected, relative)
        expected = apply_reviewed_ui_changes(apply_utils_caller(expected, path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("UI d1 logging caller changed beyond reviewed import or trigger: " + path)
    print("UI logging callers d1 verified: seven exact import-only changes")


LOGGING_WILDCARD_D2 = ("bg/ServiceEvents.kt", "bg/ServiceProfileSelection.kt", "bg/ServiceSessionLifecycle.kt", "bg/VpnService.kt", "bg/proto/BoxInstance.kt")


def apply_logging_wildcard_d2(expected, relative):
    if relative in LOGGING_WILDCARD_D2:
        old = "import com.niefigger.hub.ktx.*\n"
        if expected.count(old) != 1 or "import com.niefigger.hub.util.logging.Logs\n" in expected:
            raise SystemExit("Missing reviewed wildcard d2 logging anchor: " + relative)
        return expected.replace(old, old + "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_wildcard_callers_d2(sources):
    checkpoint = "b192fc273cb7bea388c36dcf016fddb063659a79"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_WILDCARD_D2:
        path = SOURCE + relative
        expected = apply_logging_wildcard_d2(git("show", checkpoint + ":" + path), relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Wildcard d2 logging caller changed beyond reviewed import or trigger: " + path)
    print("Wildcard logging callers d2 verified: five direct imports with original wildcard and bodies retained")


LOGGING_WILDCARD_D3 = ("fmt/v2ray/V2RayFmt.kt", "group/GroupUpdater.kt", "group/RawUpdater.kt", "group/SubscriptionFormatParser.kt")


def apply_logging_wildcard_d3(expected, relative):
    if relative in LOGGING_WILDCARD_D3:
        old = "import com.niefigger.hub.ktx.*\n"
        if expected.count(old) != 1 or "import com.niefigger.hub.util.logging.Logs\n" in expected:
            raise SystemExit("Missing reviewed wildcard d3 logging anchor: " + relative)
        return expected.replace(old, old + "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_wildcard_callers_d3(sources):
    checkpoint = "571d672f7331cf820f97e5c4a30e11996c8ea282"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_WILDCARD_D3:
        path = SOURCE + relative
        expected = apply_logging_wildcard_d3(git("show", checkpoint + ":" + path), relative)
        expected = apply_network_wildcard_e1(expected, relative)
        expected = apply_network_wildcard_e2(expected, relative)
        expected = apply_format_base64_caller(expected, relative)
        expected = apply_format_json_caller(expected, relative)
        expected = apply_format_profile_caller(expected, relative)
        expected = apply_utils_caller(expected, path)
        path = layout_path(path)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Wildcard d3 logging caller changed beyond reviewed import or trigger: " + path)
    print("Wildcard logging callers d3 verified: four direct imports with original wildcard and bodies retained")


LOGGING_WILDCARD_D4 = ("ui/AboutFragment.kt", "ui/AssetsActivity.kt", "ui/BackupFragment.kt", "ui/GroupFragment.kt", "ui/NativeSettingsFragment.kt", "ui/profile/ProfileSettingsActivity.kt", "widget/StatsBar.kt")


def apply_logging_wildcard_d4(expected, relative):
    if relative in LOGGING_WILDCARD_D4:
        old = "import com.niefigger.hub.ktx.*\n"
        if expected.count(old) != 1 or "import com.niefigger.hub.util.logging.Logs\n" in expected:
            raise SystemExit("Missing reviewed wildcard d4 logging anchor: " + relative)
        return expected.replace(old, old + "import com.niefigger.hub.util.logging.Logs\n", 1)
    return expected


def verify_logging_wildcard_callers_d4(sources):
    checkpoint = "ae113477603002b71a3840e9be77b2165326db32"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_WILDCARD_D4:
        path = SOURCE + relative
        expected = apply_logging_wildcard_d4(git("show", checkpoint + ":" + path), relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        expected = apply_reviewed_ui_changes(expected, relative)
        if not source_matches(sources.get(path), expected, path) or "- " + path not in workflow:
            raise SystemExit("Wildcard d4 logging caller changed beyond reviewed import or trigger: " + path)
    print("Wildcard logging callers d4 verified: seven direct imports with original wildcard and bodies retained")


LOGGING_FINAL_D5 = ("ktx/Formats.kt", "ui/MainActivity.kt", "database/BackupAssets.kt", "database/RouteProfiles.kt")


def apply_logging_final_d5(expected, relative):
    if relative == "ktx/Formats.kt":
        old = "package com.niefigger.hub.ktx\n\n"
        if expected.count(old) != 1 or "import com.niefigger.hub.util.logging.Logs\n" in expected:
            raise SystemExit("Missing same-package logging import anchor: " + relative)
        return expected.replace(old, old + "import com.niefigger.hub.util.logging.Logs\n", 1)
    if relative in LOGGING_FINAL_D5:
        old = "com.niefigger.hub.ktx.Logs"
        if expected.count(old) != 1:
            raise SystemExit("Missing qualified logging reference: " + relative)
        return expected.replace(old, "com.niefigger.hub.util.logging.Logs", 1)
    return expected


def verify_logging_final_callers_d5(sources):
    checkpoint = "2f204092a8e37af62557fb10bced31b87dd18f18"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in LOGGING_FINAL_D5:
        path = SOURCE + relative
        expected = apply_logging_final_d5(git("show", checkpoint + ":" + path), relative)
        if relative == "ktx/Formats.kt":
            expected, _ = extract_format_base64(expected)
            expected, _ = extract_format_defaults(expected)
            expected, _ = extract_format_json(expected)
            expected = relocate_format_profile(expected)
            path = SOURCE + FORMAT_PROFILE_OWNER
        expected = apply_format_profile_caller(expected, relative)
        expected = apply_reviewed_ui_changes(apply_utils_caller(expected, path), relative)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Final d5 logging caller changed beyond reviewed reference or trigger: " + path)
    stale = []
    implicit = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".pro")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        # LogsKt is the separate retained InputStream extension facade.
        if re.search(r"com[./]niefigger[./]hub[./]ktx[./]Logs\b", value) or re.search(r"(?m)^\s*(?:(?:public|internal|private)\s+)?typealias\s+Logs\s*=", value):
            stale.append(path)
        if not path.endswith((".kt", ".java", ".kts")) or path == SOURCE + "util/logging/Logs.kt":
            continue
        if re.search(r"(?m)^import com\.niefigger\.hub\.util\.logging\.Logs(?:;)?\s*$", value):
            continue
        code_lines = "\n".join(line for line in value.splitlines() if not line.lstrip().startswith(("//", "*", "/*")))
        if re.search(r"(?<![\w.])Logs\s*\.", code_lines):
            implicit.append(path)
    if stale or implicit:
        raise SystemExit("Review remaining logging references: legacy=" + ", ".join(stale) + "; implicit=" + ", ".join(implicit))
    print("Logging d5 verified: four exact reference edits; no legacy owner FQNs or unqualified member calls without direct import in scanned sources")


def report_stream_extension_consumers():
    """Closure inventory for the removed ktx InputStream.use(OutputStream)."""
    owner = SOURCE + "ktx/Logs.kt"
    paths = git("ls-files", "--", "app/src", "buildScript").splitlines()
    visible = []
    calls = []
    facade = []
    for path in paths:
        if not path.endswith((".kt", ".java", ".kts", ".xml", ".pro", ".aidl")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if path == owner:
            continue
        if re.search(r"\b(?:LogsKt|com[./]niefigger[./]hub[./]ktx[./]use)\b", value):
            facade.append(path)
        if not path.endswith((".kt", ".kts", ".java")):
            continue
        scope = bool(re.search(r"(?m)^\s*(?:package com\.niefigger\.hub\.ktx\s*$|import com\.niefigger\.hub\.ktx\.(?:\*|use(?:\s+as\s+\w+)?)(?:;)?\s*$)", value))
        if scope:
            visible.append(path)
        # Parenthesized calls, callable references and aliased imports are candidates;
        # ordinary trailing-lambda use { } is not the OutputStream overload.
        pattern = r"\buse\s*\(|::\s*use\b|\bLogsKt\b|import\s+com\.niefigger\.hub\.ktx\.use\b"
        for match in re.finditer(pattern, value):
            i = value.count("\n", 0, match.start()) + 1
            snippet = value[match.start():].splitlines()[0][:200]
            calls.append((path, i, scope, snippet))
    print("STREAM_EXTENSION_VISIBLE_FILES", len(visible))
    for path in visible:
        print("STREAM_SCOPE", path)
    print("STREAM_EXTENSION_FACADE_REFERENCES", len(facade))
    for path in facade:
        print("STREAM_FACADE", path)
    print("STREAM_EXTENSION_CALL_CANDIDATES", len(calls))
    for path, line, scope, snippet in calls:
        print("STREAM_CANDIDATE", "visible" if scope else "other", f"{path}:{line}", snippet)
    print("STREAM_INVENTORY_LIMITS: lexical candidates include other overloads, comments and strings; not Kotlin overload resolution")
    if facade:
        raise SystemExit("Removed stream extension has legacy facade references: " + ", ".join(facade))
    scoped = sorted({path for path, _, scope, _ in calls if scope})
    if scoped:
        raise SystemExit("Review parenthesized use/callable references in former stream extension scope: " + ", ".join(scoped))
    print("Retired stream extension verified: no legacy facade or candidate calls in former import scope")


def verify_preference_delegate_layout(sources):
    """13.5a11b: package-only move and exact caller imports; no persisted data changes."""
    checkpoint = "9fa7b49baf89ad42b64c302e02315974539969d8"
    old = SOURCE + "ktx/Preferences.kt"
    new = SOURCE + "database/preference/Preferences.kt"
    data = SOURCE + "database/DataStore.kt"
    fixture = "app/src/test/java/com/niefigger/hub/database/preference/RoomPreferenceDataStoreTest.kt"
    expected = git("show", checkpoint + ":" + old).replace(
        "package " + PREFIX + ".ktx\n", "package " + PREFIX + ".database.preference\n", 1)
    if (ROOT / old).exists() or sources.get(new) != expected:
        raise SystemExit("Preference delegate implementation changed beyond package relocation")
    expected_data = apply_preference_delegate_imports(git("show", checkpoint + ":" + data))
    if sources.get(data) != apply_parent_moves(expected_data, data):
        raise SystemExit("DataStore changed beyond preference delegate imports")
    expected_test = git("show", checkpoint + ":" + fixture).replace("import " + PREFIX + ".ktx.*\n", "", 1)
    if (ROOT / fixture).read_text(encoding="utf-8") != expected_test:
        raise SystemExit("Preference delegate test changed beyond removal of legacy wildcard import")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if "- " + old in workflow or any("- " + path not in workflow for path in (new, data, fixture)):
        raise SystemExit("Preference delegate regression triggers differ")
    names = ("string", "boolean", "int", "stringSet", "stringToInt",
             "stringToIntIfExists", "long", "stringToLong", "PreferenceProxy", "PreferencesKt")
    symbols = r"(?:" + "|".join(map(re.escape, names)) + r")"
    stale = re.compile(r"\bcom[./]niefigger[./]hub[./]ktx[./]" + symbols + r"\b")
    scope = re.compile(r"(?m)^[ \t]*(?:package[ \t]+com\.niefigger\.hub\.(?:ktx|database\.preference)[ \t]*;?[ \t]*$|import[ \t]+com\.niefigger\.hub\.(?:ktx|database\.preference)\.\*)")
    calls = re.compile(r"\b" + symbols + r"\s*\(|::\s*" + symbols + r"\b")
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if not path.endswith((".kt", ".kts", ".java", ".xml", ".pro", ".aidl", ".gradle", ".properties", ".go", ".c", ".h", ".cpp", ".sh", ".json", ".txt")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if stale.search(value) or "ktx/Preferences.kt" in value:
            unexpected.append(path + ": legacy reference")
        if path in (new, data, fixture):
            continue
        # Distinct delegate names are globally reviewable; common names require visible scope.
        if re.search(r"\b(?:PreferenceProxy|PreferencesKt|stringToIntIfExists|stringToLong|stringToInt|stringSet)\b", value):
            # Common stringSet property and other unrelated identifiers are possible; report candidates.
            print("PREFERENCE_DISTINCT_CANDIDATE", path)
        if path.endswith((".kt", ".kts", ".java")) and scope.search(value) and calls.search(value):
            print("PREFERENCE_SCOPE_CANDIDATE", path)
    if unexpected:
        raise SystemExit("Legacy preference delegate references: " + ", ".join(unexpected))
    print("Preference delegate layout verified: exact owner, DataStore imports, test fixture and triggers; lexical candidates require review")


def apply_network_java_import(value, path):
    if path not in (SOURCE + "fmt/AbstractBean.java", SOURCE + "fmt/hysteria/HysteriaBean.java"):
        return value
    old = "import " + PREFIX + ".ktx.NetsKt;"
    if value.count(old) != 1:
        raise SystemExit("Missing historical network facade import: " + path)
    return value.replace(old, "import " + PREFIX + ".util.network.NetsKt;", 1)


def verify_network_java_callers(sources):
    """13.5a12c: Java callers use the relocated implementation directly."""
    checkpoint = "10d2795b10572e4fa495b077d8a206bc5ca8d46f"
    callers = (SOURCE + "fmt/AbstractBean.java", SOURCE + "fmt/hysteria/HysteriaBean.java")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in callers:
        expected = apply_network_java_import(git("show", checkpoint + ":" + path), path)
        if sources.get(path) != apply_parent_moves(expected, path) or "- " + path not in workflow:
            raise SystemExit("Network Java caller or trigger changed beyond reviewed import: " + path)
    stale = re.compile(r"com[./]niefigger[./]hub[./]ktx[./]NetsKt\b")
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if path.endswith(".java"):
            value = (ROOT / path).read_text(encoding="utf-8")
            if stale.search(value):
                unexpected.append(path)
    if unexpected:
        raise SystemExit("Unmigrated Java network facade references: " + ", ".join(unexpected))
    print("Network Java callers verified: two exact import-only migrations, no legacy Java FQN")


NETWORK_EXPLICIT_D1 = {
    "fmt/BootstrapDnsPolicy.kt": ("isIpAddress",),
    "fmt/ConfigBuilder.kt": ("mkPort",),
    "fmt/anytls/AnyTLSFmt.kt": ("linkBuilder", "toLink",),
    "fmt/mieru/MieruFmt.kt": ("linkBuilder", "toLink",),
    "fmt/socks/SOCKSFmt.kt": ("toLink",),
    "fmt/trojan_go/TrojanGoNativeFmt.kt": ("wrapIPV6Host",),
    "fmt/tuic/TuicFmt.kt": ("linkBuilder", "toLink",),
}

def apply_network_explicit_d1(value, relative):
    for name in NETWORK_EXPLICIT_D1.get(relative, ()):
        old = "import " + PREFIX + ".ktx." + name + "\n"
        if value.count(old) != 1:
            raise SystemExit("Missing reviewed network import: " + relative + ": " + name)
        value = value.replace(old, "import " + PREFIX + ".util.network." + name + "\n", 1)
    return value


def verify_network_explicit_d1(sources):
    """13.5a12d1: seven explicit protocol/config callers; exact import-only changes."""
    checkpoint = "08f6e70c3d0b8aeb827ea30dbc54c4d9cc7a6f50"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in NETWORK_EXPLICIT_D1:
        path = SOURCE + relative
        expected = apply_network_explicit_d1(git("show", checkpoint + ":" + path), relative)
        expected = apply_utils_caller(expected, path)
        path = layout_path(path)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Network protocol caller or trigger changed beyond reviewed imports: " + path)
    print("Network d1 verified: seven callers and ten exact import substitutions")


NETWORK_EXPLICIT_D2 = {
    "app/src/main/java/com/niefigger/hub/ui/ConfigurationFragment.kt": ("isIpAddress",),
    "app/src/main/java/com/niefigger/hub/ui/compose/GroupEditor.kt": ("USER_AGENT",),
    "app/src/main/java/com/niefigger/hub/widget/UserAgentPreference.kt": ("USER_AGENT",),
    "app/src/test/java/com/niefigger/hub/fmt/StandardLinkFinalAuditTest.kt": ("linkBuilder", "toLink",),
}

def apply_network_explicit_d2(value, path):
    if not path.startswith("app/src/"):
        path = SOURCE + path
    for name in NETWORK_EXPLICIT_D2.get(path, ()):
        old = "import " + PREFIX + ".ktx." + name + "\n"
        if value.count(old) != 1:
            raise SystemExit("Missing reviewed network import: " + path + ": " + name)
        value = value.replace(old, "import " + PREFIX + ".util.network." + name + "\n", 1)
    return value


def verify_network_explicit_d2(sources):
    """13.5a12d2: remaining explicit network imports, including the JVM fixture."""
    checkpoint = "9a3864648c9b402d5860de18082b3257540f78b9"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in NETWORK_EXPLICIT_D2:
        expected = apply_network_explicit_d2(git("show", checkpoint + ":" + path), path)
        expected = apply_format_profile_caller(expected, path.removeprefix(SOURCE))
        expected = apply_reviewed_ui_changes(apply_utils_caller(expected, path), path.removeprefix(SOURCE))
        actual = historical_working_source(path, (ROOT / path).read_text(encoding="utf-8"))
        if not source_matches(actual, expected, path) or "- " + path not in workflow:
            raise SystemExit("Network d2 caller or trigger changed beyond reviewed imports: " + path)
    stale = re.compile(r"com[./]niefigger[./]hub[./]ktx[./](?:linkBuilder|toLink|isIpAddress|isIpAddressV6|unwrapIPV6Host|wrapIPV6Host|wrapUri|mkPort|USER_AGENT|NetsKt)\b")
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if path.endswith((".kt", ".kts", ".java", ".xml", ".pro", ".aidl")):
            if stale.search((ROOT / path).read_text(encoding="utf-8")):
                unexpected.append(path)
    if unexpected:
        raise SystemExit("Remaining explicit legacy network references: " + ", ".join(unexpected))
    print("Network d2 verified: four callers, five exact imports; no explicit legacy FQNs in scanned sources")


NETWORK_WILDCARD_E1 = {
    "fmt/hysteria/HysteriaFmt.kt": ("isIpAddress", "linkBuilder", "toLink",),
    "fmt/naive/NaiveFmt.kt": ("linkBuilder", "toLink",),
    "fmt/shadowsocks/ShadowsocksFmt.kt": ("linkBuilder", "toLink",),
    "fmt/trojan_go/TrojanGoFmt.kt": ("isIpAddress", "linkBuilder", "toLink",),
    "fmt/v2ray/V2RayFmt.kt": ("linkBuilder", "toLink",),
}

def apply_network_wildcard_e1(value, relative):
    names = NETWORK_WILDCARD_E1.get(relative, ())
    if not names:
        return value
    anchor = "import " + PREFIX + ".ktx.*\n"
    if value.count(anchor) != 1:
        raise SystemExit("Missing reviewed network wildcard: " + relative)
    return value.replace(anchor, anchor + "".join(
        "import " + PREFIX + ".util.network." + name + "\n" for name in names), 1)


def verify_network_wildcard_e1(sources):
    """13.5a12e1: five protocol wildcard consumers, exact explicit overrides."""
    checkpoint = "75cfc444c7e0e1184898613077ba970c7e23a193"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in NETWORK_WILDCARD_E1:
        path = SOURCE + relative
        expected = apply_network_wildcard_e1(git("show", checkpoint + ":" + path), relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_format_json_caller(expected, relative)
        expected = apply_utils_caller(expected, path)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Network e1 caller or trigger changed beyond reviewed imports: " + path)
    print("Network e1 verified: five protocol callers, twelve direct imports; wildcard and bodies retained")


NETWORK_WILDCARD_E2 = {
    "group/GroupUpdater.kt": ("isIpAddress",),
    "group/SubscriptionAcquisition.kt": ("USER_AGENT",),
    "group/SubscriptionClashParser.kt": ("isIpAddress",),
}

def apply_network_wildcard_e2(value, relative):
    names = NETWORK_WILDCARD_E2.get(relative, ())
    if not names:
        return value
    anchor = "import " + PREFIX + ".ktx.*\n"
    if value.count(anchor) != 1:
        raise SystemExit("Missing reviewed subscription network wildcard: " + relative)
    return value.replace(anchor, anchor + "".join(
        "import " + PREFIX + ".util.network." + name + "\n" for name in names), 1)


def verify_network_wildcard_e2(sources):
    """13.5a12e2: three subscription callers; exact import-only changes."""
    checkpoint = "d164981ecf2d143c843861920a0a94aa575b37b2"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in NETWORK_WILDCARD_E2:
        path = SOURCE + relative
        expected = apply_network_wildcard_e2(git("show", checkpoint + ":" + path), relative)
        expected = apply_utils_caller(expected, path)
        path = layout_path(path)
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("Network e2 caller or trigger changed beyond reviewed imports: " + path)
    print("Network e2 verified: three subscription callers, three direct imports; wildcard and bodies retained")


def verify_network_helper_layout(sources):
    """13.5a12f: exact network owner move and retired legacy forwarding facade."""
    checkpoint = "dab6c9b0a28329d13dbb6840ba88a3f79fba6ef8"
    old = SOURCE + "ktx/Nets.kt"
    new = SOURCE + "util/network/Nets.kt"
    expected = git("show", checkpoint + ":" + old).replace(
        "package " + PREFIX + ".ktx\n", "package " + PREFIX + ".util.network\n", 1)
    if sources.get(new) != apply_parent_moves(expected, new) or (ROOT / old).exists():
        raise SystemExit("Network helper implementation changed beyond package relocation or legacy facade remains")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if "- " + new not in workflow or "- " + old in workflow:
        raise SystemExit("Network helper regression trigger differs")
    print("Network helper layout verified: exact relocated owner; legacy forwarding facade retired")


def report_network_helper_consumers():
    """13.5a12f: closure inventory for the removed network helper facade."""
    owner = SOURCE + "util/network/Nets.kt"
    names = ("linkBuilder", "toLink", "isIpAddress", "isIpAddressV6",
             "unwrapIPV6Host", "wrapIPV6Host", "wrapUri", "mkPort", "USER_AGENT", "NetsKt")
    symbols = r"(?:" + "|".join(map(re.escape, names)) + r")"
    token = re.compile(r"\b" + symbols + r"\b")
    direct = re.compile(r"\bcom[./]niefigger[./]hub[./]ktx[./]" + symbols + r"\b")
    scope = re.compile(r"(?m)^[ \t]*(?:package[ \t]+com\.niefigger\.hub\.ktx[ \t]*;?[ \t]*$"
                       r"|import[ \t]+com\.niefigger\.hub\.ktx\.(?:\*|" + symbols +
                       r"(?:[ \t]+as[ \t]+\w+)?)[ \t]*;?[ \t]*(?://[^\n]*)?$)")
    visible = set()
    refs = collections.Counter()
    direct_refs = collections.Counter()
    reviewed = {layout_path(SOURCE + relative): set(names)
                for group in (NETWORK_EXPLICIT_D1, NETWORK_WILDCARD_E1, NETWORK_WILDCARD_E2)
                for relative, names in group.items()}
    reviewed.update({path: set(names) for path, names in NETWORK_EXPLICIT_D2.items()})
    # Transport extraction moved the live User-Agent consumer and added its JVM fixture.
    del reviewed[SOURCE + "subscription/http/SubscriptionAcquisition.kt"]
    reviewed[SOURCE + "subscription/http/SubscriptionHttpClient.kt"] = {"USER_AGENT"}
    reviewed[SOURCE.replace("/main/", "/test/") + "subscription/http/SubscriptionHttpClientTest.kt"] = {"USER_AGENT"}
    java = {SOURCE + "fmt/AbstractBean.java": {"NetsKt", "wrapIPV6Host", "unwrapIPV6Host"},
            SOURCE + "fmt/hysteria/HysteriaBean.java": {"NetsKt", "wrapIPV6Host"}}
    unrelated = SOURCE + "utils/V2RayNgCompat.kt"
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if path == owner or not path.endswith((".kt", ".kts", ".java", ".xml", ".pro", ".aidl",
                                               ".gradle", ".properties", ".go", ".c", ".h", ".cpp",
                                               ".sh", ".json", ".txt")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        scopes = list(scope.finditer(value))
        if scopes:
            visible.add(path)
            for match in scopes:
                print("NETWORK_SCOPE", path, match.group(0).strip())
        for match in direct.finditer(value):
            direct_refs[path] += 1
            line = value.count("\n", 0, match.start()) + 1
            print("NETWORK_DIRECT", f"{path}:{line}", match.group(0))
        aliases = re.findall(r"(?m)^[ \t]*import[ \t]+com\.niefigger\.hub\.ktx\."
                             + symbols + r"[ \t]+as[ \t]+(\w+)", value)
        pattern = re.compile(r"\b(?:" + "|".join(map(re.escape, (*names, *aliases))) + r")\b") if aliases else token
        counts = collections.Counter()
        for match in pattern.finditer(value):
            name = match.group(0)
            line = value.count("\n", 0, match.start()) + 1
            counts[name] += 1
            print("NETWORK_CANDIDATE", f"{path}:{line}", name, "visible" if scopes else "other")
        if "ktx/Nets.kt" in value or direct.search(value):
            unexpected.append(path + ": stale owner reference")
        if counts:
            refs[path] = sum(counts.values())
            print("NETWORK_FILE", path, dict(sorted(counts.items())))
            if path in reviewed:
                if set(counts) != reviewed[path] or any("import " + PREFIX + ".util.network." + name + "\n" not in value for name in reviewed[path]):
                    unexpected.append(path + ": reviewed Kotlin imports or symbols differ")
            elif path in java:
                if set(counts) != java[path] or "import " + PREFIX + ".util.network.NetsKt;" not in value:
                    unexpected.append(path + ": reviewed Java facade or symbols differ")
            elif path == layout_path(unrelated):
                baseline = git("show", "4e3d49e07ca1a02aa10a6fa342d00eaac4db7a15:" + unrelated)
                if counts != {"isIpAddress": 1} or value != apply_parent_moves(baseline, unrelated):
                    unexpected.append(path + ": unrelated IP member changed")
            else:
                unexpected.append(path + ": unreviewed network helper candidate")
    print("NETWORK_VISIBLE_FILES", len(visible))
    print("NETWORK_DIRECT_FILES", len(direct_refs), "references", sum(direct_refs.values()))
    print("NETWORK_CANDIDATE_FILES", len(refs), "references", sum(refs.values()))
    print("NETWORK_INVENTORY_LIMITS: lexical names can include unrelated members, comments and strings; "
          "review receivers, aliases, qualified calls, JVM facade and constant usage; no semantic or external binary resolution")
    if set(refs) != set(reviewed) | set(java) | {layout_path(unrelated)}:
        unexpected.append("consumer file inventory differs from reviewed 22 consumers plus unrelated member")
    if unexpected:
        raise SystemExit("Network helper closure fence: " + "; ".join(unexpected))
    print("Network helper closure verified: 22 reviewed consumers, one unrelated member, zero legacy references")


def apply_format_base64_caller(value, relative):
    if relative != "group/SubscriptionFormatParser.kt":
        return value
    anchor = "import " + PREFIX + ".ktx.*\n"
    if value.count(anchor) != 1:
        raise SystemExit("Missing historical Base64 caller import anchor")
    return value.replace(anchor, anchor + "import " + PREFIX + ".util.encoding.decodeBase64UrlSafe\n", 1)


def extract_format_base64(value):
    fragment = "fun String.decodeBase64UrlSafe(): String {\n    return String(Util.b64Decode(this))\n}\n"
    old_import = "import " + PREFIX + ".utils.Util\n"
    if value.count(fragment + "\n") != 1 or value.count(old_import) != 1:
        raise SystemExit("Missing historical Base64 extension or import")
    remaining = value.replace(old_import, "", 1).replace(fragment + "\n", "", 1)
    owner = "package " + PREFIX + ".util.encoding\n\n" + old_import + "\n" + fragment
    return remaining, owner


def verify_format_base64_layout(sources):
    """13.5a13b: exact isolated Base64 extraction and one caller import."""
    checkpoint = "eccb45c8a44ce15ede52be704b97b1dac244f2f2"
    old = SOURCE + "ktx/Formats.kt"
    new = SOURCE + "util/encoding/Base64.kt"
    caller = SOURCE + "group/SubscriptionFormatParser.kt"
    remaining, owner = extract_format_base64(git("show", checkpoint + ":" + old))
    remaining, _ = extract_format_defaults(remaining)
    remaining, _ = extract_format_json(remaining)
    if sources.get(SOURCE + FORMAT_PROFILE_OWNER) != relocate_format_profile(remaining) or sources.get(new) != apply_parent_moves(owner, new):
        raise SystemExit("Base64 extraction changed reviewed helper or remaining Formats source")
    relative = caller.removeprefix(SOURCE)
    expected = apply_format_base64_caller(git("show", checkpoint + ":" + caller), relative)
    expected = apply_format_profile_caller(expected, relative)
    if sources.get(layout_path(caller)) != apply_utils_caller(expected, caller):
        raise SystemExit("Base64 caller changed beyond reviewed import")
    caller = layout_path(caller)
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if any("- " + path not in workflow for path in (SOURCE + FORMAT_PROFILE_OWNER, new, caller)):
        raise SystemExit("Missing Base64 extraction regression trigger")
    unexpected = []
    token = re.compile(r"\bdecodeBase64UrlSafe\b")
    stale = re.compile(r"com[./]niefigger[./]hub[./]ktx[./](?:FormatsKt[./])?decodeBase64UrlSafe\b")
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if not path.endswith((".kt", ".kts", ".java", ".xml", ".pro", ".aidl", ".gradle",
                              ".properties", ".go", ".c", ".h", ".cpp", ".sh", ".json", ".txt")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if stale.search(value) or (token.search(value) and path not in (new, caller)):
            unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed Base64 extension references: " + ", ".join(unexpected))
    print("Format Base64 extraction verified: exact body, one direct caller, no legacy reference")


FORMAT_DEFAULTS_EXPLICIT = (
    "database/GroupPersistence.kt", "database/ImportedChainInsertion.kt",
    "database/ProfileManager.kt", "database/ProxyGroup.kt", "proxy/anytls/AnyTLSSettingsActivity.kt",
    "ui/GroupSettingsActivity.kt", "ui/profile/HysteriaSettingsActivity.kt",
    "ui/profile/MieruSettingsActivity.kt", "ui/profile/TuicSettingsActivity.kt",
)
FORMAT_DEFAULTS_WILDCARD = (
    "fmt/trojan_go/TrojanGoFmt.kt", "group/SubscriptionJsonParser.kt", "ui/profile/ProfileSettingsActivity.kt",
)


def apply_format_defaults_caller(value, relative):
    new = "import " + PREFIX + ".util.serialization.applyDefaultValues\n"
    if relative in FORMAT_DEFAULTS_EXPLICIT:
        old = "import " + PREFIX + ".ktx.applyDefaultValues\n"
        replacement = new
    elif relative in FORMAT_DEFAULTS_WILDCARD:
        old = "import " + PREFIX + ".ktx.*\n"
        replacement = old + new
    else:
        return value
    if value.count(old) != 1 or new in value:
        raise SystemExit("Missing reviewed default-values import anchor: " + relative)
    return value.replace(old, replacement, 1)


def extract_format_defaults(value):
    old_import = "import " + PREFIX + ".fmt.Serializable\n"
    marker = "\n\nfun <T : Serializable> T.applyDefaultValues()"
    if value.count(marker) != 1 or value.count(old_import) != 1:
        raise SystemExit("Missing historical default-values extension or import")
    start = value.index(marker)
    remaining = value[:start].replace(old_import, "", 1) + "\n"
    owner = "package " + PREFIX + ".util.serialization\n\n" + old_import + "\n" + value[start:].strip() + "\n"
    return remaining, owner


def verify_format_defaults_layout(sources):
    checkpoint = "7e89939b5e842380c5f9feb78a6616ff71ff39f9"
    old = SOURCE + "ktx/Formats.kt"
    new = SOURCE + "util/serialization/DefaultValues.kt"
    callers = FORMAT_DEFAULTS_EXPLICIT + FORMAT_DEFAULTS_WILDCARD
    remaining, owner = extract_format_defaults(git("show", checkpoint + ":" + old))
    remaining, _ = extract_format_json(remaining)
    if sources.get(SOURCE + FORMAT_PROFILE_OWNER) != relocate_format_profile(remaining) or sources.get(new) != owner:
        raise SystemExit("Default-values extraction changed the reviewed helper or remaining Formats source")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in callers:
        path = SOURCE + relative
        expected = apply_format_defaults_caller(git("show", checkpoint + ":" + path), relative)
        expected = apply_format_json_caller(expected, relative)
        expected = apply_utils_caller(expected, path)
        path = layout_path(path)
        expected = apply_reviewed_ui_changes(expected, path.removeprefix(SOURCE))
        if relative == "database/ProxyGroup.kt":
            expected = apply_reviewed_group_locale(expected)
        if not source_matches(sources.get(path), expected, path) or "- " + path not in workflow:
            raise SystemExit("Default-values caller or regression trigger changed: " + path)
    if "- " + new not in workflow:
        raise SystemExit("Missing default-values owner regression trigger")
    token = re.compile(r"\bapplyDefaultValues\b")
    allowed = {new, *(layout_path(SOURCE + relative) for relative in callers)}
    suffixes = (".kt", ".kts", ".java", ".xml", ".aidl", ".pro", ".gradle", ".properties",
                ".go", ".c", ".h", ".cpp", ".sh", ".json", ".txt")
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if path not in allowed and path.endswith(suffixes) and token.search((ROOT / path).read_text(encoding="utf-8")):
            raise SystemExit("Unreviewed default-values reference: " + path)
    print("Default-values extension verified: exact body and twelve import-only consumers")


FORMAT_JSON_CALLERS = {
    "fmt/hysteria/HysteriaFmt.kt": ("getBool", "getIntNya", "getStr", "toStringPretty"),
    "fmt/shadowsocks/ShadowsocksFmt.kt": ("getIntNya", "getStr"),
    "fmt/trojan_go/TrojanGoFmt.kt": ("toStringPretty",),
    "fmt/v2ray/V2RayFmt.kt": ("getStr",),
    "group/SubscriptionJsonParser.kt": ("toStringPretty",),
    "ui/profile/ConfigEditActivity.kt": ("toStringPretty",),
}


def apply_format_json_caller(value, relative):
    names = FORMAT_JSON_CALLERS.get(relative)
    if not names:
        return value
    imports = "".join("import " + PREFIX + ".util.json." + name + "\n" for name in names)
    if relative == "ui/profile/ConfigEditActivity.kt":
        anchor = "import " + PREFIX + ".ktx.toStringPretty\n"
    else:
        anchor = "import " + PREFIX + ".ktx.*\n"
        imports = anchor + imports
    if value.count(anchor) != 1:
        raise SystemExit("Missing reviewed JSON import anchor: " + relative)
    return value.replace(anchor, imports, 1)


def extract_format_json(value):
    start = value.index("// JSON & Base64\n\n")
    end = value.index("// Sub\n\n", start)
    body = value[start:end].removeprefix("// JSON & Base64\n\n").rstrip()
    imports = (
        "com.google.gson.JsonParser", PREFIX + ".utils.JavaUtil.gson",
        "org.json.JSONArray", "org.json.JSONException", "org.json.JSONObject",
    )
    remaining = value[:start] + value[end:]
    lines = "".join("import " + name + "\n" for name in imports)
    for line in lines.splitlines(keepends=True):
        if remaining.count(line) != 1:
            raise SystemExit("Missing historical JSON import: " + line.strip())
        remaining = remaining.replace(line, "", 1)
    return remaining, "package " + PREFIX + ".util.json\n\n" + lines + "\n" + body + "\n"


def verify_format_json_layout(sources):
    checkpoint = "e53e8435a64ac14082c16abc65b0f661bfeca86a"
    old = SOURCE + "ktx/Formats.kt"
    new = SOURCE + "util/json/JsonExtensions.kt"
    remaining, owner = extract_format_json(git("show", checkpoint + ":" + old))
    if sources.get(SOURCE + FORMAT_PROFILE_OWNER) != relocate_format_profile(remaining) or sources.get(new) != apply_parent_moves(owner, new):
        raise SystemExit("JSON extraction changed reviewed bodies or remaining Formats source")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in FORMAT_JSON_CALLERS:
        path = SOURCE + relative
        expected = apply_format_json_caller(git("show", checkpoint + ":" + path), relative)
        expected = apply_utils_caller(expected, path)
        path = layout_path(path)
        expected = apply_reviewed_ui_changes(expected, path.removeprefix(SOURCE))
        if sources.get(path) != expected or "- " + path not in workflow:
            raise SystemExit("JSON caller or regression trigger changed: " + path)
    if "- " + new not in workflow:
        raise SystemExit("Missing JSON owner regression trigger")
    distinct = r"(?:toStringPretty|isJsonObjectValid|getStr|getBool|getIntNya)"
    legacy = re.compile(r"com[./]niefigger[./]hub[./]ktx[./](?:FormatsKt[./])?(?:"
                        + distinct + r"|forEach|filterIsInstance)\b")
    allowed = {new, *(layout_path(SOURCE + relative) for relative in FORMAT_JSON_CALLERS)}
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if not path.endswith((".kt", ".kts", ".java", ".xml", ".aidl", ".pro", ".sh")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if legacy.search(value) or (path not in allowed and re.search(r"\b" + distinct + r"\b", value)):
            raise SystemExit("Unreviewed JSON extension reference: " + path)
    print("JSON extensions verified: eight exact helpers and six import-only consumers")


FORMAT_PROFILE_OWNER = "fmt/importing/ProfileLinkParser.kt"
FORMAT_PROFILE_CALLERS = {
    "ui/MainActivity.kt": ("parseProxies", False),
    "ui/ConfigurationFragment.kt": ("SubscriptionFoundException", False),
    "ui/ScannerActivity.kt": ("SubscriptionFoundException", True),
    "group/SubscriptionFormatParser.kt": ("parseProxies", True),
    "fmt/ClipboardLinksImportTest.kt": ("SubscriptionFoundException", False),
    "group/SubscriptionFormatParserTest.kt": ("SubscriptionFoundException", False),
    "widget/QrImportPayloadTest.kt": ("SubscriptionFoundException", False),
}


def relocate_format_profile(value):
    old_package = "package " + PREFIX + ".ktx\n"
    label = "// Sub\n\n"
    if value.count(old_package) != 1 or value.count(label) != 1:
        raise SystemExit("Missing historical profile link parser package or section")
    return value.replace(old_package, "package " + PREFIX + ".fmt.importing\n", 1).replace(label, "", 1)


def apply_format_profile_caller(value, relative):
    if relative not in FORMAT_PROFILE_CALLERS:
        return value
    name, wildcard = FORMAT_PROFILE_CALLERS[relative]
    old = "import " + PREFIX + ".ktx." + ("*" if wildcard else name) + "\n"
    new = "import " + PREFIX + ".fmt.importing." + name + "\n"
    if value.count(old) != 1:
        raise SystemExit("Missing reviewed profile import anchor: " + relative)
    return value.replace(old, (old if wildcard else "") + new, 1)


def verify_format_profile_layout(sources):
    checkpoint = "362f6e2ef7fb150ed4c2ce4623d6a5473c963599"
    old = SOURCE + "ktx/Formats.kt"
    new = SOURCE + FORMAT_PROFILE_OWNER
    expected = relocate_format_profile(git("show", checkpoint + ":" + old))
    if old in sources or (ROOT / old).exists() or sources.get(new) != expected:
        raise SystemExit("Legacy Formats source returned or the reviewed profile link parser changed")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if "- " + old in workflow or "- " + new not in workflow:
        raise SystemExit("Profile link parser regression trigger changed")
    allowed = {new}
    for relative in FORMAT_PROFILE_CALLERS:
        source_root = SOURCE.replace("/main/", "/test/") if relative.endswith("Test.kt") else SOURCE
        path = source_root + relative
        expected = apply_format_profile_caller(git("show", checkpoint + ":" + path), relative)
        expected = apply_utils_caller(expected, path)
        path = layout_path(path)
        expected = apply_reviewed_ui_changes(expected, path.removeprefix(SOURCE))
        actual = historical_working_source(path, (ROOT / path).read_text(encoding="utf-8"))
        if actual != expected or "- " + path not in workflow:
            raise SystemExit("Profile link parser caller or regression trigger changed: " + path)
        allowed.add(path)
    happ_fixture = SOURCE.replace("/main/", "/test/") + "subscription/parse/HappSubscriptionLinkTest.kt"
    if (ROOT / happ_fixture).read_text(encoding="utf-8") != git("show", "1e28a0a0a6a62f4d8adaa9944d43326ce9255c22:" + happ_fixture) or "- " + happ_fixture not in workflow:
        raise SystemExit("Happ subscription dispatch regression fixture changed: " + happ_fixture)
    allowed.add(happ_fixture)
    tokens = re.compile(r"\b(?:parseProxies|SubscriptionFoundException|FormatsKt)\b|ktx/Formats\.kt")
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if path not in allowed and path.endswith((".kt", ".kts", ".java", ".xml", ".aidl", ".pro", ".sh")):
            if tokens.search((ROOT / path).read_text(encoding="utf-8")):
                raise SystemExit("Unreviewed profile link parser or old Formats reference: " + path)
    print("Profile link parser verified: exact definitions, seven caller imports and Formats.kt retired")


def report_format_helper_consumers():
    """13.5a13a: read-only inventory before splitting mixed format helpers."""
    owner = SOURCE + "ktx/Formats.kt"
    distinct = ("toStringPretty", "isJsonObjectValid", "getStr", "getBool", "getIntNya",
                "decodeBase64UrlSafe", "SubscriptionFoundException", "parseProxies",
                "applyDefaultValues", "FormatsKt")
    common = ("forEach", "filterIsInstance")
    names = distinct + common
    symbols = r"(?:" + "|".join(map(re.escape, names)) + r")"
    distinct_token = re.compile(r"\b(?:" + "|".join(map(re.escape, distinct)) + r")\b")
    scope = re.compile(r"(?m)^[ \t]*(?:package[ \t]+com\.niefigger\.hub\.ktx[ \t]*;?[ \t]*$"
                       r"|import[ \t]+(?:static[ \t]+)?com\.niefigger\.hub\.ktx\.(?:\*|" + symbols +
                       r"(?:\.\w+)?(?:[ \t]+as[ \t]+\w+)?)[ \t]*;?[ \t]*(?://[^\n]*)?$)")
    direct = re.compile(r"\bcom[./]niefigger[./]hub[./]ktx[./]" + symbols + r"\b")
    aliases_pattern = re.compile(r"(?m)^[ \t]*import[ \t]+com\.niefigger\.hub\.ktx\."
                                 + symbols + r"[ \t]+as[ \t]+(\w+)")
    common_pattern = re.compile(r"\b(?:forEach|filterIsInstance)\s*(?:\(|\{|<)|::\s*(?:forEach|filterIsInstance)\b")
    visible = set()
    direct_count = 0
    distinct_files = set()
    common_files = set()
    common_count = 0
    for path in git("ls-files", "--", "app/src", "buildScript").splitlines():
        if path == owner or not path.endswith((".kt", ".kts", ".java", ".xml", ".pro", ".aidl",
                                               ".gradle", ".properties", ".go", ".c", ".h", ".cpp",
                                               ".sh", ".json", ".txt")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        scopes = list(scope.finditer(value))
        if scopes:
            visible.add(path)
            for match in scopes:
                print("FORMAT_SCOPE", path, match.group(0).strip())
        for match in direct.finditer(value):
            direct_count += 1
            print("FORMAT_DIRECT", f"{path}:{value.count(chr(10), 0, match.start()) + 1}", match.group(0))
        aliases = aliases_pattern.findall(value)
        pattern = re.compile(r"\b(?:" + "|".join(map(re.escape, (*distinct, *aliases))) + r")\b") if aliases else distinct_token
        counts = collections.Counter()
        for match in pattern.finditer(value):
            counts[match.group(0)] += 1
            print("FORMAT_CANDIDATE", f"{path}:{value.count(chr(10), 0, match.start()) + 1}", match.group(0))
        if counts:
            distinct_files.add(path)
            print("FORMAT_FILE", path, dict(sorted(counts.items())))
        if scopes and path.endswith((".kt", ".kts", ".java")):
            matches = list(common_pattern.finditer(value))
            if matches:
                common_files.add(path)
                common_count += len(matches)
                print("FORMAT_COMMON", path, len(matches),
                      "lines", ",".join(str(value.count("\n", 0, m.start()) + 1) for m in matches))
    print("FORMAT_VISIBLE_FILES", len(visible))
    print("FORMAT_DIRECT_REFERENCES", direct_count)
    print("FORMAT_DISTINCT_FILES", len(distinct_files))
    print("FORMAT_COMMON_FILES", len(common_files), "candidates", common_count)
    print("FORMAT_INVENTORY_LIMITS: forEach/filterIsInstance overlap with Kotlin standard library; "
          "distinct names and aliases may include unrelated members, comments or strings; "
          "review actual receivers and inline/Java ABI before moving; no semantic resolution")


def verify_logging_owner_layout(sources):
    """13.5a8a/d6/a9b: retain the relocated logger; close the unused legacy stream file."""
    checkpoint = "d1e23f296da1b6a1c90957ae1102a949554f0581"
    old = SOURCE + "ktx/Logs.kt"
    new = SOURCE + "util/logging/Logs.kt"
    original = git("show", checkpoint + ":" + old)
    if sources.get(new) != relocate_logging_owner(original):
        raise SystemExit("Logging owner changed beyond reviewed relocation")
    if (ROOT / old).exists() or old in sources:
        raise SystemExit("Retired logging/stream source reintroduced")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if "- " + old in workflow:
        raise SystemExit("Retired stream source trigger remains")
    for path in (new, SOURCE + "fmt/KryoConverters.java", SOURCE + "proxy/legacy/LegacyPluginBean.java", SOURCE + "utils/JavaUtil.java"):
        destination = layout_path(path)
        if "- " + destination not in workflow:
            raise SystemExit("Missing logging regression trigger: " + destination)
        if path != new:
            expected = apply_logging_java_import(git("show", checkpoint + ":" + path), path)
            if sources.get(destination) != apply_parent_moves(expected, path):
                raise SystemExit("Java logging caller changed beyond import: " + path)
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if path.endswith(".java"):
            value = (ROOT / path).read_text(encoding="utf-8")
            if re.search(r"com\.niefigger\.hub\.ktx\.(?:Logs|LogsKt)\b", value):
                unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed legacy Java logging references: " + ", ".join(unexpected))
    print("Logging owner verified: exact object, temporary alias removed, three Java imports and unused stream file retired")


def verify_diagnostic_redactor_layout(sources):
    """Exact first parent-package relocation, with a complete tracked-source token fence."""
    checkpoint = "33668ee6ad3a645bf810e8431a22843c2e0f5550"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    host = (ROOT / "buildScript/test/transport-jvm/build.gradle.kts").read_text(encoding="utf-8")
    for old, new in (
        ("app/src/main/java/com/niefigger/hub/ktx/LogRedactor.kt", "app/src/main/java/com/niefigger/hub/util/logging/LogRedactor.kt"),
        ("app/src/test/java/com/niefigger/hub/ktx/LogRedactorTest.kt", "app/src/test/java/com/niefigger/hub/util/logging/LogRedactorTest.kt"),
    ):
        if (ROOT / old).exists():
            raise SystemExit("Old redactor path still exists: " + old)
        expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.logging\n", 1)
        expected = replay_reviewed_commit(expected, new, "9b111296490b8dd4ec964b28d6ca1a42fa155e81")
        if (ROOT / new).read_text(encoding="utf-8") != expected:
            raise SystemExit("Diagnostic redaction implementation or fixture changed: " + new)
        if "- " + new not in workflow or "- " + old in workflow or new.split("/java/")[1] not in host:
            raise SystemExit("Redactor regression registration changed: " + new)
    if "com.niefigger.hub.util.logging.LogRedactorTest" not in host or "com.niefigger.hub.ktx.LogRedactor" in host:
        raise SystemExit("Redactor host fixture selector changed")
    consumers = (
        "app/src/main/java/com/niefigger/hub/ktx/Logs.kt",
        "app/src/main/java/com/niefigger/hub/utils/SendLog.kt",
        "app/src/main/java/com/niefigger/hub/utils/CrashHandler.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootDaemon.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootLogForwardWorker.kt",
        "app/src/main/java/com/niefigger/hub/bg/root/RootTunDiagnosticsWorker.kt",
        "app/src/main/java/com/niefigger/hub/bg/GuardedProcessPool.kt",
    )
    for path in consumers:
        expected = git("show", checkpoint + ":" + path)
        if path.endswith("/ktx/Logs.kt"):
            expected = expected.replace("import libcore.Libcore\n", "import com.niefigger.hub.util.logging.LogRedactor\nimport libcore.Libcore\n", 1)
            expected = relocate_logging_owner(expected)
            path = SOURCE + "util/logging/Logs.kt"
        else:
            expected = expected.replace("com.niefigger.hub.ktx.LogRedactor", "com.niefigger.hub.util.logging.LogRedactor")
        expected = apply_logging_root_b2(expected, path.removeprefix(SOURCE))
        expected = apply_logging_service_c1(expected, path.removeprefix(SOURCE))
        expected = apply_logging_util_c4(expected, path.removeprefix(SOURCE))
        destination = layout_path(path)
        if sources.get(destination) != apply_utils_caller(expected, path) or "- " + destination not in workflow:
            raise SystemExit("Diagnostic redactor caller changed beyond relocation: " + path)
    allowed = (set(consumers) - {SOURCE + "ktx/Logs.kt"}) | {SOURCE + "util/logging/Logs.kt"} | {"app/src/main/java/com/niefigger/hub/util/logging/LogRedactor.kt", "app/src/test/java/com/niefigger/hub/util/logging/LogRedactorTest.kt"}
    allowed = {layout_path(path) for path in allowed}
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if "com.niefigger.hub.ktx.LogRedactor" in value or (re.search(r"\bLogRedactor\b", value) and path not in allowed and path != "buildScript/test/transport-jvm/build.gradle.kts"):
            unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed diagnostic redactor references: " + ", ".join(unexpected))
    print("Diagnostic redactor layout verified: original algorithm, five fixtures and seven callers unchanged")


def apply_small_ui_helper_imports(expected, relative):
    """Exact reviewed import edits for 13.5a4, shared by historical checks."""
    changes = {
        "ui/AboutFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.extensions.launchCustomTab\n"),),
        "ui/MainActivity.kt": (("import com.niefigger.hub.ktx.launchCustomTab\n", "import com.niefigger.hub.extensions.launchCustomTab\n"),),
        "ui/ConfigurationFragment.kt": (("import com.niefigger.hub.ktx.FixedLinearLayoutManager\n", "import com.niefigger.hub.ui.layout.FixedLinearLayoutManager\n"), ("import com.niefigger.hub.ktx.dp2px\n", "import com.niefigger.hub.util.display.dp2px\n"),),
        "ui/AssetsActivity.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.ui.layout.FixedLinearLayoutManager\n"),),
        "ui/GroupFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.ui.layout.FixedLinearLayoutManager\n"),),
        "ui/RouteFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.ui.layout.FixedLinearLayoutManager\n"),),
        "ui/SettingsPreferenceFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.ui.layout.FixedLinearLayoutManager\n"),),
    }
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            raise SystemExit("Missing small UI helper import anchor: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def apply_dialog_extension_imports(expected, relative):
    changes = {
        "ui/AssetsActivity.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.extensions.alert\nimport com.niefigger.hub.extensions.tryToShow\n"),),
        "ui/BackupFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.extensions.alert\nimport com.niefigger.hub.extensions.tryToShow\n"),),
        "ui/ConfigurationFragment.kt": (("import com.niefigger.hub.ktx.alert\n", "import com.niefigger.hub.extensions.alert\n"), ("import com.niefigger.hub.ktx.tryToShow\n", "import com.niefigger.hub.extensions.tryToShow\n"),),
        "ui/MainActivity.kt": (("import com.niefigger.hub.ktx.alert\n", "import com.niefigger.hub.extensions.alert\n"),),
    }
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            raise SystemExit("Missing dialog extension import anchor: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def apply_coroutine_caller_imports(expected, relative):
    """Reviewed direct imports in 13.5a6b1, no caller body changes."""
    changes = {
        "NieFiggerHub.kt": "runOnDefaultDispatcher",
        "bg/HubConnection.kt": "runOnMainDispatcher",
        "bg/ServiceNotification.kt": "runOnMainDispatcher",
        "net/LocalResolverImpl.kt": "runOnIoDispatcher",
        "TempDatabase.kt": "processCoroutineScope",
        "database/preference/PublicDatabase.kt": "processCoroutineScope",
    }
    name = changes.get(relative)
    if name is not None:
        old = "import com.niefigger.hub.ktx." + name + "\n"
        new = "import com.niefigger.hub.util.coroutines." + name + "\n"
        if expected.count(old) != 1:
            raise SystemExit("Missing coroutine caller import anchor: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def verify_coroutine_caller_layout_b1(sources):
    checkpoint = "5a2984f7ae16ca93cf3f44cb88c6772299fb8e19"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in ("NieFiggerHub.kt", "bg/HubConnection.kt", "bg/ServiceNotification.kt", "net/LocalResolverImpl.kt", "TempDatabase.kt", "database/preference/PublicDatabase.kt"):
        path = SOURCE + relative
        expected = apply_coroutine_caller_imports(git("show", checkpoint + ":" + path), relative)
        expected = apply_logging_service_c1(expected, relative)
        expected = apply_logging_infra_c3(expected, relative)
        expected = apply_logging_hub_qualified_followup(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        if sources.get(path) != expected:
            raise SystemExit("Coroutine caller changed beyond reviewed import: " + path)
        if "- " + path not in workflow:
            raise SystemExit("Missing coroutine caller regression trigger: " + path)
    print("Coroutine caller layout b1 verified: six direct imports, original call sites and scope identity")


def apply_coroutine_lifecycle_imports(expected, relative):
    """Reviewed direct and wildcard import edits in 13.5a6b2."""
    changes = {
        "BootReceiver.kt": (("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "bg/RootService.kt": (("import com.niefigger.hub.ktx.runOnMainDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "bg/ServiceResourceCleanup.kt": (("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "utils/DefaultNetworkListener.kt": (("import com.niefigger.hub.ktx.processCoroutineScope\n", "import com.niefigger.hub.util.coroutines.processCoroutineScope\n"),),
        "bg/ServiceEvents.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\nimport com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "bg/ServiceProfileSelection.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "bg/ServiceSessionLifecycle.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "bg/proto/BoxInstance.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.processCoroutineScope\n"),),
    }
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            raise SystemExit("Missing lifecycle coroutine import anchor: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def verify_coroutine_caller_layout_b2(sources):
    checkpoint = "ceb980cf3a70e85209464efa5a6603f537214fcc"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in ("BootReceiver.kt", "bg/RootService.kt", "bg/ServiceResourceCleanup.kt", "utils/DefaultNetworkListener.kt", "bg/ServiceEvents.kt", "bg/ServiceProfileSelection.kt", "bg/ServiceSessionLifecycle.kt", "bg/proto/BoxInstance.kt"):
        path = SOURCE + relative
        expected = apply_coroutine_lifecycle_imports(git("show", checkpoint + ":" + path), relative)
        expected = apply_logging_service_c1(expected, relative)
        expected = apply_logging_infra_c3(expected, relative)
        expected = apply_logging_wildcard_d2(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        if sources.get(layout_path(path)) != expected:
            raise SystemExit("Lifecycle coroutine caller changed beyond imports: " + path)
        if "- " + layout_path(path) not in workflow:
            raise SystemExit("Missing lifecycle coroutine regression trigger: " + path)
    print("Coroutine caller layout b2 verified: eight boot, service and network files; original bodies unchanged")


def apply_coroutine_editor_imports(expected, relative):
    """Reviewed imports and qualified dispatcher references in 13.5a6b3."""
    changes = {
        "group/GroupUpdater.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ktx/Utils.kt": (("import kotlinx.coroutines.Dispatchers\n", "import com.niefigger.hub.util.coroutines.processCoroutineScope\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\nimport kotlinx.coroutines.Dispatchers\n"),),
        "proxy/anytls/AnyTLSSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "proxy/config/ConfigSettingActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "proxy/shadowtls/ShadowTLSSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/HysteriaSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/MieruSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/NaiveSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/SSHSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/ShadowsocksSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/SocksSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/StandardV2RaySettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/TrojanGoSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/TuicSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
        "ui/profile/WireGuardSettingsActivity.kt": (("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"),),
    }
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            raise SystemExit("Missing editor coroutine reference anchor: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def verify_coroutine_caller_layout_b3(sources):
    checkpoint = "17ca110f26cd0ec23c99da02ca2f4b56a83469cb"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in ("group/GroupUpdater.kt", "ktx/Utils.kt", "proxy/anytls/AnyTLSSettingsActivity.kt", "proxy/config/ConfigSettingActivity.kt", "proxy/shadowtls/ShadowTLSSettingsActivity.kt", "ui/profile/HysteriaSettingsActivity.kt", "ui/profile/MieruSettingsActivity.kt", "ui/profile/NaiveSettingsActivity.kt", "ui/profile/SSHSettingsActivity.kt", "ui/profile/ShadowsocksSettingsActivity.kt", "ui/profile/SocksSettingsActivity.kt", "ui/profile/StandardV2RaySettingsActivity.kt", "ui/profile/TrojanGoSettingsActivity.kt", "ui/profile/TuicSettingsActivity.kt", "ui/profile/WireGuardSettingsActivity.kt"):
        path = SOURCE + relative
        expected = apply_coroutine_editor_imports(git("show", checkpoint + ":" + path), relative)
        expected = apply_logging_wildcard_d3(expected, relative)
        expected = apply_network_wildcard_e2(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        if path == LEGACY_UTILS:
            verify_utils_partition(expected, sources, workflow)
            continue
        expected = apply_reviewed_ui_changes(apply_utils_caller(expected, path), relative)
        if sources.get(path) != expected:
            raise SystemExit("Editor coroutine caller changed beyond reviewed references: " + path)
        if "- " + path not in workflow:
            raise SystemExit("Missing editor coroutine regression trigger: " + path)
    print("Coroutine caller layout b3 verified: fifteen subscription, utility and editor callers")


def apply_coroutine_ui_imports(expected, relative):
    """Reviewed direct imports and explicit wildcard overrides in 13.5a6b4."""
    changes = {
        "ui/AppListActivity.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/AppManagerActivity.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/ConfigurationFragment.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"), ("import com.niefigger.hub.ktx.runOnLifecycleDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnLifecycleDispatcher\n"), ("import com.niefigger.hub.ktx.runOnMainDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "ui/GroupSettingsActivity.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/MainActivity.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/RouteSettingsActivity.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/StunActivity.kt": (("import com.niefigger.hub.ktx.onMainDispatcher\n", "import com.niefigger.hub.util.coroutines.onMainDispatcher\n"), ("import com.niefigger.hub.ktx.runOnDefaultDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/SwitchActivity.kt": (("import com.niefigger.hub.ktx.runOnMainDispatcher\n", "import com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "ui/AboutFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\nimport com.niefigger.hub.util.coroutines.runOnIoDispatcher\nimport com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
        "ui/BackupFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/GroupFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/LogcatFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/NativeSettingsFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\nimport com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"), ("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"), ("com.niefigger.hub.ktx.onMainDispatcher", "com.niefigger.hub.util.coroutines.onMainDispatcher"),),
        "ui/RouteFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/SettingsPreferenceFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"), ("com.niefigger.hub.ktx.runOnDefaultDispatcher", "com.niefigger.hub.util.coroutines.runOnDefaultDispatcher"), ("com.niefigger.hub.ktx.onMainDispatcher", "com.niefigger.hub.util.coroutines.onMainDispatcher"),),
        "ui/profile/ChainSettingsActivity.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\n"),),
        "ui/profile/ProfileSettingsActivity.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.coroutines.onMainDispatcher\nimport com.niefigger.hub.util.coroutines.runOnDefaultDispatcher\nimport com.niefigger.hub.util.coroutines.runOnMainDispatcher\n"),),
    }
    for old, new in changes.get(relative, ()):
        if expected.count(old) != 1:
            raise SystemExit("Missing UI coroutine import anchor: " + relative)
        expected = expected.replace(old, new, 1)
    return expected


def verify_coroutine_caller_layout_b4(sources):
    checkpoint = "2c6640b5849554b067b0fd211622fed54f868139"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for relative in ("ui/AppListActivity.kt", "ui/AppManagerActivity.kt", "ui/ConfigurationFragment.kt", "ui/GroupSettingsActivity.kt", "ui/MainActivity.kt", "ui/RouteSettingsActivity.kt", "ui/StunActivity.kt", "ui/SwitchActivity.kt", "ui/AboutFragment.kt", "ui/BackupFragment.kt", "ui/GroupFragment.kt", "ui/LogcatFragment.kt", "ui/NativeSettingsFragment.kt", "ui/RouteFragment.kt", "ui/SettingsPreferenceFragment.kt", "ui/profile/ChainSettingsActivity.kt", "ui/profile/ProfileSettingsActivity.kt"):
        path = SOURCE + relative
        expected = apply_coroutine_ui_imports(git("show", checkpoint + ":" + path), relative)
        expected = apply_logging_ui_d1(expected, relative)
        expected = apply_logging_wildcard_d4(expected, relative)
        expected = apply_logging_final_d5(expected, relative)
        expected = apply_network_explicit_d2(expected, relative)
        expected = apply_format_defaults_caller(expected, relative)
        expected = apply_format_profile_caller(expected, relative)
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        expected = apply_reviewed_ui_changes(expected, relative)
        if not source_matches(sources.get(path), expected, path):
            raise SystemExit("UI coroutine caller changed beyond reviewed imports: " + path)
        if "- " + path not in workflow:
            raise SystemExit("Missing UI coroutine regression trigger: " + path)
    print("Coroutine caller layout b4 verified: seventeen UI callers, exact original bodies")


def verify_coroutine_owner_layout(sources):
    """13.5a6b5: original coroutine owner, no legacy facade or source references."""
    checkpoint = "5027e827f67500e6f81a0259a22d3402c66859a6"
    old = SOURCE + "ktx/Asyncs.kt"
    new = SOURCE + "util/coroutines/Asyncs.kt"
    expected = git("show", checkpoint + ":" + old).replace(
        "package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.coroutines\n", 1)
    if sources.get(new) != expected or (ROOT / old).exists():
        raise SystemExit("Coroutine owner changed beyond relocation or old facade remains")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    if "- " + new not in workflow or "- " + old in workflow:
        raise SystemExit("Coroutine owner regression trigger differs")
    names = ("processCoroutineScope", "runOnDefaultDispatcher", "runOnLifecycleDispatcher",
             "onDefaultDispatcher", "runOnIoDispatcher", "onIoDispatcher", "runOnMainDispatcher",
             "onMainDispatcher", "runBlockingOnMainDispatcher")
    stale = re.compile(r"com[./]niefigger[./]hub[./]ktx[./](?:" + "|".join(names + ("block", "AsyncsKt")) + r")\b")
    # Check every inventoried name, including wildcard consumers and the same-package Utils.
    # block is a common parameter name; review its three unrelated legacy-package/wildcard users exactly.
    local_block = {SOURCE + "ui/RouteFragment.kt", SOURCE + "ktx/Utils.kt",
                   "app/src/test/java/com/niefigger/hub/database/preference/RoomPreferenceDataStoreTest.kt"}
    unexpected = []
    callers = set()
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro", ".gradle", ".properties", ".go", ".c", ".h", ".cpp", ".sh", ".json", ".txt")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if stale.search(value) or "ktx/Asyncs.kt" in value:
            unexpected.append(path + ": stale facade")
        if path == new or not path.endswith((".kt", ".java", ".kts")):
            continue
        for name in names:
            if re.search(r"\b" + name + r"\b", value):
                callers.add(path)
                if "com.niefigger.hub.util.coroutines." + name not in value:
                    unexpected.append(path + ": missing explicit owner for " + name)
        old_scope = (re.search(r"(?m)^\s*package\s+com\.niefigger\.hub\.ktx\s*$", value)
                     or re.search(r"(?m)^\s*import\s+com\.niefigger\.hub\.ktx\.\*", value))
        if old_scope and re.search(r"\bblock\b", value) and path not in local_block:
            unexpected.append(path + ": unreviewed block candidate")
    if unexpected:
        raise SystemExit("Coroutine reference fence: " + ", ".join(sorted(set(unexpected))))
    # 2db5f795 removed the About screen updater and license coroutine calls.
    about = SOURCE + "ui/AboutFragment.kt"
    reviewed_before = git("show", "2db5f795054e8cf1f64114d81b53773752e5ecfb^:" + about)
    reviewed_after = git("show", "2db5f795054e8cf1f64114d81b53773752e5ecfb:" + about)
    caller_pattern = re.compile(r"\b(?:" + "|".join(names) + r")\b")
    if not caller_pattern.search(reviewed_before) or caller_pattern.search(reviewed_after) or about in callers:
        raise SystemExit("Reviewed About coroutine caller retirement differs")
    resolver = SOURCE + "net/LocalResolverImpl.kt"
    resolver_source = (ROOT / resolver).read_text(encoding="utf-8")
    if (resolver in callers or
            not caller_pattern.search(historical_working_source(resolver, resolver_source)) or
            caller_pattern.search(resolver_source)):
        raise SystemExit("Reviewed pre-29 DNS coroutine caller retirement differs")
    if len(callers) != 45:
        raise SystemExit("Coroutine caller inventory differs from reviewed 45 files: " + str(len(callers)))
    print("Coroutine owner layout verified: exact implementation, 45 direct callers, no legacy facade")


def verify_dialog_extension_layout(sources):
    checkpoint = "3281710df4f90fc2d2493f152995ec63b181273e"
    old = SOURCE + "ktx/Dialogs.kt"
    new = SOURCE + "extensions/Dialogs.kt"
    expected = git("show", checkpoint + ":" + old).replace(
        "package com.niefigger.hub.ktx\n", "package com.niefigger.hub.extensions\n", 1).replace(
        "import com.niefigger.hub.R\n", "import com.niefigger.hub.R\nimport com.niefigger.hub.ktx.Logs\n", 1)
    expected = apply_logging_infra_c3(expected, "extensions/Dialogs.kt")
    expected = apply_parent_moves(expected, new)
    new = layout_path(new)
    if (ROOT / old).exists() or sources.get(new) != expected:
        raise SystemExit("Dialog extensions changed beyond package and import")
    callers = ("ui/AssetsActivity.kt", "ui/BackupFragment.kt", "ui/ConfigurationFragment.kt", "ui/MainActivity.kt")
    allowed = {new}
    for relative in callers:
        path = SOURCE + relative
        expected = apply_dialog_extension_imports(git("show", checkpoint + ":" + path), relative)
        expected = apply_coroutine_ui_imports(expected, relative)
        expected = apply_logging_ui_d1(expected, relative)
        expected = apply_logging_wildcard_d4(expected, relative)
        expected = apply_logging_final_d5(expected, relative)
        expected = apply_network_explicit_d2(expected, relative)
        expected = apply_format_profile_caller(expected, path.removeprefix(SOURCE))
        expected = apply_reviewed_localized_messages(apply_utils_caller(expected, path), relative)
        expected = apply_reviewed_ui_changes(expected, relative)
        if sources.get(path) != expected:
            raise SystemExit("Dialog extension caller changed beyond imports: " + path)
        allowed.add(path)
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in allowed:
        if "- " + path not in workflow:
            raise SystemExit("Missing dialog extension regression trigger: " + path)
    # These are subscription interface members, not the Android extensions.
    unrelated_alert_members = {SOURCE + "database/GroupManager.kt", SOURCE + "ui/subscription/GroupInterfaceAdapter.kt"}
    for path in unrelated_alert_members:
        if sources.get(path) != apply_parent_moves(git("show", checkpoint + ":" + path), path):
            raise SystemExit("Unrelated subscription alert contract changed: " + path)
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        stale = re.search(r"com\.niefigger\.hub\.ktx\.(?:alert|tryToShow|DialogsKt)\b", value)
        other_dialog = re.search(r"\b(?:tryToShow|DialogsKt)\b", value) and path not in allowed
        other_alert = path.endswith((".kt", ".java", ".kts")) and re.search(r"\balert\b", value) and path not in allowed | unrelated_alert_members
        if stale or other_dialog or other_alert:
            unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed dialog extension references: " + ", ".join(unexpected))
    print("Dialog extension layout verified: two alert overloads, tryToShow, four callers and unrelated subscription contract")


def verify_export_document_layout(sources):
    """Preserve SAF naming, MIME, URI handling and both existing JVM fixtures."""
    checkpoint = "2b7647c78f28b382263dd9d8b687f04e0af78049"
    old = SOURCE + "ktx/ExportDocuments.kt"
    new = SOURCE + "util/documents/ExportDocuments.kt"
    test_old = "app/src/test/java/com/niefigger/hub/ktx/ExportDocumentsTest.kt"
    test_new = "app/src/test/java/com/niefigger/hub/util/documents/ExportDocumentsTest.kt"
    changes = {
        "ui/LogcatFragment.kt": (("import com.niefigger.hub.ktx.*\n", "import com.niefigger.hub.ktx.*\nimport com.niefigger.hub.util.documents.CreateExportDocument\nimport com.niefigger.hub.util.documents.ensureExportExtension\n"),),
        "ui/NativeProtonFragment.kt": (("import com.niefigger.hub.ktx.CreateExportDocument\n", "import com.niefigger.hub.util.documents.CreateExportDocument\n"), ("import com.niefigger.hub.ktx.ensureExportExtension\n", "import com.niefigger.hub.util.documents.ensureExportExtension\n"), ("import com.niefigger.hub.ktx.exportMimeType\n", "import com.niefigger.hub.util.documents.exportMimeType\n"),),
        "ui/NativeWarpFragment.kt": (("import com.niefigger.hub.ktx.CreateExportDocument\n", "import com.niefigger.hub.util.documents.CreateExportDocument\n"), ("import com.niefigger.hub.ktx.ensureExportExtension\n", "import com.niefigger.hub.util.documents.ensureExportExtension\n"),),
    }
    for before, after in ((old, new), (test_old, test_new)):
        expected = git("show", checkpoint + ":" + before).replace(
            "package com.niefigger.hub.ktx\n", "package com.niefigger.hub.util.documents\n", 1)
        if after == new:
            expected = apply_reviewed_ui_changes(expected, after.removeprefix(SOURCE))
        if (ROOT / before).exists() or (ROOT / after).read_text(encoding="utf-8") != expected:
            raise SystemExit("Export document relocation changed reviewed content: " + after)
    if len(re.findall(r"@Test\b", (ROOT / test_new).read_text(encoding="utf-8"))) != 2:
        raise SystemExit("Export document JVM fixture count differs")
    allowed = {new, test_new}
    for relative, pairs in changes.items():
        path = SOURCE + relative
        expected = git("show", checkpoint + ":" + path)
        for before, after in pairs:
            if expected.count(before) != 1:
                raise SystemExit("Missing export document import anchor: " + path)
            expected = expected.replace(before, after, 1)
        expected = apply_coroutine_ui_imports(expected, relative)
        expected = apply_logging_ui_d1(expected, relative)
        expected = apply_logging_wildcard_d4(expected, relative)
        expected = apply_logging_final_d5(expected, relative)
        expected = apply_network_explicit_d2(expected, relative)
        expected = apply_format_profile_caller(expected, path.removeprefix(SOURCE))
        expected = apply_utils_caller(expected, path)
        # Native generator consumers are checked through the exact reverse relocation chain.
        # Localized output is first reversed through its reviewed commits by matches_reviewed_source.
        if relative not in ("ui/NativeProtonFragment.kt", "ui/NativeWarpFragment.kt"):
            expected = apply_reviewed_ui_changes(expected, relative)
        if not matches_reviewed_source(path, sources.get(path), expected):
            raise SystemExit("Export document caller differs from its reviewed source: " + path)
        allowed.add(path)
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in allowed:
        if "- " + path not in workflow:
            raise SystemExit("Missing export document regression trigger: " + path)
    token = re.compile(r"\b(?:CreateExportDocument|ensureExportExtension|correctedExportName|exportMimeType|ExportDocumentsKt|ExportDocumentsTest)\b")
    stale = re.compile(r"com\.niefigger\.hub\.ktx\.(?:CreateExportDocument|ensureExportExtension|correctedExportName|exportMimeType|ExportDocumentsKt|ExportDocumentsTest)\b")
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if stale.search(value) or (token.search(value) and path not in allowed):
            unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed export document references: " + ", ".join(unexpected))
    print("Export document layout verified: SAF contract, three callers and two test declarations unchanged")


def verify_small_ui_helper_layout(sources):
    checkpoint = "c24c684c237d1f0682611ca42e385c8916e792db"
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    moves = (
        ("ktx/Browsers.kt", "extensions/Browsers.kt", "extensions", ("launchCustomTab", "BrowsersKt"), ("ui/AboutFragment.kt", "ui/MainActivity.kt")),
        ("ktx/Dimens.kt", "util/display/Dimens.kt", "util.display", ("dp2px", "dp2pxf", "DimensKt"), ("ui/ConfigurationFragment.kt",)),
        ("ktx/Layouts.kt", "ui/layout/Layouts.kt", "ui.layout", ("FixedLinearLayoutManager", "LayoutsKt"), ("ui/AssetsActivity.kt", "ui/ConfigurationFragment.kt", "ui/GroupFragment.kt", "ui/RouteFragment.kt", "ui/SettingsPreferenceFragment.kt")),
    )
    for old, new, package, names, callers in moves:
        original = git("show", checkpoint + ":" + SOURCE + old)
        expected = original.replace("package com.niefigger.hub.ktx\n", "package com.niefigger.hub." + package + "\n", 1)
        if old == "ktx/Browsers.kt":
            expected = expected.replace("import com.niefigger.hub.R\n", "import com.niefigger.hub.R\nimport com.niefigger.hub.ktx.getColorAttr\n", 1)
        destination = layout_path(SOURCE + new)
        expected = apply_reviewed_ui_changes(apply_utils_caller(expected, SOURCE + new), destination.removeprefix(SOURCE))
        if (ROOT / (SOURCE + old)).exists() or sources.get(destination) != expected:
            raise SystemExit("Small UI helper changed beyond relocation: " + new)
        allowed = {destination}
        for relative in callers:
            path = SOURCE + relative
            allowed.add(path)
            expected = apply_small_ui_helper_imports(git("show", checkpoint + ":" + path), relative)
            expected = apply_dialog_extension_imports(expected, relative)
            expected = apply_coroutine_ui_imports(expected, relative)
            expected = apply_logging_ui_d1(expected, relative)
            expected = apply_logging_wildcard_d4(expected, relative)
            expected = apply_logging_final_d5(expected, relative)
            expected = apply_network_explicit_d2(expected, relative)
            expected = apply_format_profile_caller(expected, path.removeprefix(SOURCE))
            expected = apply_reviewed_ui_changes(apply_utils_caller(expected, path), relative)
            if not source_matches(sources.get(path), expected, path):
                raise SystemExit("Small UI helper caller changed beyond import: " + path)
        for path in allowed:
            if "- " + path not in workflow:
                raise SystemExit("Missing small UI helper regression trigger: " + path)
        token = re.compile(r"\b(?:" + "|".join(map(re.escape, names)) + r")\b")
        stale = re.compile(r"com\.niefigger\.hub\.ktx\.(?:" + "|".join(map(re.escape, names)) + r")\b")
        unexpected = []
        for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
            if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro")):
                continue
            value = (ROOT / path).read_text(encoding="utf-8")
            if stale.search(value) or (token.search(value) and path not in allowed):
                unexpected.append(path)
        if unexpected:
            raise SystemExit("Unreviewed small UI helper references: " + ", ".join(unexpected))
    print("Small UI helper layout verified: three files and seven callers, exact bodies")


def verify_parcelable_extension_layout(sources):
    """Package-only Android compatibility helper relocation; preserve both overloads."""
    checkpoint = "9177e048cf42397c9cb9a9cb33c4779371933542"
    old = "app/src/main/java/com/niefigger/hub/ktx/ParcelableCompat.kt"
    new = "app/src/main/java/com/niefigger/hub/extensions/ParcelableCompat.kt"
    expected = git("show", checkpoint + ":" + old).replace("package com.niefigger.hub.ktx\n", "package com.niefigger.hub.extensions\n", 1)
    expected = apply_parent_moves(expected, new)
    new = layout_path(new)
    if (ROOT / old).exists() or sources.get(new) != expected:
        raise SystemExit("Parcelable compatibility helper changed beyond relocation")
    callers = (
        "app/src/main/java/com/niefigger/hub/ui/ConfigurationFragment.kt",
        "app/src/main/java/com/niefigger/hub/ui/ProfileSelectActivity.kt",
        "app/src/main/java/com/github/shadowsocks/plugin/fragment/AlertDialogFragment.kt",
    )
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    for path in callers:
        expected = git("show", checkpoint + ":" + path).replace("import com.niefigger.hub.ktx.parcelableCompat\n", "import com.niefigger.hub.extensions.parcelableCompat\n", 1)
        if path == SOURCE + "ui/ConfigurationFragment.kt":
            expected = apply_small_ui_helper_imports(expected, "ui/ConfigurationFragment.kt")
            expected = apply_dialog_extension_imports(expected, "ui/ConfigurationFragment.kt")
        expected = apply_coroutine_ui_imports(expected, path.removeprefix(SOURCE))
        expected = apply_logging_ui_d1(expected, path.removeprefix(SOURCE))
        expected = apply_logging_wildcard_d4(expected, path.removeprefix(SOURCE))
        expected = apply_logging_final_d5(expected, path.removeprefix(SOURCE))
        expected = apply_network_explicit_d2(expected, path)
        expected = apply_format_profile_caller(expected, path.removeprefix(SOURCE))
        expected = apply_reviewed_ui_changes(apply_utils_caller(expected, path), path.removeprefix(SOURCE))
        # Replay the exact reviewed Auto Select UI delta only for its caller.
        # Keep the historical relocation and the entire current source checked.
        if path == SOURCE + "ui/ConfigurationFragment.kt":
            expected = replay_reviewed_commit(expected, path, "086d537f6a90de28e03787a500a5a3326432ea1a")
            expected = replay_reviewed_commit(expected, path, "737c45dcbb6e2095794fec5230dcc067e9c65b5a")
            expected = replay_reviewed_commit(expected, path, "2cec3095271b671695ce50cde2459aa15faf31c7")
            expected = replay_reviewed_commit(expected, path, "8ccbb16cc283b232dce84fcf04d2039ca28c2921")
            expected = replay_reviewed_commit(expected, path, "3bdcb88456c1cb3caed38ff5fb10d10255f4ec45")
            expected = replay_reviewed_commit(expected, path, "b81d21d00e58033e84e006483a6b0d276c7b22d1")
            expected = replay_reviewed_commit(expected, path, "63f21dbb323d0b8c9cedd3c02c1538b0c7c9cc52")
            expected = replay_reviewed_commit(expected, path, "d353cf84df739c0a8488ecccc9594722ea286832")
            expected = replay_reviewed_commit(expected, path, "4f3106bd4f1433b948fec8f8ef8aec1e47c62fdc")
            expected = replay_reviewed_commit(expected, path, "2aa0c0b70f4a4d52eea736768ff3bf18fa3db27e")
            expected = replay_reviewed_commit(expected, path, "cfc66b77009e59ba715e8bff416f271b7d10b4c7")
            expected = replay_reviewed_commit(expected, path, "9b111296490b8dd4ec964b28d6ca1a42fa155e81")
            expected = replay_reviewed_commit(expected, path, "10f8087674c1c9b671492f6dba6840eb854a90ea")
            expected = replay_reviewed_commit(expected, path, "b51950f217b42ca65bc5d0aca1c012a4c714572f")
        if not source_matches((ROOT / path).read_text(encoding="utf-8"), expected, path):
            raise SystemExit("Parcelable compatibility caller changed beyond import: " + path)
    for path in (new, *callers):
        if "- " + path not in workflow:
            raise SystemExit("Missing Parcelable compatibility regression trigger: " + path)
    allowed = set(callers) | {new}
    unexpected = []
    for path in git("ls-files", "--", "app/src", "buildScript/test/transport-jvm").splitlines():
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro")):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if "com.niefigger.hub.ktx.parcelableCompat" in value or "com.niefigger.hub.ktx.ParcelableCompatKt" in value or (re.search(r"\bparcelableCompat\b", value) and path not in allowed):
            unexpected.append(path)
    if unexpected:
        raise SystemExit("Unreviewed Parcelable compatibility references: " + ", ".join(unexpected))
    print("Parcelable extension layout verified: two overloads, three callers and Android compatibility branches unchanged")


def main(collect=False):
    runner = ArchitectureCheckRunner(collect)
    baseline = measure(read_sources(BASELINE))
    sources = read_sources()
    runner.check(verify_traffic_boundary, sources)
    runner.check(verify_core_boundary, sources)
    runner.check(verify_runtime_state_boundary, sources)
    runner.check(verify_migrated_runtime_consumers, sources)
    report_runtime_state_references(sources)
    runner.check(verify_profile_editor_boundary, sources)
    runner.check(verify_private_binder_contract)
    runner.check(verify_service_state_abi, sources)
    runner.check(verify_dashboard_query_boundary, sources)
    runner.check(verify_selector_boundary, sources)
    runner.check(verify_binder_callback_boundary, sources)
    runner.check(verify_receiver_boundary, sources)
    runner.check(verify_network_observation_boundary, sources)
    runner.check(verify_resource_cleanup_boundary, sources)
    runner.check(verify_session_lifecycle_boundary, sources)
    runner.check(verify_base_service_owner_contract, sources)
    runner.check(verify_root_daemon_contract, sources)
    runner.check(verify_root_interface_policy, sources)
    runner.check(verify_root_selection_inputs, sources)
    runner.check(verify_root_config_json, sources)
    runner.check(verify_root_config_transforms, sources)
    runner.check(verify_root_supervisor_config, sources)
    runner.check(verify_root_native_control, sources)
    runner.check(verify_root_native_queries, sources)
    runner.check(verify_diagnostic_redactor_layout, sources)
    runner.check(verify_logging_owner_layout, sources)
    report_stream_extension_consumers()
    runner.check(verify_preference_delegate_layout, sources)
    runner.check(verify_network_helper_layout, sources)
    runner.check(verify_network_java_callers, sources)
    runner.check(verify_network_explicit_d1, sources)
    runner.check(verify_network_explicit_d2, sources)
    runner.check(verify_network_wildcard_e1, sources)
    runner.check(verify_network_wildcard_e2, sources)
    report_network_helper_consumers()
    runner.check(verify_format_base64_layout, sources)
    runner.check(verify_format_defaults_layout, sources)
    runner.check(verify_format_json_layout, sources)
    runner.check(verify_format_profile_layout, sources)
    runner.check(verify_utils_layout, sources)
    runner.check(verify_parent_layout)
    report_format_helper_consumers()
    runner.check(verify_logging_root_callers_b1, sources)
    runner.check(verify_logging_root_callers_b2, sources)
    runner.check(verify_logging_root_callers_b3, sources)
    runner.check(verify_logging_root_callers_b4, sources)
    runner.check(verify_logging_service_callers_c1, sources)
    runner.check(verify_logging_service_callers_c2, sources)
    runner.check(verify_logging_infra_callers_c3, sources)
    runner.check(verify_logging_util_callers_c4, sources)
    runner.check(verify_logging_ui_callers_d1, sources)
    runner.check(verify_logging_wildcard_callers_d2, sources)
    runner.check(verify_logging_wildcard_callers_d3, sources)
    runner.check(verify_logging_wildcard_callers_d4, sources)
    runner.check(verify_logging_hub_qualified_followup, sources)
    runner.check(verify_logging_final_callers_d5, sources)
    runner.check(verify_parcelable_extension_layout, sources)
    runner.check(verify_small_ui_helper_layout, sources)
    runner.check(verify_export_document_layout, sources)
    runner.check(verify_dialog_extension_layout, sources)
    runner.check(verify_coroutine_owner_layout, sources)
    runner.check(verify_coroutine_caller_layout_b1, sources)
    runner.check(verify_coroutine_caller_layout_b2, sources)
    runner.check(verify_coroutine_caller_layout_b3, sources)
    runner.check(verify_coroutine_caller_layout_b4, sources)
    runner.check(verify_root_diagnostic_workers, sources)
    runner.check(verify_root_diagnostics_checkpoint, sources)
    runner.check(verify_root_downstream_discovery, sources)
    runner.check(verify_root_tether_mailbox, sources)
    runner.check(verify_root_tether_reconciliation, sources)
    runner.check(verify_root_boot_read_boundary, sources)
    runner.check(verify_root_boot_lifecycle_checkpoint, sources)
    runner.check(verify_root_daemon_lifecycle_checkpoint, sources)
    runner.check(verify_root_lifecycle_call_ownership, sources)
    runner.check(verify_root_daemon_facade, sources)
    runner.check(verify_recovery_architecture_checkpoint, sources)
    runner.check(verify_root_recovery_delivery_ownership, sources)
    runner.check(verify_root_watch_ownership, sources)
    runner.check(verify_tether_watchdog_ownership, sources)
    runner.check(verify_network_handover_ownership, sources)
    runner.check(verify_service_control_ownership, sources)
    runner.check(verify_recovery_regression_registration)
    runner.check(verify_config_builder_entry, sources)
    runner.check(verify_config_builder_purpose_entrypoints, sources)
    runner.check(verify_config_chain_regression_registration)
    runner.check(verify_dns_regression_registration)
    runner.check(verify_route_regression_registration)
    runner.check(verify_config_finalization_regression_registration)
    runner.check(verify_subscription_storage_entry, sources)
    runner.check(verify_backup_serialization_boundary, sources)
    runner.check(verify_kryo_helper_layout, sources)
    runner.check(verify_backup_storage_checkpoint, sources)
    runner.check(verify_data_access_entry, sources)
    report_string_set_consumers(sources)
    runner.check(verify_dao_ownership, sources)
    runner.check(verify_order_only_sql, sources)
    runner.check(verify_data_access_checkpoint, sources)
    runner.check(verify_ui_entry_checkpoint, sources)
    runner.check(verify_navigation_file_layout, sources)
    runner.check(verify_main_activity_file_layout)
    runner.check(verify_dashboard_policy_layout)
    runner.check(verify_dashboard_presentation_layout)
    runner.check(verify_assets_file_layout)
    runner.check(verify_dns_editor_file_layout)
    runner.check(verify_backup_ui_file_layout)
    runner.check(verify_service_control_ui_file_layout)
    runner.check(verify_profile_list_file_layout)
    runner.check(verify_profile_testing_subscription_layout)
    runner.check(verify_remaining_ui_helper_layout)
    runner.check(verify_editor_checkpoint_fixtures)
    current_sources = read_sources(raw=True)
    current = measure(current_sources)
    runner.check(verify_ui_boundary, current_sources, current[3])
    for label, result in (("BASELINE", baseline), ("CURRENT", current)):
        files, graph, references, back_edges = result
        print(label, "source files", len(files), "lines", sum(x[0] for x in files),
              "packages", len(graph), "explicit edges", sum(map(len, graph.values())),
              "largest SCC", max(map(len, cycles(graph)), default=0))
        print("LARGEST SOURCES (line count, lexical global token counts)")
        for length, path, counts in sorted(files, key=lambda x: (-x[0], x[1]))[:25]:
            print(length, path.removeprefix(SOURCE), dict(sorted(counts.items())))
        print("GLOBAL TOKEN COUNTS BY PACKAGE")
        for (layer, name), count in sorted(references.items()):
            print(layer, name, count)
        print("IMPLEMENTATION-TO-UI EXPLICIT IMPORTS", len(back_edges))
        for path, target in back_edges:
            print("BACK_EDGE", path.removeprefix(SOURCE), target)
    old = set(baseline[3])
    new = set(current[3])
    print("NEW BACK_EDGE CANDIDATES", len(new-old))
    for path, target in sorted(new-old):
        print("NEW_BACK_EDGE", path, target)
    print("REMOVED BACK_EDGE CANDIDATES", len(old-new))
    print("LIMITS: lexical counts include comments/strings and imports; no FQN, same-package, generated, reflection or call-graph resolution. Metrics are diagnostic, not quality scores.")

    runner.finish()

if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--collect", action="store_true", help="Run all checks, report every failure, and exit nonzero on any failure")
    main(collect=parser.parse_args().collect)

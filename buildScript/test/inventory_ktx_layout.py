#!/usr/bin/env python3
"""Read-only candidate inventory for the remaining legacy ktx package.

A token match is a review lead, not proof of a resolved Kotlin reference.
Include external compatibility sources, Java callers, wildcard imports,
generated facade names and path-sensitive build/test references.
"""
from collections import defaultdict
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.niefigger.hub.ktx"
SOURCE = "app/src/main/java/com/niefigger/hub/ktx/"
TRACKED = subprocess.check_output(
    ["git", "ls-files", "-z"], cwd=ROOT
).decode("utf-8").split("\0")
FILES = sorted(p for p in TRACKED if p.startswith(SOURCE) and p.endswith(".kt"))
IMPORT = re.compile(r"^\s*import\s+" + re.escape(PACKAGE) + r"\.[^\s;]+(?:\s+as\s+\w+)?")
CANDIDATES = {
    "Browsers.kt": ("launchCustomTab", "BrowsersKt"),
    "Dimens.kt": ("dp2px", "dp2pxf", "DimensKt"),
    "Layouts.kt": ("FixedLinearLayoutManager", "LayoutsKt"),
    "Dialogs.kt": ("alert", "tryToShow", "DialogsKt"),
    "Asyncs.kt": ("processCoroutineScope", "runOnDefaultDispatcher", "runOnLifecycleDispatcher", "onDefaultDispatcher", "runOnIoDispatcher", "onIoDispatcher", "runOnMainDispatcher", "onMainDispatcher", "runBlockingOnMainDispatcher", "AsyncsKt"),
    "Kryos.kt": ("byteBuffer", "readStringList", "readStringSet", "writeStringList", "marshall", "unmarshall", "KryosKt"),
    "Logs.kt": ("Logs", "LogsKt"),
    "Preferences.kt": ("PreferenceProxy", "stringToInt", "stringToIntIfExists", "stringToLong", "PreferencesKt"),
    "Utils.kt": ("blankAsNull", "forEachTry", "readableMessage", "useCancellable", "parsePort",
                 "broadcastReceiver", "listenForPackageChanges", "resolveResourceId", "parseNumericAddress",
                 "showAllowingStateLoss", "pathSafe", "urlSafe", "unUrlSafe", "shortAnimTime",
                 "crossFadeFrom", "startFilesForResult", "needReload", "needRestart", "triggerFullRestart",
                 "getColour", "getColorAttr", "isExpert", "isOss", "isPlay", "isPreview",
                 "tryResume", "tryResumeWithException", "UtilsKt"),
}
CANDIDATES = {name: names for name, names in CANDIDATES.items() if SOURCE + name in FILES}
TEXT_SUFFIXES = {".kt", ".kts", ".java", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".gradle", ".pro", ".properties", ".go", ".c", ".h", ".cpp", ".md", ".txt", ".json", ".toml", ".cfg", ".cmake", ".rules"}
tokens = {name: re.compile(r"(?<![\w$])(?:" + "|".join(map(re.escape, names)) + r")(?![\w$])")
          for name, names in CANDIDATES.items()}
imports = defaultdict(list)
references = defaultdict(list)
coroutine_symbols = defaultdict(set)
paths = defaultdict(list)
utils_scope = defaultdict(list)
utils_ambiguous = re.compile(r"\b(?:app|fileDescriptor|int|remove|scrollTo|snackbar|getValue|setValue|by)\b")
for path in sorted(p for p in TRACKED if p):
    file = ROOT / path
    if path == "buildScript/test/inventory_ktx_layout.py" or not file.is_file() or file.is_symlink():
        continue
    if file.suffix not in TEXT_SUFFIXES:
        continue
    try:
        content = file.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        print("Non-UTF-8 tracked text candidate:", path)
        continue
    utils_scope_visible = (
        "Utils.kt" in CANDIDATES and path != SOURCE + "Utils.kt"
        and file.suffix in (".kt", ".kts", ".java")
        and any(IMPORT.match(line) or line.strip() == "package " + PACKAGE
                for line in content.splitlines())
    )
    for number, line in enumerate(content.splitlines(), 1):
        match = IMPORT.match(line)
        if match:
            imports[match.group().strip()].append(f"{path}:{number}")
        if utils_scope_visible and not line.lstrip().startswith(("import ", "package ", "//", "*")):
            names = sorted(set(utils_ambiguous.findall(line)))
            if names:
                utils_scope[path].append(f"{number} ({', '.join(names)})")
        if path.endswith((".kt", ".java", ".kts")) and "Asyncs.kt" in CANDIDATES and path not in (SOURCE + "Asyncs.kt", "app/src/main/java/com/niefigger/hub/util/coroutines/Asyncs.kt"):
            for symbol in CANDIDATES["Asyncs.kt"]:
                if re.search(r"(?<![\w$])" + re.escape(symbol) + r"(?![\w$])", line):
                    coroutine_symbols[path].add(symbol)
            if "com.niefigger.hub.ktx.block" in line or "AsyncsKt.block" in line:
                coroutine_symbols[path].add("block")
        for name, pattern in tokens.items():
            if path != SOURCE + name and pattern.search(line):
                references[name].append(f"{path}:{number}")
        for source in FILES:
            name = Path(source).name
            if path != source and ("ktx/" + name in line or "ktx." + name[:-3] + "Kt" in line):
                paths[name].append(f"{path}:{number}")
print("Remaining ktx source files:", len(FILES))
for path in FILES:
    print(" ", path)
print("\nExplicit and wildcard imports (including aliases):")
for name, locations in sorted(imports.items()):
    print(name, len(locations))
    for location in locations:
        print(" ", location)
print("\nCandidate symbol references (review leads, not resolved references):")
for name in CANDIDATES:
    print(name, len(references[name]))
    for location in references[name]:
        print(" ", location)
print("\nCoroutine candidate symbols by caller (review before import migration):")
for path, symbols in sorted(coroutine_symbols.items()):
    print(path + ": " + ", ".join(sorted(symbols)))
if "Utils.kt" in CANDIDATES:
    print("\nUtils member/delegate candidates in legacy scope (review receiver and delegate types):")
    for path, locations in sorted(utils_scope.items()):
        print(path + ": " + ", ".join(locations))
print("\nPath and JVM facade references:")
for path in FILES:
    name = Path(path).name
    print(name, len(paths[name]))
    for location in paths[name]:
        print(" ", location)

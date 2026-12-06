#!/usr/bin/env python3
"""Rename internal Android style resource identifiers, not theme behavior."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "97b04e2b122572fdddeed97bb97adb3e408c2903"
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_themes_once.py"
WORKFLOW = ".github/workflows/theme-rebrand-once.yml"
PAIRS = (
    ("Theme.SagerNet", "Theme.NieFiggerHub"),
    ("Theme_SagerNet", "Theme_NieFiggerHub"),
    ("ThemeOverlay.MaterialComponents.MaterialAlertDialog.SagerNet",
     "ThemeOverlay.MaterialComponents.MaterialAlertDialog.NieFiggerHub"),
    ("ThemeOverlay_MaterialComponents_MaterialAlertDialog_SagerNet",
     "ThemeOverlay_MaterialComponents_MaterialAlertDialog_NieFiggerHub"),
    ("Widget.MaterialComponents.Chip.Choice.SagerNet",
     "Widget.MaterialComponents.Chip.Choice.NieFiggerHub"),
    ("Widget_MaterialComponents_Chip_Choice_SagerNet",
     "Widget_MaterialComponents_Chip_Choice_NieFiggerHub"),
)

def rename(content):
    for old, new in PAIRS:
        content = content.replace(old, new)
    return content

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    changed = 0
    for path in git("ls-files", "-z").split("\0"):
        if not path or path in (GUARD, SELF, WORKFLOW):
            continue
        file = ROOT / path
        if not file.is_file() or not path.startswith(("app/src/", "buildScript/", "buildSrc/", ".github/workflows/")):
            continue
        if file.suffix not in (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle"):
            continue
        before = file.read_text(encoding="utf-8")
        after = rename(before)
        if before == after:
            continue
        print(f"RENAME {path}: {sum(before.count(old) for old, _ in PAIRS)} references")
        file.write_text(after, encoding="utf-8")
        changed += 1

    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "def rename_top_bar(content):\n",
        "THEME_RENAMES = " + repr(PAIRS) + "\n\n\ndef rename_themes(content):\n    for old, new in THEME_RENAMES:\n        content = content.replace(old, new)\n    return content\n\n\ndef rename_top_bar(content):\n")
    for var in ("content", "code", "previous", "expected"):
        before = f"rename_top_bar(rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application({var}))))))"
        code = anchor(code, before, f"rename_themes({before})")
    code = anchor(code, "attrs = dict(node.attrib)\n            if node.tag == tag:",
        "attrs = {key: rename_themes(value) for key, value in node.attrib.items()}\n            if node.tag == tag:")
    code = anchor(code, 'rename_top_bar(rename_legacy_bean(git("show", previous_ref + ":" + root + old))),',
        'rename_themes(rename_top_bar(rename_legacy_bean(git("show", previous_ref + ":" + root + old)))),')
    code = anchor(code, '== rename_top_bar(git("show", previous_ref + ":" + path)),',
        '== rename_themes(rename_top_bar(git("show", previous_ref + ":" + path))),')
    fence = r'''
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
            require(read(path) == after, "Theme consumer changed beyond resource rename: " + path)
            count += 1
    for path in ("app/src/main/java/com/niefigger/hub/ui/ThemedActivity.kt",
                 "app/src/main/java/com/niefigger/hub/ui/compose/HubTheme.kt",
                 "app/src/main/java/com/niefigger/hub/database/DataStore.kt",
                 "app/src/main/java/com/niefigger/hub/Constants.kt"):
        require(read(path) == rename_themes(git("show", previous_ref + ":" + path)),
                "Theme application or persisted settings changed: " + path)
    themes = ET.fromstring(read("app/src/main/res/values/themes.xml"))
    names = {style.get("name") for style in themes.findall("style")}
    require(len([name for name in names if name.startswith("Theme.NieFiggerHub")]) == 42,
            "Activity/dialog color palette count changed")
    require("ThemeOverlay.MaterialComponents.MaterialAlertDialog.NieFiggerHub" in names and
            "Widget.MaterialComponents.Chip.Choice.NieFiggerHub" in names,
            "Missing renamed Material overlay/widget")
    theme = read("app/src/main/java/com/niefigger/hub/utils/Theme.kt")
    require(len(re.findall(r"R\.style\.Theme_NieFiggerHub\b|R\.style\.Theme_NieFiggerHub_", theme)) == 42,
            "Theme resource mapping count changed")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    ".github/workflows").split("\0"):
        if not path.endswith((".xml", ".kt", ".java", ".kts", ".pro", ".yml", ".yaml", ".sh")):
            continue
        require(rename_themes(read(path)) == read(path), "Stale theme resource identifier: " + path)
    print(f"Theme resource identity: {count} source files, 42 activity/dialog palettes and 2 overlays/widgets verified")

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_build_metadata_identity()\n", "    verify_build_metadata_identity()\n    verify_theme_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.5.2: XML theme resource identity\n\nRename internal Theme.SagerNet and associated Material overlay/widget names to NieFiggerHub, including generated R.style references. Retain all 42 activity/dialog style declarations, inheritance, colors, dimensions and resource contents; keep Theme.kt numeric palette IDs, default PINK_SSR, night mode, persisted appTheme/nightTheme keys, Compose HubTheme and DynamicColors behavior. No functional change to the existing theme selection logic. Guard compares complete historical resource consumers and manifest references after the exact resource rename. Resource compilation and device appearance validation remain pending.\n")
    print(f"Theme resource rename: {changed} files")

if __name__ == "__main__":
    main()

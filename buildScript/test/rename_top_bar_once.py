#!/usr/bin/env python3
"""One-shot Compose app bar identifier rename; no layout or styling changes."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "7dde98906d4375369e3993cc9168a195c608117f"
TOKEN = re.compile(r"\bVladTopAppBar\b")
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_top_bar_once.py"
WORKFLOW = ".github/workflows/top-bar-rebrand-once.yml"

def rename(text):
    return TOKEN.sub("HubTopAppBar", text)

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    changed = occurrences = 0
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
        for i, line in enumerate(before.splitlines(), 1):
            if TOKEN.search(line):
                print(f"RENAME {path}:{i}: {line.strip()}")
        file.write_text(after, encoding="utf-8")
        changed += 1
        occurrences += len(TOKEN.findall(before))
    original = ROOT / "app/src/main/java/com/niefigger/hub/ui/compose/VladTopAppBar.kt"
    destination = original.with_name("HubTopAppBar.kt")
    assert original.is_file() and not destination.exists()
    original.rename(destination)
    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "def rename_legacy_bean(content):\n",
        'def rename_top_bar(content):\n    return re.sub(r"\\bVladTopAppBar\\b", "HubTopAppBar", content)\n\n\ndef rename_legacy_bean(content):\n')
    for var in ("content", "code", "previous", "expected"):
        before = f"rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application({var})))))"
        code = anchor(code, before, f"rename_top_bar({before})")
    code = anchor(code, 'rename_legacy_bean(git("show", previous_ref + ":" + root + old)),\n                "Legacy plugin compatibility changed:',
        'rename_top_bar(rename_legacy_bean(git("show", previous_ref + ":" + root + old))),\n                "Legacy plugin compatibility changed:')
    fence = r'''
def verify_top_bar_identity():
    previous_ref = "7dde98906d4375369e3993cc9168a195c608117f"
    root = "app/src/main/java/com/niefigger/hub/"
    old = root + "ui/compose/VladTopAppBar.kt"
    require(not (ROOT / old).exists(), "Old Compose top bar file remains")
    # Verify every historical caller as well as the component definition.
    output = git("grep", "-l", "-w", "VladTopAppBar", previous_ref, "--", "app/src")
    for entry in output.splitlines():
        path = entry.split(":", 1)[1]
        require(read(rename_top_bar(path)) == rename_top_bar(git("show", previous_ref + ":" + path)),
                "Compose top bar or caller changed beyond rename: " + path)
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bVladTopAppBar\b", read(source)),
                "Unmigrated Compose top bar identifier: " + source)
    print("HubTopAppBar: exact original implementation and all historical callers verified")

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_legacy_plugin_identity()\n", "    verify_legacy_plugin_identity()\n    verify_top_bar_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.4.6: Compose top bar\n\nRename VladTopAppBar to HubTopAppBar and update all callers. No visual, layout, navigation, menu or theme logic is changed. The guard compares the original component and every previous caller after exact identifier substitution. Remaining branding and resource names are inventoried for phase 11.5. Android compile and UI checks remain pending.\n")
    print(f"Compose top bar rename: {changed} files, {occurrences} identifier occurrences; component moved")

if __name__ == "__main__":
    main()

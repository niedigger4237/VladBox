#!/usr/bin/env python3
"""One-shot move of protocol models and format helpers, not Android Activities."""
import pathlib
import re
import subprocess
from protocol_layout_rebrand import MOVES, PROTOCOLS, ACTIVITIES, relocate_protocol_formats

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "8e73665c64bc11b2666ae66c41ca70cebacb0311"
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/relocate_protocol_formats_once.py"
HELPER = "buildScript/test/protocol_layout_rebrand.py"
WORKFLOW = ".github/workflows/protocol-layout-once.yml"
SOURCE = "app/src/main/java/com/niefigger/hub/"

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    changes = []
    for path in git("ls-files", "-z").split("\0"):
        if not path or path in (GUARD, SELF, HELPER, WORKFLOW):
            continue
        file = ROOT / path
        if not file.is_file() or not path.startswith(("app/src/", "buildScript/", "buildSrc/", ".github/workflows/")):
            continue
        if file.suffix not in (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle"):
            continue
        before = file.read_text(encoding="utf-8")
        after = relocate_protocol_formats(before)
        if before != after:
            print("RELOCATE", path)
            file.write_text(after, encoding="utf-8")
            changes.append(path)
    for old, new in MOVES.items():
        source, target = ROOT / (SOURCE + old), ROOT / (SOURCE + new)
        assert source.is_file() and not target.exists()
        target.parent.mkdir(parents=True, exist_ok=True)
        source.rename(target)

    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "from rename_application import rename_application\n",
        "from rename_application import rename_application\nfrom protocol_layout_rebrand import MOVES, PROTOCOLS, ACTIVITIES, relocate_protocol_formats\n")
    code = anchor(code, 'return content.replace("com.niefigger.hub.proxy.neko.*",',
        'content = content.replace("com.niefigger.hub.proxy.neko.*",')
    code = anchor(code, '        "proxy/neko/", "proxy/legacy/")',
        '        "proxy/neko/", "proxy/legacy/")\n    return relocate_protocol_formats(content)')
    # Other phase-specific checks compare complete files against newer baselines.
    code = anchor(code, '== rename_native_bridge(rename_themes(rename_top_bar(git("show", previous_ref + ":" + path)))),',
        '== relocate_protocol_formats(rename_native_bridge(rename_themes(rename_top_bar(git("show", previous_ref + ":" + path))))),')
    code = anchor(code, 'require(read(path) == rename_native_bridge(after),',
        'require(read(path) == relocate_protocol_formats(rename_native_bridge(after)),')
    code = anchor(code, 'require(read(path) == rename_themes(git("show", previous_ref + ":" + path)),',
        'require(read(path) == relocate_protocol_formats(rename_themes(git("show", previous_ref + ":" + path))),')
    code = anchor(code, 'require(read(rename_native_bridge(path)) == after,',
        'require(read(rename_native_bridge(path)) == relocate_protocol_formats(after),')
    code = anchor(code, '== rename_native_bridge(rename_binder(git("show", previous_ref + ":" + java + name))),',
        '== relocate_protocol_formats(rename_native_bridge(rename_binder(git("show", previous_ref + ":" + java + name)))),')
    fence = r'''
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
            require(read(destination) == after, "Protocol model/format consumer changed beyond relocation: " + path)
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
    require(read(manifest) == git("show", previous + ":" + manifest), "Activity manifest changed")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro", ".yml", ".yaml", ".sh")):
            continue
        content = read(path)
        require(relocate_protocol_formats(content) == content, "Stale protocol format reference: " + path)
    print(f"Protocol format layout: five source moves, {count} files verified; three Activity identities unchanged")

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_legacy_package_identity()\n", "    verify_legacy_package_identity()\n    verify_protocol_format_layout()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.6.2: protocol model and format layout\n\nMove AnyTLSBean/AnyTLSFmt, ShadowTLSBean/ShadowTLSFmt and ConfigBean from proxy subpackages to the corresponding fmt subpackages. Retain AnyTLSSettingsActivity, ShadowTLSSettingsActivity and ConfigSettingActivity with their existing fully qualified Android component names and explicit bean imports. Update production and test callers together. Leave the separate proxy.legacy decoder and preference binding layer intact. Verify exact source changes, manifest identity, serialization, Room schema hashes and all previous contracts. No protocol implementation, database column, type ID or serialized format changes. Android compilation remains pending.\n")
    print(f"Protocol layout relocation: {len(changes)} edited files, {len(MOVES)} moves")

if __name__ == "__main__":
    main()

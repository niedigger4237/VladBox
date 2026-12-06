#!/usr/bin/env python3
"""One-time rename of the non-runnable historical plugin decoder."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "8c5f9bd5e74772f1b2f1328643e03a25a058a026"
TOKEN = re.compile(r"\bNekoBean\b")
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_legacy_bean_once.py"
WORKFLOW = ".github/workflows/legacy-bean-rebrand-once.yml"

def rename(text):
    return TOKEN.sub("LegacyPluginBean", text)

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
    original = ROOT / "app/src/main/java/com/niefigger/hub/proxy/neko/NekoBean.java"
    destination = original.with_name("LegacyPluginBean.java")
    assert original.is_file() and not destination.exists()
    original.rename(destination)

    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "def rename_binder(content):\n",
        'def rename_legacy_bean(content):\n    return re.sub(r"\\bNekoBean\\b", "LegacyPluginBean", content)\n\n\ndef rename_binder(content):\n')
    for var in ("content", "code", "previous", "expected"):
        before = f"rename_binder(rename_database(rename_connection(rename_application({var}))))"
        code = anchor(code, before, f"rename_legacy_bean({before})")
    code = anchor(code, 'destination = root + PREFIX.replace(".", "/") + "/" + relative',
        'destination = root + PREFIX.replace(".", "/") + "/" + rename_legacy_bean(relative)')
    code = anchor(code, 'require(read(root + new + name) == rename_legacy_bean(',
        'require(read(root + new + rename_legacy_bean(name)) == rename_legacy_bean(')
    fence = r'''
def verify_legacy_plugin_identity():
    previous_ref = "8c5f9bd5e74772f1b2f1328643e03a25a058a026"
    root = "app/src/main/java/com/niefigger/hub/"
    for old in ("proxy/neko/NekoBean.java", "database/ProxyEntity.kt", "fmt/KryoConverters.java",
                "fmt/ConfigBuilder.kt", "ui/ConfigurationFragment.kt", "database/BackupProfileGraph.kt"):
        require(read(root + rename_legacy_bean(old)) ==
                rename_legacy_bean(git("show", previous_ref + ":" + root + old)),
                "Legacy plugin compatibility changed: " + old)
    require(not (ROOT / (root + "proxy/neko/NekoBean.java")).exists(), "Old decoder class remains")
    entity = read(root + "database/ProxyEntity.kt")
    require("const val TYPE_NEKO = 999" in entity and "var nekoBean: LegacyPluginBean? = null" in entity,
            "Legacy plugin numeric type or Room column changed")
    bean = read(root + "proxy/neko/LegacyPluginBean.java")
    require('"moe.matsuri.plugin.donotexist"' in bean and 'return "invalid";' in bean,
            "Legacy plugin sentinel or unsupported classification changed")
    config = read(root + "fmt/ConfigBuilder.kt")
    require("require(proxy.type != ProxyEntity.TYPE_NEKO)" in config and
            "profileList.none { it.type == ProxyEntity.TYPE_NEKO }" in config and
            "hops.any { hop -> hop.type == ProxyEntity.TYPE_NEKO }" in config,
            "Non-runnable legacy plugin rejection changed")
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bNekoBean\b", read(source)),
                "Unmigrated legacy plugin class: " + source)
    print("LegacyPluginBean: original decoder, type 999, Room column and runtime rejection verified")

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_binder_identity()\n", "    verify_binder_identity()\n    verify_legacy_plugin_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.4.5: historical plugin decoder\n\nNekoBean is a non-runnable legacy plugin profile decoder, not a supported transport. Rename the Java class to LegacyPluginBean, preserving TYPE_NEKO=999, the persisted Room column nekoBean, nekoDeserialize, serialized version/field order, plugin sentinel moe.matsuri.plugin.donotexist, old UI diagnostics and rejection of the type in runtime config and chains. Retain the old package segment for later package-structure review. The guard compares decoder, entity, converter, runtime rejection and presentation against the exact preceding source. All schema JSON blobs must remain identical. Historical backup/device runtime tests remain pending.\n")
    print(f"Legacy decoder rename: {changed} files, {occurrences} identifier occurrences; class moved")
if __name__ == "__main__":
    main()

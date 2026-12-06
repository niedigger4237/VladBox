#!/usr/bin/env python3
"""One-shot rename of app-owned gomobile bridge symbols (not upstream NF Core)."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "f90c534cdbacf770c544f5fd133099da5e3aec3a"
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_native_bridge_once.py"
WORKFLOW = ".github/workflows/native-bridge-rebrand-once.yml"
PAIRS = {
    "NB4AInterface": "HubPlatformInterface",
    "intfNB4A": "intfHub",
    "NekoLogPrintln": "HubLogPrintln",
    "NekoLogClear": "HubLogClear",
    "nekoLogPrintln": "hubLogPrintln",
    "nekoLogClear": "hubLogClear",
}

def rename(content):
    for old, new in PAIRS.items():
        content = re.sub(r"\b" + old + r"\b", new, content)
    return content.replace("nb4a.go", "hub.go").replace("// nb4a interface", "// Hub platform interface")

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    changed = []
    for path in git("ls-files", "-z").split("\0"):
        if not path or path in (GUARD, SELF, WORKFLOW):
            continue
        file = ROOT / path
        if not file.is_file() or not path.startswith(("app/src/", "libcore/", "buildScript/", "buildSrc/", ".github/workflows/")):
            continue
        if file.suffix not in (".go", ".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle"):
            continue
        before = file.read_text(encoding="utf-8")
        after = rename(before)
        if before == after:
            continue
        for i, line in enumerate(before.splitlines(), 1):
            if line != rename(line):
                print(f"RENAME {path}:{i}: {line.strip()}")
        file.write_text(after, encoding="utf-8")
        changed.append(path)
    original, destination = ROOT / "libcore/nb4a.go", ROOT / "libcore/hub.go"
    assert original.is_file() and not destination.exists()
    original.rename(destination)

    contract = ROOT / "buildScript/test/NfCoreApiContract.java"
    code = contract.read_text()
    code = anchor(code, "import libcore.BoxPlatformInterface;\n",
                  "import libcore.BoxPlatformInterface;\nimport libcore.HubPlatformInterface;\n")
    code = anchor(code, "final class NfCoreApiContract {\n", """final class NfCoreApiContract {
    static void applicationBridge(HubPlatformInterface hub, BoxPlatformInterface platform,
                                  LocalDNSTransport dns) throws Exception {
        Libcore.initCore("com.niefigger.hub:bg", "/cache/", "/internal/", "/external/",
                         50, true, hub, platform, dns);
        hub.useOfficialAssets();
        Libcore.hubLogPrintln("ABI contract");
        Libcore.hubLogClear();
    }

""")
    contract.write_text(code)
    # Keep static audit auto-triggered for subsequent native bridge changes.
    static = ROOT / ".github/workflows/namespace-rebrand.yml"
    static.write_text(anchor(static.read_text(), "      - 'app/src/**'\n",
        "      - 'app/src/**'\n      - 'libcore/**'\n      - 'buildScript/test/NfCoreApiContract.java'\n"))

    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "def rename_themes(content):\n",
        "NATIVE_RENAMES = " + repr(PAIRS) + "\n\n\ndef rename_native_bridge(content):\n    for old, new in NATIVE_RENAMES.items():\n        content = re.sub(r\"\\b\" + old + r\"\\b\", new, content)\n    return content.replace(\"nb4a.go\", \"hub.go\").replace(\"// nb4a interface\", \"// Hub platform interface\")\n\n\ndef rename_themes(content):\n")
    for var in ("content", "code", "previous", "expected"):
        before = f"rename_themes(rename_top_bar(rename_legacy_bean(rename_binder(rename_database(rename_connection(rename_application({var})))))))"
        code = anchor(code, before, f"rename_native_bridge({before})")
    # Preserve existing exact historical checks where any caller also used the bridge.
    code = code.replace('rename_themes(rename_top_bar(git("show", previous_ref + ":" + path)))',
                        'rename_native_bridge(rename_themes(rename_top_bar(git("show", previous_ref + ":" + path))))')
    code = code.replace('rename_themes(rename_top_bar(rename_legacy_bean(git("show", previous_ref + ":" + root + old))))',
                        'rename_native_bridge(rename_themes(rename_top_bar(rename_legacy_bean(git("show", previous_ref + ":" + root + old)))))')
    code = anchor(code, 'after = rename_themes(before)\n        if before != after:',
                  'after = rename_themes(before)\n        if before != after:')
    code = anchor(code, 'require(read(path) == after, "Theme consumer changed beyond resource rename:',
                  'require(read(path) == rename_native_bridge(after), "Theme consumer changed beyond resource rename:')
    code = code.replace('rename_binder(git("show", previous_ref + ":" + java + name))',
                        'rename_native_bridge(rename_binder(git("show", previous_ref + ":" + java + name)))')

    fence = r'''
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
            require(read(rename_native_bridge(path)) == after,
                    "Native bridge implementation/caller changed beyond reviewed names: " + path)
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

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_string_branding()\n", "    verify_string_branding()\n    verify_native_bridge_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.5.4: native host bridge identity\n\nRename the app-owned Go source nb4a.go to hub.go, NB4AInterface to HubPlatformInterface, intfNB4A to intfHub and the two NekoLog methods to HubLog methods, updating Kotlin/Java callers. Preserve Go package libcore, InitCore arguments and logic, upstream neko_common/neko_log/nekoutils imports, upstream RunMode constant, native build tool names, source pin and dependency graph. The Java ABI changes deliberately; a new AAR must be generated with the app. The existing libcore/** native cache key invalidates the old artifact. Extend the actual generated Java contract with InitCore and the logging methods, and keep automatic static checks for Go changes. The one-shot static audit checks exact source substitutions, not generated AAR compilation. Do not reuse an older AAR with this branch.\n")
    print(f"Native bridge rename: {len(changed)} source/reference files; Go source moved; generated Java contract extended")

if __name__ == "__main__":
    main()

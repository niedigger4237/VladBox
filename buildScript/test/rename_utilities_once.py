#!/usr/bin/env python3
"""One-time rename of compatibility utilities and the app's log reader."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "2360dcb092ea3eb7ca6f4ba40dbf801982ceda70"
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_utilities_once.py"
WORKFLOW = ".github/workflows/utilities-rebrand-once.yml"

def rename(content):
    content = re.sub(r"\bNGUtil\b", "V2RayNgCompat", content)
    content = re.sub(r"\bgetNekoLog\b", "getHubLog", content)
    return content.replace("// Copy form v2rayNG to parse their stupid format",
                           "// Compatibility helpers adapted from v2rayNG; preserve its input formats.")

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def anchor(content, old, new):
    assert old in content, old
    return content.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    count = 0
    for path in git("ls-files", "-z").split("\0"):
        if not path or path in (GUARD, SELF, WORKFLOW) or not path.startswith(
                ("app/src/", "buildScript/", "buildSrc/", ".github/workflows/")):
            continue
        file = ROOT / path
        if not file.is_file() or file.suffix not in (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle"):
            continue
        before = file.read_text(encoding="utf-8")
        after = rename(before)
        if before != after:
            print("RENAME", path)
            file.write_text(after, encoding="utf-8")
            count += 1
    old = ROOT / "app/src/main/java/com/niefigger/hub/utils/NGUtil.kt"
    new = old.with_name("V2RayNgCompat.kt")
    assert old.is_file() and not new.exists()
    old.rename(new)

    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "def rename_legacy_bean(content):\n",
        '''def rename_utilities(content):
    content = re.sub(r"\\bNGUtil\\b", "V2RayNgCompat", content)
    content = re.sub(r"\\bgetNekoLog\\b", "getHubLog", content)
    return content.replace("// Copy form v2rayNG to parse their stupid format",
                           "// Compatibility helpers adapted from v2rayNG; preserve its input formats.")


def rename_legacy_bean(content):
''')
    code = anchor(code, "    return relocate_protocol_formats(content)\n",
        "    return rename_utilities(relocate_protocol_formats(content))\n")
    for old, new in (
        ('== relocate_protocol_formats(rename_native_bridge(rename_binder(git("show", previous_ref + ":" + java + name)))),',
         '== rename_utilities(relocate_protocol_formats(rename_native_bridge(rename_binder(git("show", previous_ref + ":" + java + name))))),'),
        ('== relocate_protocol_formats(rename_native_bridge(rename_themes(rename_top_bar(git("show", previous_ref + ":" + path))))),',
         '== rename_utilities(relocate_protocol_formats(rename_native_bridge(rename_themes(rename_top_bar(git("show", previous_ref + ":" + path)))))),'),
        ('== relocate_protocol_formats(rename_native_bridge(after)),',
         '== rename_utilities(relocate_protocol_formats(rename_native_bridge(after))),'),
        ('== relocate_protocol_formats(rename_themes(git("show", previous_ref + ":" + path))),',
         '== rename_utilities(relocate_protocol_formats(rename_themes(git("show", previous_ref + ":" + path)))),'),
        ('require(read(rename_native_bridge(path)) == relocate_protocol_formats(after),',
         'require(read(rename_native_bridge(path)) == rename_utilities(relocate_protocol_formats(after)),'),
        ('require(read(destination) == after, "Protocol model/format consumer changed beyond relocation:',
         'require(read(destination) == rename_utilities(after), "Protocol model/format consumer changed beyond relocation:'),
        ('require(read(path) == expected, "Traffic loop behavior changed:',
         'require(read(path) == rename_utilities(expected), "Traffic loop behavior changed:'),
    ):
        code = anchor(code, old, new)

    fence = r'''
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
            require(read(destination) == after, "Utility implementation or caller changed beyond rename: " + path)
            count += 1
    require(not (ROOT / (root + "utils/NGUtil.kt")).exists(), "Old utility file remains")
    require("// Compatibility helpers adapted from v2rayNG" in read(root + "utils/V2RayNgCompat.kt"),
            "Compatibility helper provenance missing")
    for path in ("ktx/LogRedactor.kt", "utils/CrashHandler.kt", "utils/CrashRebirthPolicy.kt",
                 "ktx/Kryos.kt", "ktx/ParcelableCompat.kt"):
        require(read(root + path) == rename_utilities(git("show", previous + ":" + root + path)),
                "Diagnostics or serialization policy changed: " + path)
    require('"niefigger.log"' in read(root + "utils/SendLog.kt"), "Log file path changed")
    for path in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                    "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if path.endswith((".kt", ".java", ".xml", ".kts", ".aidl", ".pro", ".yml", ".yaml", ".sh")):
            require(rename_utilities(read(path)) == read(path), "Stale utility identifier: " + path)
    print(f"Utility identities: {count} files checked; compatibility behavior, attribution, log path and redaction preserved")

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_traffic_layout()\n", "    verify_traffic_layout()\n    verify_utility_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.6.4: utilities and extensions\n\nRetain the existing utils and ktx package boundaries rather than moving widely used extensions merely for symmetry. Rename NGUtil to V2RayNgCompat and update its callers; preserve the v2rayNG provenance comment in neutral wording and all existing decoding, IP checks, clipboard and URL behavior. Rename SendLog.getNekoLog to getHubLog without changing niefigger.log, its bounded export or redaction. Do not unify superficially similar Base64/IP helpers without separate behavioral tests. Verify exact source substitutions, redaction/crash and serialization source compatibility. Android compile remains pending.\n")
    print(f"Utility rename: {count} source/reference files; one file moved")

if __name__ == "__main__":
    main()

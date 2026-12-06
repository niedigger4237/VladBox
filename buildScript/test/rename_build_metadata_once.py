#!/usr/bin/env python3
"""One-time metadata filename and Gradle root project rename."""
import pathlib
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "65a40130b1769df2dfa40629d0f4b7b0e953763f"
OLD = "nb4a.properties"
NEW = "hub.properties"
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_build_metadata_once.py"
WORKFLOW = ".github/workflows/metadata-rebrand-once.yml"

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    changed = 0
    for path in git("ls-files", "-z").split("\0"):
        if not path or path in (GUARD, SELF, WORKFLOW) or path.startswith("docs/"):
            continue
        file = ROOT / path
        if not file.is_file() or file.suffix not in (".kt", ".kts", ".gradle", ".java", ".xml", ".yml", ".yaml", ".sh", ".py", ".md", ".txt", ".properties", ".go", ".pro"):
            continue
        before = file.read_text(encoding="utf-8")
        after = before.replace(OLD, NEW)
        if before != after:
            for line_no, line in enumerate(before.splitlines(), 1):
                if OLD in line:
                    print(f"RENAME {path}:{line_no}: {line.strip()}")
            file.write_text(after, encoding="utf-8")
            changed += 1
    source, destination = ROOT / OLD, ROOT / NEW
    assert source.is_file() and not destination.exists()
    original = source.read_bytes()
    source.rename(destination)
    assert destination.read_bytes() == original
    gradle = ROOT / "settings.gradle.kts"
    content = gradle.read_text()
    assert content.count('rootProject.name = "NB4A"') == 1
    gradle.write_text(content.replace('rootProject.name = "NB4A"', 'rootProject.name = "NieFiggerHub"'))

    guard = ROOT / GUARD
    code = guard.read_text()
    assert 'read("nb4a.properties")' in code
    code = code.replace('read("nb4a.properties")', 'read("hub.properties")')
    fence = r'''
def verify_build_metadata_identity():
    previous = "65a40130b1769df2dfa40629d0f4b7b0e953763f"
    require(not (ROOT / "nb4a.properties").exists(), "Old build metadata file remains")
    require(read("hub.properties") == git("show", previous + ":nb4a.properties"),
            "Build metadata values changed during filename rename")
    require(read("settings.gradle.kts") == git("show", previous + ":settings.gradle.kts").replace(
            'rootProject.name = "NB4A"', 'rootProject.name = "NieFiggerHub"'),
            "Gradle project settings changed beyond name")
    for path in ("buildSrc/src/main/kotlin/Helpers.kt", "app/build.gradle.kts"):
        require(read(path) == git("show", previous + ":" + path).replace("nb4a.properties", "hub.properties"),
                "Build/version/signing configuration changed: " + path)
    for path in git("ls-files", "-z", "app", "buildSrc", ".github/workflows", "buildScript").split("\0"):
        if not path.endswith((".kt", ".kts", ".gradle", ".yml", ".yaml", ".sh", ".py", ".xml", ".properties")):
            continue
        if path == "buildScript/test/verify_namespace_contract.py":
            continue
        require("nb4a.properties" not in read(path), "Stale metadata filename: " + path)
    print("Build metadata: identical values, signing setup and version policy; renamed project and file verified")

'''
    assert 'if __name__ == "__main__":' in code and "    verify_top_bar_identity()\n" in code
    code = code.replace('if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = code.replace("    verify_top_bar_identity()\n", "    verify_top_bar_identity()\n    verify_build_metadata_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.5.1: build metadata identity\n\nRename nb4a.properties to hub.properties without modifying its bytes; update tracked consumers and set the Gradle root project name to NieFiggerHub. Application ID, versions and signing setup remain exactly the same. Historical documentation is not rewritten. The guard verifies original metadata and exact Gradle/Helpers content with the reviewed filename/project substitutions. Native host ABI, libcore and theme/resource names are reviewed separately. Compilation is still pending.\n")
    print(f"Metadata rename: {changed} reference files; metadata bytes preserved; Gradle project name updated")

if __name__ == "__main__":
    main()

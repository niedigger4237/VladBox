#!/usr/bin/env python3
"""Approved identifier-only Application rename, isolated namespace branch."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
OLD = "SagerNet"
NEW = "NieFiggerHub"
TOKEN = re.compile(r"\bSagerNet\b")
# Preserve quoted literals (provider names, persisted keys, logs, etc.).
# Kotlin interpolations and the explicit Application FQCN are code references.
QUOTED = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'')

def rename_application(text):
    parts = []
    start = 0
    for match in QUOTED.finditer(text):
        parts.append(TOKEN.sub(NEW, text[start:match.start()]))
        literal = match.group()
        literal = literal.replace('"com.niefigger.hub.SagerNet"', '"com.niefigger.hub.NieFiggerHub"')
        literal = re.sub(r"\$(\{)?SagerNet\b", lambda m: "$" + (m.group(1) or "") + NEW, literal)
        # A reference within a complex interpolation is reviewed in the inventory.
        parts.append(literal)
        start = match.end()
    parts.append(TOKEN.sub(NEW, text[start:]))
    # The first-pass report exposed 13 member accesses hidden by quotes
    # in comments. These exact member references are code, not public labels.
    return re.sub(r"\bSagerNet(?=\.(?:application|connectivity|underlyingNetwork)\b)", NEW, "".join(parts))

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    paths = git("ls-files", "-z").split("\0")
    changed = 0
    for path in paths:
        file = ROOT / path
        if not path or not file.is_file():
            continue
        if path.startswith(("app/src/", "buildScript/experiments/", "buildScript/test/transport-jvm/", "buildSrc/")) and file.suffix in (".kt", ".java", ".kts"):
            before = file.read_text(encoding="utf-8")
            after = rename_application(before)
        elif path == "app/src/main/AndroidManifest.xml":
            before = file.read_text(encoding="utf-8")
            after = before.replace('android:name="com.niefigger.hub.SagerNet"', 'android:name="com.niefigger.hub.NieFiggerHub"')
        elif path.startswith((".github/workflows/", "buildScript/")) and file.suffix in (".yml", ".yaml", ".sh", ".py") and path not in ("buildScript/test/rename_application.py", "buildScript/test/verify_namespace_contract.py"):
            before = file.read_text(encoding="utf-8")
            after = before.replace("/SagerNet.kt", "/NieFiggerHub.kt").replace("/SagerNet.java", "/NieFiggerHub.java")
        else:
            continue
        if before != after:
            file.write_text(after, encoding="utf-8")
            changed += 1
        if file.suffix in (".kt", ".java", ".kts"):
            for line_no, line in enumerate(after.splitlines(), 1):
                if TOKEN.search(line):
                    print(f"RETAINED {path}:{line_no}: {line.strip()[:250]}")
    original = ROOT / "app/src/main/java/com/niefigger/hub/SagerNet.kt"
    destination = original.with_name("NieFiggerHub.kt")
    assert not destination.exists() and original.exists()
    original.rename(destination)
    assert "class NieFiggerHub : Application()" in destination.read_text()
    print(f"Application rename: {changed} modified files; moved {original.name} -> {destination.name}")

if __name__ == "__main__":
    main()

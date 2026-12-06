#!/usr/bin/env python3
"""One-time, isolated, exact identifier rename of the private connection class."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "01e8fe2faf820c3ea9c5f52f8cd061c6670cbfcd"
TOKEN = re.compile(r"\bSagerConnection\b")
NEW = "HubConnection"
def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def replace_anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    paths = git("ls-files", "-z").split("\0")
    changed = 0
    occurrences = 0
    for path in paths:
        if not path or path in ("buildScript/test/rename_connection_once.py",
                               "buildScript/test/verify_namespace_contract.py",
                               ".github/workflows/connection-rebrand-once.yml"):
            continue
        file = ROOT / path
        if not file.is_file():
            continue
        # Restrict edits to reviewed source and build/test references.
        if not path.startswith(("app/src/", "buildScript/", "buildSrc/", ".github/workflows/")):
            continue
        if file.suffix not in (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle"):
            continue
        text = file.read_text(encoding="utf-8")
        matches = list(TOKEN.finditer(text))
        if not matches:
            continue
        for i, line in enumerate(text.splitlines(), 1):
            if TOKEN.search(line):
                print(f"RENAME {path}:{i}: {line.strip()}")
        file.write_text(TOKEN.sub(NEW, text), encoding="utf-8")
        changed += 1
        occurrences += len(matches)
    original = ROOT / "app/src/main/java/com/niefigger/hub/bg/SagerConnection.kt"
    destination = original.with_name("HubConnection.kt")
    assert original.is_file() and not destination.exists()
    original.rename(destination)
    assert "class HubConnection(" in destination.read_text()

    guard = ROOT / "buildScript/test/verify_namespace_contract.py"
    code = guard.read_text()
    code = replace_anchor(code, "from rename_application import rename_application\n",
        'from rename_application import rename_application\n\n\ndef rename_connection(content):\n    return re.sub(r"\\bSagerConnection\\b", "HubConnection", content)\n')
    code = code.replace("bg/SagerConnection.kt", "bg/HubConnection.kt")
    for old, new in (
        ("return rename_application(content)", "return rename_connection(rename_application(content))"),
        ("return rename_application(code)", "return rename_connection(rename_application(code))"),
        ("actual == rename_application(previous)", "actual == rename_connection(rename_application(previous))"),
        ("== rename_application(expected)", "== rename_connection(rename_application(expected))"),
    ):
        code = replace_anchor(code, old, new)
    fence = '''
def verify_connection_identity():
    path = "app/src/main/java/com/niefigger/hub/bg/"
    require(not (ROOT / (path + "SagerConnection.kt")).exists(), "Old connection source remains")
    previous = git("show", "01e8fe2faf820c3ea9c5f52f8cd061c6670cbfcd:" + path + "SagerConnection.kt")
    require(read(path + "HubConnection.kt") == rename_connection(previous),
            "Connection class behavior changed beyond identifier rename")
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\\\\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\\\\bSagerConnection\\\\b", read(source)),
                "Unmigrated connection identifier: " + source)
    print("HubConnection: exact original implementation and zero old runtime identifiers verified")

'''
    # The generated source needs single escapes for its Python regex and NUL delimiter.
    fence = fence.replace(r"\\b", r"\b").replace(r"\\0", r"\0")
    code = replace_anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = replace_anchor(code, "    verify_application_identity()\n", "    verify_application_identity()\n    verify_connection_identity()\n")
    guard.write_text(code)
    docs = ROOT / "docs/namespace-rebrand.md"
    with docs.open("a") as out:
        out.write("\n## Phase 11.4.2: connection identity\n\nRename the private SagerConnection class and all tracked source/build references to HubConnection. Preserve all connection IDs, stable Android service component identities, Binder interfaces, callbacks, session fences and reconnect/death handling. The guard compares the class to its exact previous implementation after identifier substitution and scans runtime sources for old tokens. No Android build is implied by static verification.\n")
    print(f"Connection rename: {changed} files, {occurrences} identifier occurrences; class file moved")

if __name__ == "__main__":
    main()

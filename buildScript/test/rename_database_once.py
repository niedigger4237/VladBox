#!/usr/bin/env python3
"""One-time Room class rename. Never modify schema JSON contents."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "a512b37366eef7d324125a1c63d7deef7024058e"
TOKEN = re.compile(r"\bSagerDatabase(?=\b|_)")
NEW = "HubDatabase"
GUARD = "buildScript/test/verify_namespace_contract.py"
SCHEMA_GUARD = "buildScript/test/verify_room_schema_baseline.py"
SELF = "buildScript/test/rename_database_once.py"
WORKFLOW = ".github/workflows/database-rebrand-once.yml"

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def replace_anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    paths = git("ls-files", "-z").split("\0")
    changed = occurrences = 0
    for path in paths:
        if not path or path in (GUARD, SCHEMA_GUARD, SELF, WORKFLOW):
            continue
        file = ROOT / path
        if not file.is_file() or not path.startswith(("app/src/", "buildScript/", "buildSrc/", ".github/workflows/")):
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
    source = ROOT / "app/src/main/java/com/niefigger/hub/database/SagerDatabase.kt"
    target = source.with_name("HubDatabase.kt")
    assert source.is_file() and not target.exists()
    source.rename(target)
    assert "abstract class HubDatabase : RoomDatabase()" in target.read_text()

    schema = ROOT / "app/schemas/com.niefigger.hub.database.SagerDatabase"
    destination = schema.with_name("com.niefigger.hub.database.HubDatabase")
    assert schema.is_dir() and not destination.exists()
    original_bytes = {x.name: x.read_bytes() for x in schema.iterdir() if x.is_file()}
    assert set(original_bytes) == {f"{n}.json" for n in range(1, 7)}
    schema.rename(destination)
    assert {x.name: x.read_bytes() for x in destination.iterdir() if x.is_file()} == original_bytes

    schema_guard = ROOT / SCHEMA_GUARD
    schema_guard.write_text(replace_anchor(schema_guard.read_text(),
        '"io.nekohasekai.sagernet.database.SagerDatabase": "com.niefigger.hub.database.SagerDatabase"',
        '"io.nekohasekai.sagernet.database.SagerDatabase": "com.niefigger.hub.database.HubDatabase"'))

    guard = ROOT / GUARD
    code = guard.read_text()
    code = replace_anchor(code, 'def rename_connection(content):\n',
        'def rename_database(content):\n    return re.sub(r"\\bSagerDatabase(?=\\b|_)", "HubDatabase", content)\n\n\ndef rename_connection(content):\n')
    # Only change destination lookup, not historical source path.
    code = replace_anchor(code, '        actual = read(new + name)\n        require(actual == expected, "Persistent database builder contract changed:',
        '        actual = read(new + rename_database(name))\n        require(actual == expected, "Persistent database builder contract changed:')
    for old, new in (
        ("return rename_connection(rename_application(content))", "return rename_database(rename_connection(rename_application(content)))"),
        ("return rename_connection(rename_application(code))", "return rename_database(rename_connection(rename_application(code)))"),
        ("== rename_connection(rename_application(previous))", "== rename_database(rename_connection(rename_application(previous)))"),
        ("== rename_connection(rename_application(expected))", "== rename_database(rename_connection(rename_application(expected)))"),
    ):
        code = replace_anchor(code, old, new)
    fence = r'''
def verify_database_identity():
    root = "app/src/main/java/com/niefigger/hub/database/"
    previous = git("show", "a512b37366eef7d324125a1c63d7deef7024058e:" + root + "SagerDatabase.kt")
    require(read(root + "HubDatabase.kt") == rename_database(previous),
            "Room builder changed beyond class rename")
    require(not (ROOT / (root + "SagerDatabase.kt")).exists(), "Old database class remains")
    require(not (ROOT / "app/schemas/com.niefigger.hub.database.SagerDatabase").exists(),
            "Old Room schema directory remains")
    require('const val DB_PROFILE = "sager_net.db"' in read("app/src/main/java/com/niefigger/hub/Constants.kt"),
            "Profile database filename changed")
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bSagerDatabase(?=\b|_)", read(source)),
                "Unmigrated database identifier: " + source)
    print("HubDatabase: exact builder, unchanged database filename and historical schema mapping verified")

'''
    code = replace_anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = replace_anchor(code, "    verify_connection_identity()\n", "    verify_connection_identity()\n    verify_database_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.4.3: Room database class identity\n\nRename SagerDatabase to HubDatabase, including the generated migration class reference, and move the six profile schema files into the new fully qualified Room schema directory without modifying their bytes. The schema guard compares all eight historical schema blobs against their original Git IDs. The filename sager_net.db, database version 6, table names, converters, active migrations 3→4→5→6, preference keys, and non-destructive builder remain unchanged. Room/KSP and Roomigrant generated code still requires an explicit compile checkpoint. Unsupported historical database versions remain fail-closed, not destructively migrated.\n")
    print(f"Database rename: {changed} files, {occurrences} identifier occurrences, 6 schema files moved byte-identically")

if __name__ == "__main__":
    main()

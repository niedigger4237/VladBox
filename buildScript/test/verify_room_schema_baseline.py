#!/usr/bin/env python3
"""Compare Room schema paths and exact Git blob IDs across the namespace move."""
import json
import subprocess
import sys

BASELINE = "0e185a963aa0a3723fa1ab9ea8a759292f60caa0"
ROOT = "app/schemas/"
RENAMES = {
    "io.nekohasekai.sagernet.database.SagerDatabase": "com.niefigger.hub.database.HubDatabase",
    "io.nekohasekai.sagernet.database.preference.PublicDatabase": "com.niefigger.hub.database.preference.PublicDatabase",
    "moe.matsuri.nb4a.TempDatabase": "com.niefigger.hub.TempDatabase",
}


def schemas(ref, rename=False):
    raw = subprocess.check_output(["git", "ls-tree", "-r", "-z", ref, "--", ROOT])
    result = {}
    for entry in raw.split(b"\0"):
        if not entry:
            continue
        metadata, path = entry.decode("utf-8").split("\t", 1)
        mode, kind, sha = metadata.split()
        relative = path[len(ROOT):]
        directory, sep, name = relative.partition("/")
        if rename and sep:
            relative = RENAMES.get(directory, directory) + "/" + name
        if relative in result:
            raise SystemExit(f"Duplicate schema path: {relative}")
        result[relative] = (mode, kind, sha)
    if not result:
        raise SystemExit(f"No schemas found in {ref}")
    return result


def verify_model_migration(previous, current):
    import sqlite3
    if current["version"] != 8 or current["entities"][:-1] != previous["entities"]:
        raise SystemExit("Migration must preserve all v7 tables")
    db = sqlite3.connect(":memory:")
    db.execute("PRAGMA foreign_keys=ON")

    def create(entity):
        for entry in [entity, *entity.get("indices", [])]:
            db.execute(entry["createSql"].replace("${TABLE_NAME}", entity["tableName"]))

    def rows():
        return [db.execute("SELECT * FROM " + e["tableName"]).fetchall() for e in previous["entities"]]

    for entity in previous["entities"]:
        create(entity)
        values = [dict(TEXT="fixture", INTEGER=1, BLOB=b"legacy", REAL=1.0)[f["affinity"]]
                  for f in entity["fields"]]
        db.execute("INSERT INTO " + entity["tableName"] + " VALUES (" + ",".join("?" * len(values)) + ")", values)
    before = rows()
    create(current["entities"][-1])
    if rows() != before:
        raise SystemExit("Data changed during v8 migration")
    with db:
        db.execute("INSERT INTO user_auto_select VALUES (1,'owner',1,1,X'01',50,80)")
    try:
        with db:
            db.execute("UPDATE user_auto_select SET revision=2")
            db.execute("INSERT INTO user_auto_select VALUES (2,'owner',1,1,X'02',0,0)")
    except sqlite3.IntegrityError:
        pass
    else:
        raise SystemExit("Duplicate logical identity accepted")
    db.execute("DELETE FROM proxy_groups WHERE id=1")
    if db.execute("SELECT * FROM user_auto_select").fetchall() != [(1, "owner", None, 1, b"\x01", 50, 80)]:
        raise SystemExit("Rollback or source detachment failed")
    db.close()


def verify_selection_inputs(db, schema):
    """Exercise the actual Room projections with traffic, probes and mixed refreshes."""
    import re
    from pathlib import Path
    dao = Path("app/src/main/java/com/niefigger/hub/database/UserAutoSelectRow.kt").read_text()
    queries = re.findall(r'@Query\("""([^"]+)"""\)\s+fun (?:ownerInputs|sourceInputs)\(', dao)
    if len(queries) != 2:
        raise SystemExit("Review selection input projections")
    def read():
        return [db.execute(q, {"id": 42}).fetchall() for q in queries]
    group = next(e for e in schema["entities"] if e["tableName"] == "proxy_groups")
    for group_id in [8, 9, 10]:
        values = [group_id if f["columnName"] == "id" else dict(TEXT="group", INTEGER=0).get(f["affinity"])
                  for f in group["fields"]]
        db.execute("INSERT INTO proxy_groups VALUES (" + ",".join("?" * len(values)) + ")", values)
    db.execute("UPDATE proxy_entities SET groupId=9,type=24 WHERE id=42")
    db.execute("UPDATE user_auto_select SET sourceId=8")
    for member, source in [(3, 8), (4, 10)]:
        db.execute("INSERT INTO proxy_entities(id, groupId, uuid, type, userOrder, tx, rx, status, ping, vmessBean) "
                   "VALUES (?, ?, 'physical', 4, 1, 0, 0, 0, 0, X'01')", (member, source))
    original = read()
    if not all(original):
        raise SystemExit("Empty session projection")
    db.execute("UPDATE proxy_entities SET tx=tx+1, rx=rx+2 WHERE id=3")
    db.execute("UPDATE proxy_entities SET ping=50, status=1, error='test', userOrder=7")
    db.execute("UPDATE proxy_entities SET vmessBean=X'02' WHERE id=4")
    if read() != original:
        raise SystemExit("Unrelated writes invalidated selection")
    for statement in [
        "UPDATE proxy_entities SET vmessBean=X'02' WHERE id=3",
        "UPDATE proxy_entities SET uuid='different' WHERE id=3",
        "UPDATE proxy_groups SET isSelector=1 WHERE id=8",
        "UPDATE proxy_groups SET frontProxy=2 WHERE id=9",
        "UPDATE user_auto_select SET revision=revision+1",
        "UPDATE user_auto_select SET definition=X'02'",
        "UPDATE proxy_entities SET groupId=8 WHERE id=4",
        "DELETE FROM proxy_entities WHERE id=3",
        "DELETE FROM proxy_groups WHERE id=8",
    ]:
        db.execute("SAVEPOINT scenario")
        db.execute(statement)
        if read() == original:
            raise SystemExit("Stale selection projection: " + statement)
        db.execute("ROLLBACK TO scenario")
        db.execute("RELEASE scenario")


def verify_linked_owner(schema):
    import sqlite3
    db = sqlite3.connect(":memory:")
    db.execute("PRAGMA foreign_keys=ON")
    for entity in schema["entities"]:
        for entry in [entity, *entity.get("indices", [])]:
            db.execute(entry["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
    proxy = next(e for e in schema["entities"] if e["tableName"] == "proxy_entities")
    for profile in [1, 42]:
        values = [profile if f["columnName"] == "id" else dict(TEXT="owner", INTEGER=0).get(f["affinity"])
                  for f in proxy["fields"]]
        db.execute("INSERT INTO proxy_entities VALUES (" + ",".join("?" * len(values)) + ")", values)
    with db:
        db.execute("INSERT INTO user_auto_select VALUES (1,'owner',NULL,1,X'01',11,22,NULL)")
        db.execute("UPDATE proxy_entities SET tx=11,rx=22 WHERE id=42")
        db.execute("UPDATE user_auto_select SET logicalId=42,tx=0,rx=0 WHERE id=1")
        db.execute("DELETE FROM proxy_entities WHERE id=1")
    if db.execute("SELECT logicalId,tx,rx FROM user_auto_select").fetchall() != [(42, 0, 0)]:
        raise SystemExit("Owner ID confused with proxy ID")
    try:
        with db:
            db.execute("INSERT INTO user_auto_select VALUES (2,'second',NULL,1,X'02',0,0,42)")
    except sqlite3.IntegrityError:
        pass
    else:
        raise SystemExit("Shared logical profile ID accepted")
    with db:
        db.execute("UPDATE proxy_entities SET tx=tx+2,rx=rx+3 WHERE id=42")
        if db.execute("SELECT tx,rx FROM proxy_entities WHERE id=42").fetchone() != (13, 25):
            raise SystemExit("Logical counters changed")
        verify_selection_inputs(db, schema)
        db.execute("DELETE FROM proxy_entities WHERE id=42")
        if db.execute("SELECT COUNT(*) FROM user_auto_select").fetchone() != (0,):
            raise SystemExit("Orphaned logical definition")
    db.close()


def main():
    expected = schemas(BASELINE, rename=True)
    actual = schemas("HEAD")
    # The namespace baseline remains byte-for-byte immutable. The first
    # reviewed extension is an additive, nullable Auto Select column in v7.
    extension = "com.niefigger.hub.database.HubDatabase/7.json"
    if extension not in actual:
        raise SystemExit("Missing Auto Select Room schema v7")
    actual.pop(extension)
    old_path = ROOT + extension.replace("/7.json", "/6.json")
    old = json.loads(subprocess.check_output(["git", "show", "HEAD:" + old_path]))
    new = json.loads(subprocess.check_output(["git", "show", "HEAD:" + ROOT + extension]))
    old_db = old["database"]
    old_hash = old_db["identityHash"]
    old_db["version"] = 7
    old_db["identityHash"] = "7ec2cff4ec8bce4b98cda0bc565afbf1"
    old_db["setupQueries"] = [q.replace(old_hash, old_db["identityHash"]) for q in old_db["setupQueries"]]
    proxy = next(e for e in old_db["entities"] if e["tableName"] == "proxy_entities")
    proxy["createSql"] = proxy["createSql"][:-1] + ", `autoSelectBean` BLOB)"
    proxy["fields"].append({"fieldPath": "autoSelectBean", "columnName": "autoSelectBean",
                            "affinity": "BLOB", "notNull": False})
    if old != new:
        raise SystemExit("Unexpected Room schema v7 changes")
    model = extension.replace("/7.json", "/8.json")
    if actual.pop(model, None) != ("100644", "blob", "0f3f5397f841363a4a3306311250e087661100da"):
        raise SystemExit("Missing or modified reviewed v8 schema")
    latest = json.loads(subprocess.check_output(["git", "show", "HEAD:" + ROOT + model]))
    verify_model_migration(new["database"], latest["database"])
    linked = extension.replace("/7.json", "/9.json")
    if actual.pop(linked, None) != ("100644", "blob", "ae51a37a0a3e519ecbb18670ca3800f0f2df1027"):
        raise SystemExit("Missing or modified reviewed v9 schema")
    v9 = json.loads(subprocess.check_output(["git", "show", "HEAD:" + ROOT + linked]))["database"]
    if v9["version"] != 9 or v9["entities"][:-1] != latest["database"]["entities"][:-1]:
        raise SystemExit("Unexpected changes to profile, group or routing storage")
    verify_linked_owner(v9)
    named = linked.replace("/9.json", "/10.json")
    if actual.pop(named, None) != ("100644", "blob", "bd19c80c8441bcb1beac5a83690d044c08e522e1"):
        raise SystemExit("Missing or modified reviewed v10 schema")
    v10 = json.loads(subprocess.check_output(["git", "show", "HEAD:" + ROOT + named]))["database"]
    proxy = next(e for e in v9["entities"] if e["tableName"] == "proxy_entities")
    proxy["createSql"] = proxy["createSql"][:-1] + ", `selectionName` TEXT)"
    proxy["fields"].append(dict(fieldPath="selectionName", columnName="selectionName", affinity="TEXT", notNull=False))
    if v10["version"] != 10 or v10["entities"] != v9["entities"]:
        raise SystemExit("Unexpected v10 schema changes")
    verify_linked_owner(v10)
    if expected != actual:
        for path in sorted(expected.keys() | actual.keys()):
            if expected.get(path) != actual.get(path):
                print(f"{path}: expected {expected.get(path)}, got {actual.get(path)}", file=sys.stderr)
        raise SystemExit("Room schema baseline mismatch")
    print(f"Room baseline verified: {len(actual)} unchanged schema blobs and reviewed schemas v7/v8/v9/v10")


if __name__ == "__main__":
    main()

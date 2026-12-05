#!/usr/bin/env python3
"""Compare Room schema paths and exact Git blob IDs across the namespace move."""
import subprocess
import sys

BASELINE = "0e185a963aa0a3723fa1ab9ea8a759292f60caa0"
ROOT = "app/schemas/"
RENAMES = {
    "io.nekohasekai.sagernet.database.SagerDatabase": "com.niefigger.hub.database.SagerDatabase",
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


def main():
    expected = schemas(BASELINE, rename=True)
    actual = schemas("HEAD")
    if expected != actual:
        for path in sorted(expected.keys() | actual.keys()):
            if expected.get(path) != actual.get(path):
                print(f"{path}: expected {expected.get(path)}, got {actual.get(path)}", file=sys.stderr)
        raise SystemExit("Room schema baseline mismatch")
    print(f"Room baseline verified: {len(actual)} unchanged schema blobs")


if __name__ == "__main__":
    main()

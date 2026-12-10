#!/usr/bin/env python3
"""Read-only branch-scoped inventory; classification never authorizes deletion."""

import collections
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PATTERN = r"vlad[ _-]?box|sager[ _-]?net|neko[ _-]?box|nb4a|matsuri|nekobean|nekolog|neko_preferences|nekoDeserialize|TYPE_NEKO"
RUNTIME_NAMESPACE = re.compile(r"io[./_]nekohasekai[./_]sagernet|moe[./_]matsuri[./_]nb4a|moe[./_]nb4a", re.I)
COMPAT_NAMES = re.compile(r"nekobean|nekolog|neko_preferences|nekoDeserialize|TYPE_NEKO", re.I)
UPSTREAM_LINK = re.compile(r"(?:https?://|github\.com/|golang\.org/|git@|com\.github\.)\S*(?:sager[ _-]?net|neko[ _-]?box|nb4a|matsuri)", re.I)
PROJECT_REPO = re.compile(r"github\.com/niedigger4237/vladbox\b", re.I)

def classify(path, line):
    if path == "AUTHORS" or path == "LICENSE" or path.endswith(("/LICENSE", "/NOTICE", "/NOTICE.txt", "/AUTHORS")):
        return "attribution"
    if path.startswith(("docs/", "buildScript/test/")):
        return "historical-audit-or-test"
    if path.startswith("app/src/test/"):
        return "test-fixture"
    if RUNTIME_NAMESPACE.search(path) or RUNTIME_NAMESPACE.search(line) or COMPAT_NAMES.search(line) or COMPAT_NAMES.search(path):
        return "compatibility-review"
    if PROJECT_REPO.search(line):
        return "current-repository-reference"
    if UPSTREAM_LINK.search(line):
        return "upstream-reference"
    if path.startswith(".github/"):
        return "build-or-workflow-review"
    return "manual-review"


def main():
    result = subprocess.run(
        ["git", "-C", str(ROOT), "grep", "-I", "-n", "-i", "-E", "-e", PATTERN, "HEAD", "--", "."],
        check=False, capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if result.returncode not in (0, 1):
        raise SystemExit("git grep failed: " + result.stderr)
    matches = collections.defaultdict(list)
    for raw in result.stdout.splitlines():
        if not raw.startswith("HEAD:"):
            raise SystemExit("Unexpected inventory record")
        path, number, line = raw.removeprefix("HEAD:").split(":", 2)
        matches[classify(path, line)].append((path, number, line.strip()))
    print("LEGACY BRANDING INVENTORY (tracked HEAD text; lexical classification only)")
    print("Total matching lines:", sum(map(len, matches.values())))
    for category in sorted(matches):
        records = matches[category]
        print("\nCATEGORY", category, "lines", len(records), "files", len({r[0] for r in records}))
        for path, number, line in records:
            # Keep log output bounded for generated assets; the location is exact.
            excerpt = line if len(line) <= 500 else line[:500] + " [truncated]"
            print(f"{path}:{number}: {excerpt}")
    print("\nNo removal is authorized by this inventory. Review protected contracts independently.")


if __name__ == "__main__":
    main()

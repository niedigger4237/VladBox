"""Project accepted maintenance edits back to their exact historical inputs."""

from functools import cache
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
COMMITS = (
    "cf5aac0dbcc06c0f0bf7a1c4c9ff6a7c112880da",  # API 21 compatibility
    "15fbf1743795c8b983eb78a7966971ed5c6ecd45",  # Signed version policy
    "4d6d50244381e0fd4821f88b2453ce370f7d3d1b",  # Dead code and vector paths
)


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args], text=True)


@cache
def changes():
    revisions = {}
    for commit in COMMITS:
        paths = git("diff-tree", "--no-commit-id", "--name-only", "--diff-filter=M", "-r", commit).splitlines()
        for path in paths:
            before = git("show", f"{commit}^:{path}")
            after = git("show", f"{commit}:{path}")
            revisions.setdefault(path, []).append((before, after))
    return revisions


def historical_working_source(path, current):
    """Reverse only byte-for-byte reviewed outputs. All other changes remain visible."""
    for before, after in reversed(changes().get(str(path), ())):
        if current != after:
            break
        current = before
    return current


if __name__ == "__main__":
    paths = changes()
    for path, revisions in paths.items():
        current = (ROOT / path).read_text(encoding="utf-8")
        if current != revisions[-1][1]:
            raise SystemExit(f"Reviewed debt change differs: {path}")
        before = revisions[0][0]
        if historical_working_source(path, current) != before:
            raise SystemExit(f"Reviewed debt chain is discontinuous: {path}")
        if historical_working_source(path, current + "\n// unreviewed\n") == before:
            raise SystemExit(f"Unreviewed debt change was accepted: {path}")
    print(f"Reviewed maintenance edits verified at {len(paths)} exact paths")

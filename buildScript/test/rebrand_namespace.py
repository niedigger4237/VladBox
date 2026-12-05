#!/usr/bin/env python3
"""One-time namespace candidate migration. Run only on refactor/namespace-rebrand."""
import argparse
import pathlib
import re
import subprocess

OLD = ("io.nekohasekai.sagernet", "moe.matsuri.nb4a")
NEW = "com.niefigger.hub"
FORMS = [(x, NEW) for x in OLD] + [
    (x.replace(".", "/"), NEW.replace(".", "/")) for x in OLD
] + [(x.replace(".", "_"), NEW.replace(".", "_")) for x in OLD]
ROOT = pathlib.Path(__file__).resolve().parents[2]
TEXT = {".kt", ".java", ".aidl", ".xml", ".c", ".h", ".cpp", ".kts", ".gradle",
        ".pro", ".py", ".sh", ".properties", ".json", ".txt", ".go", ".yml", ".yaml", ".cmake"}
SELF = "buildScript/test/rebrand_namespace.py"


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args])


def renamed(value):
    for old, new in FORMS:
        value = value.replace(old, new)
    return value


def eligible(path):
    return not (path == SELF or path.startswith((".github/", "docs/", "app/src/main/cpp/warp_dpi/byedpi/"))) and (
        pathlib.Path(path).suffix in TEXT or path in (".gitignore", "gradlew", "run", "lint.xml")
    )


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    paths = [p.decode() for p in git("ls-files", "-z").split(b"\0") if p]
    if args.apply:
        branch = git("branch", "--show-current").decode().strip()
        if branch != "refactor/namespace-rebrand":
            raise SystemExit("Refusing to migrate outside isolated rebrand branch")
        if git("status", "--porcelain"):
            raise SystemExit("Clean checkout required")
    destinations = {}
    moves = []
    edits = []
    # Known app classes: explicit FQCN strings may follow the class rename.
    # Other old dotted string identifiers remain stable pending contract review.
    classes = set()
    for path in paths:
        match = re.match(r"app/src/(?:main|test)/(?:java|aidl)/(.+)\.(?:kt|java|aidl)$", path)
        if match:
            name = match.group(1).replace("/", ".")
            if name.startswith(tuple(x + "." for x in OLD)):
                classes.add(name)
    fqcn = re.compile("|".join(re.escape(x) + r"(?![\w])" for x in sorted(classes, key=len, reverse=True)))
    literals = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"')
    old_dotted = re.compile(r"(?:io\.nekohasekai\.sagernet|moe\.matsuri\.nb4a)(?:\.[\w$]+)*")
    old_markers = tuple(x for x, _ in FORMS)

    def transform(path, text):
        if path.startswith("app/schemas/"):
            return text
        if path.endswith((".kt", ".java", ".aidl")):
            # Preserve external protocol strings, persistent keys, package IDs,
            # broadcast actions etc. Unknown literals are listed for later review.
            result = []
            start = 0
            for m in literals.finditer(text):
                result.append(renamed(text[start:m.start()]))
                literal = m.group()
                literal = fqcn.sub(lambda z: renamed(z.group()), literal)
                for old, new in FORMS[2:]:
                    literal = literal.replace(old, new)
                result.append(literal)
                start = m.end()
            result.append(renamed(text[start:]))
            return "".join(result)
        if path.endswith(".xml"):
            # External native plugin discovery contract is not the app namespace.
            return renamed(text).replace(
                NEW + ".plugin.ACTION_NATIVE_PLUGIN", OLD[0] + ".plugin.ACTION_NATIVE_PLUGIN")
        return renamed(text)

    for path in paths:
        dest = renamed(path) if path.startswith(("app/src/", "app/schemas/")) else path
        if dest in destinations:
            raise SystemExit(f"Path collision: {destinations[dest]} / {path}")
        destinations[dest] = path
        if dest != path:
            moves.append((path, dest))
        if not eligible(path):
            continue
        raw = (ROOT / path).read_bytes()
        try:
            original = raw.decode("utf-8")
        except UnicodeDecodeError:
            continue
        if not any(x in original for x in old_markers):
            continue
        updated = transform(path, original)
        if original != updated:
            edits.append((path, updated.encode("utf-8")))
        for num, line in enumerate(updated.splitlines(), 1):
            if any(x in line for x in old_markers):
                print(f"REVIEW retained {dest}:{num}: {line.strip()[:350]}")
        if path.endswith((".kt", ".java", ".aidl")):
            for num, line in enumerate(original.splitlines(), 1):
                if old_dotted.search(line) and '"' in line:
                    print(f"REVIEW literal {path}:{num}: {line.strip()[:350]}")
    print(f"Move {len(moves)} paths; rewrite {len(edits)} files")
    if not args.apply:
        return
    for path, content in edits:
        (ROOT / path).write_bytes(content)
    for src, dest in moves:
        source, target = ROOT / src, ROOT / dest
        if target.exists():
            raise SystemExit(f"Target already exists: {dest}")
        target.parent.mkdir(parents=True, exist_ok=True)
        source.rename(target)
    # The Room schema directory is renamed, never the schema JSON contents.
    for src, dest in moves:
        if src.startswith("app/schemas/"):
            assert (ROOT / dest).read_bytes() == git("show", "HEAD:" + src), src
    # Keep the app identity unchanged.
    assert "PACKAGE_NAME=com.niefigger.hub" in (ROOT / "nb4a.properties").read_text()
    assert 'namespace = "com.niefigger.hub"' in (ROOT / "app/build.gradle.kts").read_text()
    for src, dest in moves:
        assert (ROOT / dest).is_file() and not (ROOT / src).exists(), src
    print("Namespace candidate generated. Workflow references and Android upgrade compatibility require review.")


if __name__ == "__main__":
    main()

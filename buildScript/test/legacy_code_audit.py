#!/usr/bin/env python3
"""Advisory source-level class and dependency evidence; not a call graph."""
import argparse
import collections
import json
from pathlib import Path
import re
import tempfile
from legacy_resource_audit import tracked, TEXT, TOKEN

# Explicitly scoped to top-level declarations in ordinary Kotlin/Java syntax.
DECL = re.compile(r"^(?:(?:public|internal|private|protected|abstract|open|final|"
                  r"sealed|data|enum|annotation|value|actual|expect|static)\s+)*"
                  r"(?:class|interface|object|record)\s+([A-Za-z_][A-Za-z0-9_]*)\b")
PRIVATE_FUNCTION = re.compile(r"^\s*private\s+(?:(?:inline|suspend|tailrec|operator|infix)\s+)*"
                              r"fun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(")
MARKERS = {
    "androidsvg": ("com.caverock.androidsvg",),
    "material-about-library": ("com.danielstone.materialaboutlibrary",),
    "recyclerview-fastscroll": ("com.simplecityapps.recyclerview_fastscroll",),
    "swiperefreshlayout": ("androidx.swiperefreshlayout",),
    "constraintlayout": ("androidx.constraintlayout",),
    "navigation": ("androidx.navigation",),
    "preference": ("androidx.preference", "PreferenceScreen"),
    "work-runtime": ("androidx.work", "WorkManager"),
    "work-multiprocess": ("androidx.work.multiprocess", "RemoteWorkManager",
                          "RemoteCoroutineWorker", "RemoteListenableWorker"),
    "process-phoenix": ("com.jakewharton.processphoenix", "ProcessPhoenix"),
    "editorkit": ("com.blacksquircle.ui",),
    "zxing": ("com.google.zxing", "com.king.zxing"),
    "room": ("androidx.room",),
    "roomigrant": ("roomigrant", "Roomigrant"),
    "gson": ("com.google.gson",),
    "kryo": ("com.esotericsoftware.kryo",),
    "guava": ("com.google.common",),
    "ini4j": ("org.ini4j",),
    "snakeyaml": ("org.yaml.snakeyaml",),
    "documentfile": ("androidx.documentfile",),
}


def inspect(root, paths):
    sources = {}
    warnings = []
    for name in paths:
        path = root / name
        if name.startswith(("docs/", "buildScript/test/legacy_")):
            continue
        if path.is_symlink():
            warnings.append(name + ": symlink not followed")
            continue
        if path.suffix.lower() not in TEXT:
            continue
        try:
            sources[name] = path.read_text(encoding="utf-8")
        except (OSError, UnicodeError):
            warnings.append(name + ": unreadable text")
    declarations = collections.defaultdict(list)
    private_functions = []
    for path, content in sources.items():
        if not path.startswith("app/src/") or not path.endswith((".kt", ".java")):
            continue
        for line, value in enumerate(content.splitlines(), 1):
            match = DECL.match(value)
            if match:
                declarations[match[1]].append((path, line))
            match = PRIVATE_FUNCTION.match(value)
            if match:
                private_functions.append((path, line, match[1]))
    index = collections.defaultdict(set)
    dependency_hits = collections.defaultdict(set)
    names = set(declarations) | {name for _, _, name in private_functions}
    for path, content in sources.items():
        for line, value in enumerate(content.splitlines(), 1):
            for name in set(TOKEN.findall(value)) & names:
                index[name].add((path, line))
            if path.startswith("app/src/"):
                for dep, markers in MARKERS.items():
                    if any(marker in value for marker in markers):
                        dependency_hits[dep].add((path, line))
    def locations(points):
        return [{"path": path, "line": line} for path, line in sorted(points)]
    classes = []
    for name, sites in sorted(declarations.items()):
        refs = index[name] - set(sites)
        classes.append({"name": name, "declarations": locations(sites),
                        "references": locations(refs),
                        "status": "review" if not refs and len(sites) == 1 else "has-text-evidence"})
    functions = []
    for path, line, name in private_functions:
        local = {site for site in index[name] if site[0] == path} - {(path, line)}
        if not local:
            functions.append({"name": name, "path": path, "line": line})
    deps = [{"name": name, "markers": list(markers),
             "references": locations(dependency_hits[name])}
            for name, markers in sorted(MARKERS.items())]
    return {"scanned_files": len(sources), "classes": classes,
            "private_function_review_candidates": functions, "dependencies": deps,
            "warnings": warnings, "limitations": [
                "Approximate regex declaration recognition, not Kotlin/Java parsing.",
                "Names may collide; comments, imports, tests and strings count as evidence.",
                "Does not model generated classes, framework callbacks, reflection, JNI, manifests after merging or transitive dependencies.",
                "Private functions may be called on their declaration line; all candidates require human inspection.",
                "No marker match is not evidence sufficient to remove a dependency.",
                "Does not classify property initializers: registration side effects must be preserved."
            ]}


def self_test():
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        fixture = {
            "app/src/main/java/Ui.kt": "class Live\nclass Old\nprivate fun unused() {}\nprivate fun called() {}\nfun run() = called()\n",
            "app/src/main/res/layout/main.xml": "<pkg.Live />",
            "app/src/main/java/Screen.kt": "class Screen\nimport androidx.preference.Preference\n",
        }
        for path, content in fixture.items():
            file = root / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(content, encoding="utf-8")
        result = inspect(root, fixture)
        classes = {row["name"]: row for row in result["classes"]}
        assert classes["Live"]["status"] == "has-text-evidence"
        assert classes["Old"]["status"] == "review"
        assert [row["name"] for row in result["private_function_review_candidates"]] == ["unused"]
        deps = {row["name"]: row for row in result["dependencies"]}
        assert deps["preference"]["references"]
        assert not deps["androidsvg"]["references"]
    print("Legacy code inventory self-test passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--output", type=Path, default=Path("legacy-code-inventory.json"))
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    root = args.root.resolve()
    result = inspect(root, tracked(root))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print("Scanned code evidence files:", result["scanned_files"])
    print("Recognized class names:", len(result["classes"]))
    for row in result["classes"]:
        if row["status"] == "review":
            print("CLASS REVIEW:", row["name"], row["declarations"][0]["path"])
    for row in result["private_function_review_candidates"]:
        print("FUNCTION REVIEW:", row["name"], row["path"], row["line"])
    for row in result["dependencies"]:
        print("DEPENDENCY:", row["name"], "marker locations:", len(row["references"]))
    print("Warnings:", len(result["warnings"]))
    print("Advisory evidence only; no code or dependencies removed by scanner.")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Conservative tracked-source inventory. Candidates are NOT deletion decisions."""
import argparse
import collections
import json
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET

KINDS = {"layout", "menu", "xml"}
TEXT = {".kt", ".kts", ".java", ".xml", ".aidl", ".go", ".c", ".h", ".cc",
        ".cpp", ".hpp", ".rs", ".pro", ".gradle", ".sh", ".py", ".json",
        ".yaml", ".yml", ".properties", ".txt", ".toml", ".mk"}
ANDROID = "{http://schemas.android.com/apk/res/android}"
RESOURCE = re.compile(r"\bR[.$](layout|menu|xml)\.([a-z][a-z0-9_]*)\b|"
                      r"@(?:[A-Za-z0-9_.]+:)?(layout|menu|xml)/([a-z][a-z0-9_]*)\b|"
                      r"\bR\$(layout|menu|xml)\b[^\n]{0,80}?[\"']([a-z][a-z0-9_]*)[\"']")
TOKEN = re.compile(r"\b[A-Za-z_][A-Za-z0-9_]*\b")
DYNAMIC = re.compile(r"\b(?:getIdentifier|Class\.forName|loadClass|FindClass|GetStaticFieldID|"
                     r"GetFieldID|RegisterNatives|loadLibrary|ServiceLoader|"
                     r"getDeclaredField|getDeclaredMethod|getField|getMethod)\b|"
                     r"\bR\.(?:layout|menu|xml)\.\*|tools:(?:keep|discard)|"
                     r"^\s*-(?:keep|keepclassmembers|keepnames)\b")


def tracked(root):
    raw = subprocess.check_output(["git", "ls-files", "-z"], cwd=root)
    return sorted(set(p.decode("utf-8") for p in raw.split(b"\0") if p))


def binding(name):
    return "".join(part[:1].upper() + part[1:] for part in name.split("_")) + "Binding"



def id_dependencies(sources, rows, warnings, review_layouts=()):
    """Report ID dependencies for removing the entire no-reference file set.

    Explicitly reviewed layouts may have references (e.g. CI path filters).
    Including them here does not declare those references harmless.
    Explicit references and weak names are separate. An ID declared in another
    source set is not proof of availability in every Android variant.
    """
    definitions = collections.defaultdict(set)
    declaration = re.compile(r"@\+id/([A-Za-z_][A-Za-z0-9_]*)\b")
    explicit_ref = re.compile(r"\bR(?:\.|\$)id\.([A-Za-z_][A-Za-z0-9_]*)\b|"
                              r"@id/([A-Za-z_][A-Za-z0-9_]*)\b")
    candidate_paths = {p for row in rows if row["status"] == "no-text-reference" or
                       (row["type"] == "layout" and row["name"] in review_layouts)
                       for p in row["declarations"]
                       if Path(p).parent.name.split("-")[0] in KINDS}
    for path, content in sources.items():
        if not path.endswith(".xml"):
            continue
        parts = Path(path).parts
        if len(parts) < 3 or parts[-3] != "res":
            continue
        try:
            tree = ET.fromstring(content)
        except ET.ParseError:
            warnings.append({"path": path, "reason": "resource XML parse failure for ID audit"})
            continue
        for node in tree.iter():
            for value in node.attrib.values():
                for name in declaration.findall(value):
                    definitions[name].add(path)
            if node.tag == "item" and node.get("type") == "id" and node.get("name"):
                definitions[node.get("name")].add(path)

    affected = {name for name, paths in definitions.items() if paths & candidate_paths}
    references = collections.defaultdict(set)
    weak = collections.defaultdict(set)
    for path, content in sources.items():
        if path in candidate_paths:
            continue
        for number, line in enumerate(content.splitlines(), 1):
            explicit = {a or b for a, b in explicit_ref.findall(line)} & affected
            for name in explicit:
                references[name].add((path, number))
            # Weak evidence includes imported IDs, dynamic strings and unrelated
            # tokens; do not mistake it for a direct R.id reference.
            for name in (set(TOKEN.findall(line)) & affected) - explicit:
                if path not in definitions[name]:
                    weak[name].add((path, number))

    def evidence(items):
        return [{"path": p, "line": n} for p, n in sorted(items)]

    result = []
    for name in sorted(affected):
        removed = definitions[name] & candidate_paths
        retained = definitions[name] - candidate_paths
        result.append({"name": name, "candidate_declarations": sorted(removed),
                       "other_declarations": sorted(retained),
                       "external_explicit_references": evidence(references[name]),
                       "external_weak_references": evidence(weak[name]),
                       "status": ("check-variant-declarations" if retained else
                                  "possible-missing-id" if references[name] or weak[name]
                                  else "no-external-text-evidence")})
    return result


def inspect(root, paths, review_layouts=()):
    declarations = collections.defaultdict(set)
    sources = {}
    warnings = []
    entrypoints = []
    for name in paths:
        path = root / name
        if path.is_symlink():
            warnings.append({"path": name, "reason": "symlink not followed"})
            continue
        if path.suffix.lower() not in TEXT:
            continue
        if name.startswith(("docs/", "buildScript/test/legacy_resource_audit")):
            continue
        try:
            content = path.read_text(encoding="utf-8")
        except (OSError, UnicodeError):
            warnings.append({"path": name, "reason": "unreadable text"})
            continue
        sources[name] = content
        parts = Path(name).parts
        if len(parts) >= 3 and parts[-3] == "res" and path.suffix == ".xml":
            kind = parts[-2].split("-")[0]
            if kind in KINDS:
                declarations[(kind, path.stem)].add(name)
            if kind == "values":
                try:
                    tree = ET.fromstring(content)
                    for node in tree:
                        kind = node.attrib.get("type") if node.tag == "item" else node.tag
                        resource_name = node.attrib.get("name")
                        if kind in KINDS and resource_name:
                            declarations[(kind, resource_name)].add(name)
                except ET.ParseError:
                    warnings.append({"path": name, "reason": "values XML parse failure"})
        if path.name == "AndroidManifest.xml":
            try:
                tree = ET.fromstring(content)
                for node in tree.iter():
                    if node.tag in {"application", "activity", "activity-alias",
                                    "service", "receiver", "provider", "instrumentation"}:
                        for attribute in ("name", "targetActivity", "parentActivityName"):
                            if ANDROID + attribute in node.attrib:
                                entrypoints.append({"path": name, "kind": node.tag,
                                    "attribute": attribute, "name": node.attrib[ANDROID + attribute]})
            except ET.ParseError:
                warnings.append({"path": name, "reason": "manifest XML parse failure"})

    by_name = collections.defaultdict(list)
    bindings = collections.defaultdict(list)
    for key in declarations:
        kind, name = key
        by_name[name].append(key)
        if kind == "layout":
            bindings[binding(name)].append(key)
    evidence = collections.defaultdict(set)
    dynamic = []
    for path, content in sources.items():
        for line_no, line in enumerate(content.splitlines(), 1):
            if DYNAMIC.search(line):
                dynamic.append({"path": path, "line": line_no})
            explicit = set()
            for match in RESOURCE.finditer(line):
                groups = match.groups()
                key = next((groups[i], groups[i+1]) for i in (0, 2, 4) if groups[i])
                if key in declarations:
                    evidence[key].add((path, line_no, "resource-reference"))
                    explicit.add(key)
            for token in set(TOKEN.findall(line)):
                for key in bindings.get(token, ()):
                    evidence[key].add((path, line_no, "binding-name"))
                    explicit.add(key)
                for key in by_name.get(token, ()):
                    # Bare names can be dynamic names, constants or unrelated
                    # words. Keep them as weak evidence, not proof of use.
                    if key not in explicit and path not in declarations[key]:
                        evidence[key].add((path, line_no, "name-only"))
    rows = []
    for key, files in sorted(declarations.items()):
        hits = sorted(evidence[key])
        rows.append({"type": key[0], "name": key[1], "declarations": sorted(files),
                     "status": "review-references" if hits else "no-text-reference",
                     "references": [{"path": p, "line": n, "kind": k} for p, n, k in hits]})
    missing_layouts = set(review_layouts) - {r["name"] for r in rows if r["type"] == "layout"}
    if missing_layouts:
        raise ValueError("Requested review layouts not found: " + ", ".join(sorted(missing_layouts)))
    ids = id_dependencies(sources, rows, warnings, review_layouts)
    return {"explicit_review_layouts": sorted(set(review_layouts)),
            "scanned_text_files": len(sources), "resources": rows,
            "candidate_id_dependencies": ids,
            "manifest_entrypoints": entrypoints, "dynamic_lookup_sites": dynamic,
            "warnings": warnings,
            "limitations": [
                "Tracked UTF-8 source snapshot only; excludes generated sources and dependencies.",
                "Text matching includes comments, tests, framework/other-module names and false positives.",
                "Dynamic construction, generated binding names, resource aliases, reflection and JNI may hide references.",
                "No-text-reference is a review candidate, never evidence sufficient for deletion.",
                "No Android Lint, resource merger or R8 reachability analysis was run by this script."
            ]}


def self_test():
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        fixture = {
            "app/src/main/res/layout/layout_host.xml": '<View />',
            "app/src/main/res/layout-land/layout_host.xml": '<View />',
            "app/src/main/res/layout/row_item.xml": '<View />',
            "app/src/main/res/layout/tv_screen.xml": '<View />',
            "app/src/main/res/layout/unused.xml": '<View />',
            "app/src/main/res/layout/review_host.xml": '<View id="@+id/review_only" />',
            ".github/workflows/ci.yml": "paths: [app/src/main/res/layout/review_host.xml]",
            "app/src/main/res/layout/unused_ids.xml": '<View id="@+id/only_old" other="@+id/shared_id" extra="@+id/unique_old" />',
            "app/src/main/res/values/ids.xml": '<resources><item type="id" name="shared_id"/></resources>',
            "app/src/main/res/menu/actions.xml": '<menu />',
            "app/src/main/res/xml/backup_rules.xml": '<rules />',
            "app/src/main/res/values/aliases.xml": '<resources><item type="layout" name="alias_host">@layout/layout_host</item></resources>',
            "app/src/main/AndroidManifest.xml": '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:name=".App" android:dataExtractionRules="@xml/backup_rules"><activity-alias android:name=".Alias" android:targetActivity=".Main"/></application></manifest>',
            "app/src/main/java/Ui.kt": 'LayoutHostBinding.inflate(inflater)\nif (tv) setContentView(R.layout.tv_screen)\nresources.getIdentifier("row_item", "layout", packageName)\nmenuInflater.inflate(R.menu.actions, menu)\nview.findViewById(R.id.only_old)\nview.findViewById(R.id.shared_id)',
            "app/src/main/java/Native.cpp": 'FindClass("pkg/Main");',
            "app/src/main/res/layout/alias_consumer.xml": '<include layout="@layout/alias_host" />',
        }
        for name, content in fixture.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
        report = inspect(root, fixture)
        rows = {(r["type"], r["name"]): r for r in report["resources"]}
        assert len(rows[("layout", "layout_host")]["declarations"]) == 2
        assert {r["kind"] for r in rows[("layout", "layout_host")]["references"]} >= {"binding-name", "resource-reference"}
        assert rows[("layout", "unused")]["status"] == "no-text-reference"
        for kind, name in [("layout", "tv_screen"), ("layout", "row_item"),
                           ("menu", "actions"), ("xml", "backup_rules"), ("layout", "alias_host")]:
            assert rows[(kind, name)]["status"] == "review-references"
        assert len(report["manifest_entrypoints"]) == 3
        assert len(report["dynamic_lookup_sites"]) == 2
        ids = {row["name"]: row for row in report["candidate_id_dependencies"]}
        assert ids["only_old"]["status"] == "possible-missing-id"
        assert ids["shared_id"]["status"] == "check-variant-declarations"
        assert ids["unique_old"]["status"] == "no-external-text-evidence"
        assert not report["warnings"]
        assert rows[("layout", "review_host")]["status"] == "review-references"
        assert "review_only" not in ids
        explicit_report = inspect(root, fixture, review_layouts=("review_host",))
        explicit_ids = {r["name"]: r for r in explicit_report["candidate_id_dependencies"]}
        assert explicit_ids["review_only"]["status"] == "no-external-text-evidence"
        assert explicit_report["explicit_review_layouts"] == ["review_host"]
    print("Legacy resource inventory self-test passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--output", type=Path, default=Path("legacy-resource-inventory.json"))
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--review-layout", action="append", default=[],
                        help="Include a named layout in ID analysis despite textual references; repeatable")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    root = args.root.resolve()
    report = inspect(root, tracked(root), review_layouts=args.review_layout)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    counts = collections.Counter((r["type"], r["status"]) for r in report["resources"])
    print("Scanned tracked text files:", report["scanned_text_files"])
    for kind in sorted(KINDS):
        print(kind, "total:", sum(n for (k, _), n in counts.items() if k == kind),
              "no text reference:", counts[(kind, "no-text-reference")])
    print("Manifest entry points:", len(report["manifest_entrypoints"]))
    print("Dynamic lookup sites:", len(report["dynamic_lookup_sites"]))
    print("Warnings:", len(report["warnings"]))
    print("Candidate ID dependencies:", len(report["candidate_id_dependencies"]))
    for row in report["candidate_id_dependencies"]:
        print("ID", row["name"], row["status"],
              "other declarations:", len(row["other_declarations"]),
              "external explicit:", len(row["external_explicit_references"]),
              "external weak:", len(row["external_weak_references"]))
    print("Review candidates only; no resources deleted.")


if __name__ == "__main__":
    main()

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


def inspect(root, paths):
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
    return {"scanned_text_files": len(sources), "resources": rows,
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
            "app/src/main/res/menu/actions.xml": '<menu />',
            "app/src/main/res/xml/backup_rules.xml": '<rules />',
            "app/src/main/res/values/aliases.xml": '<resources><item type="layout" name="alias_host">@layout/layout_host</item></resources>',
            "app/src/main/AndroidManifest.xml": '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:name=".App" android:dataExtractionRules="@xml/backup_rules"><activity-alias android:name=".Alias" android:targetActivity=".Main"/></application></manifest>',
            "app/src/main/java/Ui.kt": 'LayoutHostBinding.inflate(inflater)\nif (tv) setContentView(R.layout.tv_screen)\nresources.getIdentifier("row_item", "layout", packageName)\nmenuInflater.inflate(R.menu.actions, menu)',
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
        assert not report["warnings"]
    print("Legacy resource inventory self-test passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--output", type=Path, default=Path("legacy-resource-inventory.json"))
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    root = args.root.resolve()
    report = inspect(root, tracked(root))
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
    print("Review candidates only; no resources deleted.")


if __name__ == "__main__":
    main()

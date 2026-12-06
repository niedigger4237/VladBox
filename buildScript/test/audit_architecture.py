#!/usr/bin/env python3
"""Architecture baseline inventory, intentionally lexical rather than semantic."""
import collections
import pathlib
import re
import subprocess

from audit_package_structure import ROOT, PREFIX, PACKAGE, IMPORT, cycles
from verify_namespace_contract import verify_private_binder_contract

GLOBALS = ("DataStore", "NieFiggerHub", "HubDatabase", "BaseService", "RootDaemon", "RootShell", "Libcore")
BASELINE = "e858a4f3a7edb567890f97e43ab68259ec99d8de"
SOURCE = "app/src/main/java/com/niefigger/hub/"
TOKEN = re.compile(r"\b(" + "|".join(GLOBALS) + r")\b")
LAYERS = ("bg", "database", "fmt", "group", "ui", "ktx", "utils", "net", "plugin", "proxy", "generator", "widget")

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode("utf-8")

def read_sources(ref=None):
    if ref:
        paths = git("ls-tree", "-r", "--name-only", ref, "--", SOURCE).splitlines()
    else:
        paths = git("ls-files", "--", SOURCE).splitlines()
    return {p: git("show", ref + ":" + p) if ref else (ROOT / p).read_text(encoding="utf-8")
            for p in paths if p.endswith((".kt", ".java"))}

def measure(sources):
    packages = {PACKAGE.search(s).group(1) for s in sources.values() if PACKAGE.search(s)}
    graph = {p: set() for p in packages}
    files = []
    reversed_edges = []
    globals_by_layer = collections.Counter()
    for path, source in sorted(sources.items()):
        package = PACKAGE.search(source).group(1)
        layer = package[len(PREFIX)+1:].split(".")[0] if package != PREFIX else "(root)"
        refs = collections.Counter(TOKEN.findall(source))
        files.append((len(source.splitlines()), path, refs))
        for token, count in refs.items():
            globals_by_layer[layer, token] += count
        for target in IMPORT.findall(source):
            if not target.startswith(PREFIX + "."):
                continue
            candidate = target.removesuffix(".*")
            if not target.endswith(".*"):
                candidate = candidate.rsplit(".", 1)[0]
            while candidate not in packages and candidate.startswith(PREFIX + "."):
                candidate = candidate.rsplit(".", 1)[0]
            if candidate in packages and candidate != package:
                graph[package].add(candidate)
            if layer in ("bg", "database", "fmt", "group", "net") and target.startswith(PREFIX + ".ui."):
                reversed_edges.append((path, target))
    return files, graph, globals_by_layer, reversed_edges


def verify_traffic_boundary(sources):
    """Shared history is owned by traffic, never by the presentation layer."""
    owner = PREFIX + ".bg.traffic"
    old = PREFIX + ".ui.compose"
    names = ("DashboardTrafficHistory", "DashboardTrafficSample")
    history_path = SOURCE + "bg/traffic/DashboardTrafficHistory.kt"
    history = sources.get(history_path, "")
    if not history or PACKAGE.search(history).group(1) != owner:
        raise SystemExit("Missing shared traffic history owner")
    for target in IMPORT.findall(history):
        if not target.startswith(("kotlin.", "java.")):
            raise SystemExit("Non-platform-neutral traffic history import: " + target)
    for path, source in sources.items():
        for name in names:
            if old + "." + name in source:
                raise SystemExit("Stale UI traffic history reference: " + path)
            if re.search(r"\b" + name + r"\b", source):
                package = PACKAGE.search(source).group(1)
                if package != owner and owner + "." + name not in source and owner + ".*" not in IMPORT.findall(source):
                    raise SystemExit("Missing shared traffic history import: " + path + ": " + name)
    buffer = sources[SOURCE + "bg/proto/SessionTrafficBuffer.kt"]
    if any(t.startswith((PREFIX + ".ui.", "androidx.compose.")) for t in IMPORT.findall(buffer)):
        raise SystemExit("SessionTrafficBuffer must not depend on UI")
    print("Traffic boundary verified: shared history owned by bg.traffic; service buffer independent of UI")



def verify_core_boundary(sources):
    """Core adapters operate on an instance; active-service discovery belongs to bg."""
    old = PREFIX + ".bg.core.resetCoreConnections"
    owner = PREFIX + ".bg"
    adapter = SOURCE + "bg/core/"
    for path, source in sources.items():
        if path.startswith(adapter):
            if re.search(r"\b(?:DataStore|BaseService|resetCoreConnections)\b", source):
                raise SystemExit("Core adapter reaches into service ownership: " + path)
            if any(target.startswith(PREFIX + ".") and not target.startswith(PREFIX + ".bg.core.")
                   for target in IMPORT.findall(source)):
                raise SystemExit("Core adapter depends on app implementation: " + path)
        if old in source:
            raise SystemExit("Stale core reset reference: " + path)
        if re.search(r"\bresetCoreConnections\b", source):
            package = PACKAGE.search(source).group(1)
            if (package != owner and owner + ".resetCoreConnections" not in source
                    and owner + ".*" not in IMPORT.findall(source)):
                raise SystemExit("Missing service-layer core reset import: " + path)
    coordinator = sources.get(SOURCE + "bg/ActiveCoreConnections.kt", "")
    if not re.search(r"\bfun resetCoreConnections\(", coordinator):
        raise SystemExit("Missing active-core reset coordinator")
    print("Core boundary verified: active-service lookup is outside core adapters")


def main():
    baseline = measure(read_sources(BASELINE))
    sources = read_sources()
    verify_traffic_boundary(sources)
    verify_core_boundary(sources)
    verify_private_binder_contract()
    current = measure(sources)
    for label, result in (("BASELINE", baseline), ("CURRENT", current)):
        files, graph, references, back_edges = result
        print(label, "source files", len(files), "lines", sum(x[0] for x in files),
              "packages", len(graph), "explicit edges", sum(map(len, graph.values())),
              "largest SCC", max(map(len, cycles(graph)), default=0))
        print("LARGEST SOURCES (line count, lexical global token counts)")
        for length, path, counts in sorted(files, key=lambda x: (-x[0], x[1]))[:25]:
            print(length, path.removeprefix(SOURCE), dict(sorted(counts.items())))
        print("GLOBAL TOKEN COUNTS BY PACKAGE")
        for (layer, name), count in sorted(references.items()):
            print(layer, name, count)
        print("IMPLEMENTATION-TO-UI EXPLICIT IMPORTS", len(back_edges))
        for path, target in back_edges:
            print("BACK_EDGE", path.removeprefix(SOURCE), target)
    old = set(baseline[3])
    new = set(current[3])
    print("NEW BACK_EDGE CANDIDATES", len(new-old))
    for path, target in sorted(new-old):
        print("NEW_BACK_EDGE", path, target)
    print("REMOVED BACK_EDGE CANDIDATES", len(old-new))
    print("LIMITS: lexical counts include comments/strings and imports; no FQN, same-package, generated, reflection or call-graph resolution. Metrics are diagnostic, not quality scores.")

if __name__ == "__main__":
    main()

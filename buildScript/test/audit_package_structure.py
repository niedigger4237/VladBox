#!/usr/bin/env python3
"""Read-only source package and explicit import graph audit (not a compiler)."""
import collections
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
PREFIX = "com.niefigger.hub"
SOURCE = re.compile(r"^app/src/(main|test)/(java|aidl)/(.+)\.(kt|java|aidl)$")
PACKAGE = re.compile(r"(?m)^\s*package\s+([\w.]+)\s*;?")
IMPORT = re.compile(r"(?m)^[ \t]*import\s+(?:static\s+)?([\w.]+(?:\.\*)?)(?:\s+as\s+\w+)?[ \t]*;?[ \t]*(?://[^\n]*)?$")
EXTERNAL = {
    "app/src/main/java/com/github/shadowsocks/plugin/Utils.kt",
    "app/src/main/java/com/github/shadowsocks/plugin/fragment/AlertDialogFragment.kt",
    "app/src/main/java/io/nekohasekai/sagernet/BootReceiver.kt",
    "app/src/main/java/io/nekohasekai/sagernet/bg/ProxyService.kt",
    "app/src/main/java/io/nekohasekai/sagernet/bg/RootService.kt",
    "app/src/main/java/io/nekohasekai/sagernet/bg/TileService.kt",
    "app/src/main/java/io/nekohasekai/sagernet/bg/VpnService.kt",
}

def require(condition, message):
    if not condition:
        raise SystemExit(message)

def component(package):
    return package[len(PREFIX) + 1:].split(".")[0] if package != PREFIX else "(root)"

def cycles(graph):
    # Tarjan SCC; cycles are an inventory, not proof of incorrect architecture.
    index = {}
    low = {}
    stack = []
    active = set()
    result = []
    def visit(node):
        index[node] = low[node] = len(index)
        stack.append(node)
        active.add(node)
        for target in sorted(graph[node]):
            if target not in index:
                visit(target)
                low[node] = min(low[node], low[target])
            elif target in active:
                low[node] = min(low[node], index[target])
        if low[node] == index[node]:
            group = []
            while True:
                item = stack.pop()
                active.remove(item)
                group.append(item)
                if item == node:
                    break
            if len(group) > 1:
                result.append(sorted(group))
    for node in sorted(graph):
        if node not in index:
            visit(node)
    return sorted(result)

def main():
    paths = subprocess.check_output(["git", "-C", str(ROOT), "ls-files", "-z", "app/src"]).decode().split("\0")
    sources = []
    external = set()
    counts = collections.Counter()
    packages = set()
    for path in paths:
        match = SOURCE.fullmatch(path)
        if not match:
            continue
        source_set, _, relative, _ = match.groups()
        content = (ROOT / path).read_text(encoding="utf-8")
        declaration = PACKAGE.search(content)
        expected = relative.rsplit("/", 1)[0].replace("/", ".")
        require(declaration and declaration.group(1) == expected, "Package/path mismatch: " + path)
        if expected != PREFIX and not expected.startswith(PREFIX + "."):
            external.add(path)
            continue
        sources.append((path, source_set, expected, content))
        counts[source_set, component(expected)] += 1
        if source_set == "main":
            packages.add(expected)
    require(external == EXTERNAL, "External package inventory changed: " + repr(sorted(external ^ EXTERNAL)))
    graph = {package: set() for package in packages}
    grouped = {component(package): set() for package in packages}
    edges = collections.Counter()
    parent_imports = collections.Counter()
    missing = []
    duplicates = []
    wildcards = 0
    # Generated sources (R, BuildConfig, ViewBinding, AIDL, KSP) and
    # fully-qualified references are not resolved by this lexical inventory.
    for path, source_set, package, content in sources:
        imports = IMPORT.findall(content)
        for target, count in collections.Counter(imports).items():
            if count > 1:
                duplicates.append((path, target, count))
        for target in imports:
            if target.endswith(".*"):
                wildcards += 1
            if not target.startswith(PREFIX + "."):
                continue
            candidate = target.removesuffix(".*")
            if not target.endswith(".*"):
                candidate = candidate.rsplit(".", 1)[0]
            while candidate not in packages and candidate.startswith(PREFIX + "."):
                candidate = candidate.rsplit(".", 1)[0]
            if candidate not in packages:
                missing.append((path, target))
                continue
            if source_set != "main" or candidate == package:
                continue
            graph[package].add(candidate)
            edges[package, candidate] += 1
            src, dst = component(package), component(candidate)
            if src != dst:
                grouped[src].add(dst)
                parent_imports[src, dst] += 1
    print("SOURCE COUNTS (implementation namespace)")
    for (source_set, name), count in sorted(counts.items()):
        print(source_set, name, count)
    print("TOTAL", sum(counts.values()), "main packages", len(packages), "external allowlisted files", len(external))
    for path in sorted(external):
        print("EXTERNAL", path)
    print("EXPLICIT INTERNAL IMPORT EDGES", len(edges))
    for (src, dst), count in sorted(edges.items()):
        print("EDGE", src, "->", dst, count)
    print("EXPLICIT IMPORTS BETWEEN PARENT PACKAGES", len(parent_imports), "distinct directions")
    for (src, dst), count in sorted(parent_imports.items()):
        print("PARENT_EDGE", src, "->", dst, count)
    print("TOP-LEVEL PACKAGE CYCLES")
    for group in cycles(grouped):
        print("SCC", ", ".join(group))
    print("EXACT PACKAGE CYCLES")
    for group in cycles(graph):
        print("SCC", ", ".join(group))
    print("WILDCARD IMPORT OCCURRENCES", wildcards)
    print("DUPLICATE IMPORT CANDIDATES", len(duplicates))
    for path, target, count in duplicates:
        print("DUPLICATE", path, target, count)
    print("UNRESOLVED PACKAGE CANDIDATES", len(missing))
    for path, target in missing:
        print("REVIEW", path, target)
    print("LIMITS: lexical explicit imports only; generated symbols, implicit same-package references, FQNs, reflection, aliases and symbol resolution require compiler/device validation.")
    print("Package structure audit passed: exact source/path and external allowlist verified.")

if __name__ == "__main__":
    main()

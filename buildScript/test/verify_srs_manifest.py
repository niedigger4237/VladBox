#!/usr/bin/env python3
"""Record staged rule-set inputs and verify their bytes in signed APKs and AABs."""

import argparse
import hashlib
import re
from pathlib import Path
from zipfile import ZipFile


HEADER = "name\tsource\trevision\tsha256\tbytes\n"
METADATA = ("manifest.txt", "checksums.txt", "provenance.tsv")
NAME = r"[a-zA-Z0-9_.-]+\.srs"


def rule_sets(read):
    names = read("manifest.txt").decode("utf-8").splitlines()
    if not names or len(names) != len(set(names)) or any(not re.fullmatch(NAME, name) for name in names):
        raise ValueError("Invalid SRS file list")
    sums = {}
    for line in read("checksums.txt").decode("utf-8").splitlines():
        entry = re.fullmatch(r"([0-9a-f]{64})  (" + NAME + ")", line)
        if entry is None or entry[2] in sums:
            raise ValueError("Invalid SRS checksums.txt entry")
        sums[entry[2]] = entry[1]
    if sums.keys() != set(names):
        raise ValueError("SRS checksums.txt does not match manifest.txt")
    return names, sums


def provenance(lines, names):
    sources = {}
    for line in lines:
        name, source, revision, *details = line.split("\t")
        if (name in sources or not re.fullmatch(r"[0-9a-f]{40}", revision)
                or not source.startswith("https://") or revision not in source.split("/")):
            raise ValueError(f"Invalid SRS provenance for {name}")
        sources[name] = (source, revision, details)
    if sources.keys() != set(names):
        raise ValueError("SRS provenance does not match manifest.txt")
    return sources


def inspect_bytes(name, content, checksum):
    if len(content) < 4 or not content.startswith(b"SRS"):
        raise ValueError(f"Invalid SRS header: {name}")
    if hashlib.sha256(content).hexdigest() != checksum:
        raise ValueError(f"SRS checksum mismatch: {name}")
    return str(len(content))


def prepare(directory, source_file):
    read = lambda name: (directory / name).read_bytes()
    names, sums = rule_sets(read)
    sources = provenance(source_file.read_text(encoding="utf-8").splitlines(), names)
    rows = [HEADER]
    for name in names:
        source, revision, details = sources[name]
        if details:
            raise ValueError(f"Unexpected staged provenance fields: {name}")
        size = inspect_bytes(name, read(name), sums[name])
        rows.append(f"{name}\t{source}\t{revision}\t{sums[name]}\t{size}\n")
    (directory / "provenance.tsv").write_text("".join(rows), encoding="utf-8")
    print(f"Recorded provenance for {len(names)} staged SRS files")


def check_package(package, staged):
    prefix = ("base/" if package.suffix == ".aab" else "") + "assets/sing-box/rule-set/"
    with ZipFile(package) as archive:
        entries = [name.removeprefix(prefix) for name in archive.namelist()
                   if name.startswith(prefix) and not name.endswith("/")]
        if len(set(entries)) != len(entries):
            raise ValueError("Duplicate ZIP entry under the SRS asset directory")
        read = lambda name: archive.read(prefix + name)
        for name in METADATA:
            if staged is not None and read(name) != (staged / name).read_bytes():
                raise ValueError(f"Packaged SRS metadata differs from staged metadata: {name}")
        names, sums = rule_sets(read)
        if {entry for entry in entries if entry.endswith(".srs")} != set(names):
            raise ValueError("Packaged SRS file set does not match manifest.txt")
        contents = read("provenance.tsv").decode("utf-8")
        if not contents.startswith(HEADER):
            raise ValueError("Invalid SRS provenance header")
        sources = provenance(contents.removeprefix(HEADER).splitlines(), names)
        for name in names:
            size = inspect_bytes(name, read(name), sums[name])
            if sources[name][2] != [sums[name], size]:
                raise ValueError(f"Packaged SRS does not match recorded hash or size: {name}")
    print(f"{package.name}: verified {len(names)} packaged SRS files")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="action", required=True)
    stage = subparsers.add_parser("prepare")
    stage.add_argument("directory", type=Path)
    stage.add_argument("sources", type=Path)
    verify = subparsers.add_parser("verify")
    verify.add_argument("--staged", type=Path)
    verify.add_argument("path", type=Path)
    args = parser.parse_args()
    try:
        if args.action == "prepare":
            prepare(args.directory, args.sources)
        else:
            packages = sorted(p for p in args.path.rglob("*") if p.suffix in {".apk", ".aab"})
            if args.path.is_file() and args.path.suffix in {".apk", ".aab"}:
                packages = [args.path]
            if not packages:
                raise ValueError("No APK or AAB to verify")
            for package in packages:
                check_package(package, args.staged)
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"SRS verification failed: {error}\n")


if __name__ == "__main__":
    main()

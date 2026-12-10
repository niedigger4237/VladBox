#!/usr/bin/env python3
"""Collect evidence from the actual minified APK and tracked sources, without modifying R8."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import zipfile

PATTERNS = {
    "reflection": re.compile(r"\b(?:Class\s*\.\s*forName|loadClass|getField|getFields|getDeclaredField|getDeclaredFields|getMethod|getMethods|getDeclaredMethod|getDeclaredMethods|getConstructor|getConstructors|getDeclaredConstructor|getDeclaredConstructors|newInstance|ServiceLoader|Proxy\.newProxyInstance)\b"),
    "serialization": re.compile(r"\b(?:Gson|GsonBuilder|TypeToken|SerializedName|fromJson|toJson|toJsonTree|Kryo|TypeConverter|TypeConverters|Parcelable|Parcelize|CREATOR|GenerateRoomMigrations)\b"),
    "native": re.compile(r"\b(?:external\s+fun|native\s+[\w<>\[\]]+\s+\w+\s*\(|JNIEXPORT|Java_[A-Za-z0-9_]+|FindClass|GetFieldID|GetStaticFieldID|GetMethodID|GetStaticMethodID|RegisterNatives|loadLibrary|libcore\.)"),
    "framework": re.compile(r"\b(?:Room\.databaseBuilder|Room\.inMemoryDatabaseBuilder|WorkerFactory|ListenableWorker|CoroutineWorker|RemoteCoroutineWorker|RemoteListenableWorker|android:name|android:targetActivity|android:fragment|class=|android:onClick|tools:keep)\b"),
}
SOURCE_SUFFIXES = {".kt", ".java", ".xml", ".aidl", ".c", ".cpp", ".h", ".cc",
                   ".hpp", ".go", ".patch", ".rs", ".pro", ".gradle", ".kts"}
REPORTS = ("configuration.txt", "mapping.txt", "usage.txt", "seeds.txt")


def apk_metrics(path):
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    result = {"name": path.name, "apk_bytes": path.stat().st_size,
              "sha256": digest,
              "dex": [], "native_uncompressed_bytes": 0, "native_compressed_bytes": 0}
    with zipfile.ZipFile(path) as apk:
        for entry in apk.infolist():
            if re.fullmatch(r"classes(?:[0-9]+)?\.dex", entry.filename):
                with apk.open(entry) as stream:
                    header = stream.read(112)
                if len(header) != 112 or not header.startswith(b"dex\n"):
                    raise ValueError("Unexpected DEX header: " + entry.filename)
                if struct.unpack_from("<I", header, 40)[0] != 0x12345678:
                    raise ValueError("Unexpected DEX endianness: " + entry.filename)
                result["dex"].append({
                    "name": entry.filename,
                    "bytes": entry.file_size,
                    "compressed_bytes": entry.compress_size,
                    "class_defs": struct.unpack_from("<I", header, 96)[0],
                    "method_ids": struct.unpack_from("<I", header, 88)[0],
                })
            elif entry.filename.startswith("lib/") and entry.filename.endswith(".so"):
                result["native_uncompressed_bytes"] += entry.file_size
                result["native_compressed_bytes"] += entry.compress_size
    if not result["dex"]:
        raise ValueError("No classes*.dex in " + str(path))
    result["dex"].sort(key=lambda row: row["name"])
    for key in ("bytes", "compressed_bytes", "class_defs", "method_ids"):
        result["dex_total_" + key] = sum(row[key] for row in result["dex"])
    return result


def source_evidence(root):
    paths = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).split(b"\0")
    hits = []
    warnings = []
    for raw in paths:
        if not raw:
            continue
        name = raw.decode("utf-8")
        path = root / name
        if path.suffix.lower() not in SOURCE_SUFFIXES:
            continue
        if name.startswith(("docs/", "buildScript/test/")):
            continue
        if path.is_symlink():
            warnings.append(name + ": symlink skipped")
            continue
        try:
            content = path.read_text(encoding="utf-8")
        except (OSError, UnicodeError):
            warnings.append(name + ": unavailable as text")
            continue
        for number, line in enumerate(content.splitlines(), 1):
            categories = [key for key, pattern in PATTERNS.items() if pattern.search(line)]
            if categories:
                hits.append({"path": name, "line": number, "categories": categories})
    return {"hits": hits, "warnings": warnings,
            "limitations": "Text evidence only; not a reachability proof. Generated classes, merged manifests, binary JNI and computed names may be missing."}


def self_test():
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "fixture.apk"
        dex = bytearray(112)
        dex[:8] = b"dex\n035\0"
        struct.pack_into("<I", dex, 40, 0x12345678)
        struct.pack_into("<I", dex, 88, 7)
        struct.pack_into("<I", dex, 96, 3)
        with zipfile.ZipFile(path, "w") as apk:
            apk.writestr("classes.dex", dex)
            apk.writestr("classes2.dex", dex)
            apk.writestr("lib/arm64-v8a/libfixture.so", b"native")
        measured = apk_metrics(path)
        assert measured["dex_total_class_defs"] == 6
        assert measured["dex_total_method_ids"] == 14
        assert measured["dex_total_bytes"] == 224
        assert measured["native_uncompressed_bytes"] == 6
        assert PATTERNS["reflection"].search("bean.javaClass.getField(fieldName)")
        assert PATTERNS["native"].search("private external fun call()")
    print("R8 audit fixture passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--apk-dir", type=Path)
    parser.add_argument("--mapping-dir", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    if not (args.apk_dir and args.mapping_dir and args.output):
        parser.error("apk-dir, mapping-dir and output are required")
    args.output.mkdir(parents=True, exist_ok=True)
    report_dir = args.output / "mapping"
    report_dir.mkdir(exist_ok=True)
    report_status = {}
    for name in REPORTS:
        source = args.mapping_dir / name
        report_status[name] = source.stat().st_size if source.is_file() else None
        if source.is_file():
            shutil.copyfile(source, report_dir / name)
    apks = [apk_metrics(path) for path in sorted(args.apk_dir.rglob("*.apk"))]
    if not apks:
        raise ValueError("No APKs found")
    summary = {"commit": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(),
               "reports": report_status, "apks": apks,
               "note": "DEX method IDs summed across DEX files are not unique methods."}
    (args.output / "apk-metrics.json").write_text(json.dumps(summary, indent=2) + "\n")
    (args.output / "source-evidence.json").write_text(json.dumps(source_evidence(Path.cwd()), indent=2) + "\n")
    print(json.dumps(summary, indent=2))
    if any(report_status[name] is None for name in ("configuration.txt", "mapping.txt", "usage.txt")):
        raise RuntimeError("Required R8 reports missing; inspect uploaded audit evidence")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Run full lint; accept only exact, reviewed pre-existing OSS preview findings."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
LEDGER = ROOT / "buildScript/test/oss_native_lint_debt.json"
FORBIDDEN = {"MissingPermission", "IntentFilterUniqueDataAttributes", "AutoboxingStateValueProperty",
             "NewApi", "InlinedApi", "ObsoleteSdkInt", "UnsafeOptInUsageError"}


def key(issue_id, path, message, source):
    return issue_id, path, message, source.strip()


def evaluate(report, log, rc, root=ROOT, ledger_path=LEDGER):
    policy = json.loads(ledger_path.read_text(encoding="utf-8"))
    if policy["schema"] != 1:
        raise ValueError("Unknown debt schema")
    allowed = Counter()
    for item in policy["issues"]:
        if item["id"] in FORBIDDEN or item["id"] not in policy["reasons"]:
            raise ValueError("Unreviewable issue in ledger: " + item["id"])
        p = Path(item["path"])
        if p.is_absolute() or ".." in p.parts:
            raise ValueError("Invalid ledger path")
        allowed[key(item["id"], item["path"], item["message"], item["source"])] += 1

    xml = ET.parse(report).getroot()
    if xml.tag != "issues":
        raise ValueError("Not a lint report")
    actual = Counter()
    errors = 0
    warnings = 0
    for issue in xml.findall("issue"):
        severity = issue.get("severity")
        if severity in {"Information", "Ignore"}:
            continue
        if severity not in {"Error", "Fatal", "Warning"}:
            raise ValueError("Unknown lint severity: " + str(severity))
        errors += severity in {"Error", "Fatal"}
        warnings += severity == "Warning"
        location = issue.find("location")
        if location is None or not location.get("file"):
            raise ValueError("Missing issue location")
        path = Path(location.get("file"))
        if not path.is_absolute():
            path = root / path
        path = path.resolve().relative_to(root.resolve()).as_posix()
        actual[key(issue.get("id"), path, issue.get("message"), issue.get("errorLine1", ""))] += 1

    raw = log.read_text(encoding="utf-8", errors="replace")
    if rc:
        # Never accept a compilation, setup, dependency resolution or other Gradle failure.
        failures = re.findall(r"Execution failed for task '([^']+)'\.", raw)
        counts = re.findall(r"Lint found (\d+) errors?, (\d+) warnings?", raw)
        if (failures != [":app:lintOssDebug"] or not counts or
                tuple(map(int, counts[-1])) != (errors, warnings) or errors == 0 or
                "Lint found errors in the project; aborting build." not in raw):
            raise ValueError("Gradle failure is not solely the reported lint findings")
    elif errors:
        raise ValueError("Gradle returned success despite lint errors")

    new = actual - allowed
    retired = allowed - actual
    print(f"Raw lint: {errors} errors, {warnings} warnings; reviewed debt present: {sum((actual & allowed).values())}")
    print(f"New/unreviewed findings: {sum(new.values())}; ledger entries no longer seen: {sum(retired.values())}")
    for (issue_id, path, message, source), count in sorted(new.items()):
        print(f"UNREVIEWED x{count}: {issue_id} {path}: {message} [{source}]")
    if retired:
        print("Remove obsolete ledger entries after reviewing the report.")
    return not new


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("report", type=Path)
    parser.add_argument("log", type=Path)
    parser.add_argument("gradle_rc", type=int)
    args = parser.parse_args()
    try:
        return 0 if evaluate(args.report, args.log, args.gradle_rc) else 1
    except (OSError, ValueError, KeyError, TypeError, ET.ParseError) as exc:
        print("Lint gate failed closed:", exc, file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())

#!/usr/bin/env python3
"""Choose a shared, monotonic code for signed GitHub Preview and Release builds."""
import argparse
import re
import subprocess

# APK 1.0.1 was signed and distributed before the shared policy.
SIGNED_LEGACY_FLOOR = 1016
PLAY_MAX = 2_100_000_000


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def parse_code(raw):
    if not re.fullmatch(r"[1-9][0-9]{0,9}", raw) or int(raw) > PLAY_MAX:
        raise ValueError(f"Invalid Android versionCode: {raw!r}")
    return int(raw)


def declared_code(properties, *, allow_legacy=False):
    codes = re.findall(r"^VERSION_CODE=(.*)$", properties, re.MULTILINE)
    old_preview_codes = re.findall(r"^PRE_VERSION_CODE=(.*)$", properties, re.MULTILINE)
    if len(codes) != 1 or len(old_preview_codes) > 1:
        raise ValueError("Expected one VERSION_CODE in hub.properties")
    if old_preview_codes:
        if not allow_legacy:
            raise ValueError("Signed distributions require the shared VERSION_CODE policy")
        return max(parse_code(codes[0]) * 5, parse_code(old_preview_codes[0]))
    return parse_code(codes[0])


def highest_accepted_code(accepted_ref):
    # Use first-parent commits so a proposed bump on a topic branch does not
    # authorize a signed Preview before main accepts it.
    versions = [SIGNED_LEGACY_FLOOR]
    for rev in git("log", "--first-parent", "--format=%H", accepted_ref, "--", "hub.properties").splitlines():
        versions.append(declared_code(git("show", f"{rev}:hub.properties"), allow_legacy=True))
    return max(versions)


def distribution_code(accepted_ref, *, release=False, test_code="0"):
    if git("rev-parse", "--is-shallow-repository") != "false":
        raise ValueError("The version check requires main history")
    accepted = git("rev-parse", "--verify", accepted_ref)
    head = git("rev-parse", "HEAD")
    if release:
        if head != accepted:
            raise ValueError("A signed Release must use the current accepted main commit")
    else:
        try:
            git("merge-base", "--is-ancestor", accepted, head)
        except subprocess.CalledProcessError as error:
            if error.returncode != 1:
                raise
            raise ValueError("Signed Preview source must include the current accepted main commit") from error
    code = declared_code(git("show", f"{accepted}:hub.properties"), allow_legacy=not release)
    floor = highest_accepted_code(accepted)
    if code < floor:
        raise ValueError(f"versionCode {code} would downgrade a signed distribution ({floor})")
    if test_code != "0" and parse_code(test_code) != code:
        raise ValueError(f"A signed test build must use the shared versionCode {code}")
    return code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accepted-ref", default="origin/main")
    parser.add_argument("--release", action="store_true")
    parser.add_argument("--test-code", default="0")
    args = parser.parse_args()
    try:
        print(distribution_code(args.accepted_ref, release=args.release, test_code=args.test_code))
    except (ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Fence reviewed legacy runtime identifiers; inventory remaining branding."""
import collections
import pathlib
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASELINE = "d3a12f1448cdb87080f2ffeca3e421dc1c1312a9"
PATTERN = r"io[./_]nekohasekai[./_]sagernet|moe[./_]matsuri[./_]nb4a|moe[./_]nb4a"
SCOPE = ("app/src", "app/proguard-rules.pro", "app/build.gradle.kts",
         "buildSrc", "libcore", "buildScript/test/transport-jvm")

def grep(pattern, ref=None, scope=(), ignore_case=False):
    args = ["git", "-C", str(ROOT), "grep", "-I", "-E"]
    if ignore_case:
        args.append("-i")
    args.extend(["-e", pattern])
    if ref:
        args.append(ref)
    args.extend(["--", *scope])
    result = subprocess.run(args, stdout=subprocess.PIPE, check=False, text=True, encoding="utf-8", errors="replace")
    if result.returncode not in (0, 1):
        raise SystemExit("git grep failed")
    lines = result.stdout.splitlines()
    if ref:
        lines = [line.removeprefix(ref + ":") for line in lines]
    return collections.Counter(lines)

def main():
    before = grep(PATTERN, BASELINE, SCOPE)
    dead = 'app/src/main/java/com/niefigger/hub/Constants.kt:    // const val SWITCH_WAKE_LOCK = "io.nekohasekai.sagernet.SWITCH_WAKELOCK"'
    if before[dead] != 1:
        raise SystemExit("Historical comment inventory mismatch")
    del before[dead]
    # Reviewed recovery publication refactor: two negative comparisons
    # consolidated into the positive rootRecoveryIdle guard. Preserve the
    # registered legacy service class and fence every other identifier.
    main = "app/src/main/java/com/niefigger/hub/ui/MainActivity.kt"
    old_guards = (
        main + ":" + "        if (HubConnection.serviceClass != io.nekohasekai.sagernet.bg.RootService::class.java ||",
        main + ":" + "                HubConnection.serviceClass != io.nekohasekai.sagernet.bg.RootService::class.java ||",
    )
    new_guard = main + ":" + "            HubConnection.serviceClass == io.nekohasekai.sagernet.bg.RootService::class.java &&"
    for guard in old_guards:
        if before[guard] != 1:
            raise SystemExit("Historical root recovery guard inventory mismatch")
        del before[guard]
    if before[new_guard]:
        raise SystemExit("Duplicate reviewed root recovery guard in baseline")
    before[new_guard] = 1
    after = grep(PATTERN, scope=SCOPE)
    if before != after:
        for line, count in sorted((after - before).items()):
            print("ADDED", count, line)
        for line, count in sorted((before - after).items()):
            print("REMOVED", count, line)
        raise SystemExit("Historical runtime identifier inventory changed; review compatibility before editing")
    print("Historical runtime identifier fence:", sum(after.values()), "reviewed occurrences")
    for line in sorted(after):
        print("PRESERVED", line)
    config = (ROOT / "app/src/main/java/com/niefigger/hub/fmt/ConfigBuilder.kt").read_text()
    if config.splitlines().count("import com.niefigger.hub.*") != 1:
        raise SystemExit("ConfigBuilder duplicate wildcard import")
    print("ConfigBuilder duplicate import and retired wake-lock comment removed.")
    print("APP BRANDING INVENTORY (including persisted names and third-party references)")
    for line, count in sorted(grep(r"vladbox|sagernet|nekobox|nb4a|matsuri|nekobean|nekolog|neko_preferences|sager_net|nekoDeserialize|TYPE_NEKO", scope=("app/src", "app/proguard-rules.pro", "app/build.gradle.kts"), ignore_case=True).items()):
        print(count, line)
    print("Legacy reference fence passed. Inventory is lexical and not a compiler check.")

if __name__ == "__main__":
    main()

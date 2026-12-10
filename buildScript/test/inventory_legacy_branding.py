#!/usr/bin/env python3
"""Read-only branch-scoped inventory; classification never authorizes deletion."""

import collections
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PATTERN = r"vlad[ _-]?box|sager[ _-]?net|neko[ _-]?box|nb4a|matsuri|nekobean|nekolog|neko_preferences|nekoDeserialize|TYPE_NEKO|libneko|neko[_-](common|log)|nekoutils|asterisk[ _-]?box|legacy[ _-]neko"
RUNTIME_NAMESPACE = re.compile(r"io[./_]nekohasekai[./_]sagernet|moe[./_]matsuri[./_](?:nb4a|exe|lite|plugin)|moe[./_]nb4a", re.I)
COMPAT_NAMES = re.compile(r"nekobean|nekolog|neko_preferences|nekoDeserialize|TYPE_NEKO|sager_net\.db|legacy[ _-]neko", re.I)
UPSTREAM_LINK = re.compile(r"(?:https?://|github\.com/|golang\.org/|git@|com\.github\.)\S*(?:sager[ _-]?net|neko[ _-]?box|nb4a|matsuri|libneko|asterisk[ _-]?box)", re.I)
PROJECT_REPO = re.compile(r"(?:github\.com|api\.github\.com/repos)/niedigger4237/vladbox\b", re.I)
OLD_DIAGNOSTIC = re.compile(r"SagerNet(?:Proxy|Root|Vpn)Service|sagernet:(?:proxy|root|vpn)", re.I)
MAIN = "app/src/main/java/com/niefigger/hub/"
SRS_PROVIDER_FILES = {
    "README.md", MAIN + "fmt/SrsSourcePolicy.kt", MAIN + "ui/AssetsActivity.kt",
    MAIN + "ui/assets/OnlineSrsPicker.kt", "buildScript/lib/assets.sh",
}
PROVENANCE_COMMENTS = {
    (MAIN + "fmt/trojan_go/TrojanGoBean.java", "// not used in NB4A"),
    (MAIN + "fmt/v2ray/V2RayFmt.kt", "// maybe from matsuri vmess exoprt"),
    (MAIN + "ui/layout/Layouts.kt", "// Matsuri style"),
}

def classify(path, line):
    if path == "AUTHORS" or path == "LICENSE" or path.endswith(("/LICENSE", "/NOTICE", "/NOTICE.txt", "/AUTHORS")):
        return "attribution"
    if path.startswith(("docs/", "buildScript/test/")):
        return "historical-audit-or-test"
    if path.startswith("app/src/test/"):
        return "test-fixture"
    if "Copyright" in line and ("contact-sagernet@" in line or "AsteriskBOX contributors" in line):
        return "attribution"
    if path in {
        "app/src/main/assets/root/boot-tether-monitor.sh",
        MAIN + "bg/root/RootBoot.kt", MAIN + "bg/root/RootDaemon.kt",
        MAIN + "bg/root/RootShutdownHandoff.kt", MAIN + "bg/root/RootWatchDecoder.kt",
    } and '"asteriskbox"' in line:
        return "root-owner-compatibility"
    if (path, line.strip()) in {
        (MAIN + "bg/root/RootSupervisorConfig.kt", "// as in AsteriskBOX: private/local ranges are never captured, otherwise hotspot clients lose DHCP/gateway"),
        (MAIN + "fmt/ConfigBuilder.kt", '// as in AsteriskBOX: sing-box redirects TCP itself, "lo" keeps local OUTPUT captured'),
        (MAIN + "fmt/ConfigBuilder.kt", "// AsteriskBOX keeps root and netd in the whitelist for shared traffic."),
        ("buildScript/lib/core/build_asteriskd.sh", "# and drops it into jniLibs as libasteriskd.so. Same flags as the upstream AsteriskBOX build."),
    }:
        return "upstream-provenance"
    if path in ("buildScript/lib/core/get_source_env.sh", "libcore/sync_gomod.sh") and re.search(r"\b(?:NF_LIBNEKO_CHECKOUT|COMMIT_LIBNEKO)\b", line):
        return "upstream-toolchain"
    if (path, line.strip()) in PROVENANCE_COMMENTS:
        return "upstream-provenance"
    if OLD_DIAGNOSTIC.search(line):
        return "obsolete-diagnostic"
    if RUNTIME_NAMESPACE.search(path) or RUNTIME_NAMESPACE.search(line) or COMPAT_NAMES.search(line) or COMPAT_NAMES.search(path):
        return "compatibility-review"
    if path in (".github/workflows/preview.yml", ".github/workflows/release.yml") and re.fullmatch(r"\s*ALIAS_NAME:\s*vladbox\s*", line):
        return "signing-compatibility"
    if PROJECT_REPO.search(line):
        return "current-repository-reference"
    if path in SRS_PROVIDER_FILES and re.search(r"\bSagerNet\b", line) and (re.search(r"sing-geo|rule-set|RunetFreedom|Select SRS|RULESET_DIR|No \.srs", line)):
        return "srs-provider-reference"
    if path == MAIN + "plugin/Plugins.kt" and (re.fullmatch(r'\s*"(?:Matsuri|SagerNet)"\s*', line) or "isUsingMatsuriExe(" in line):
        return "plugin-provider-reference"
    if path == MAIN + "fmt/ConfigBuilder.kt" and "Plugins.isUsingMatsuriExe(" in line:
        return "plugin-provider-reference"
    if path == "app/src/main/res/values/arrays.xml" and re.fullmatch(r"\s*<item>(?:Matsuri|SagerNet)</item>\s*", line):
        return "plugin-provider-reference"
    if UPSTREAM_LINK.search(line):
        return "upstream-reference"
    if path in ("libcore/build.sh", "libcore/init.sh") and re.search(r"\b(?:gomobile|gobind)-matsuri\b", line):
        return "upstream-toolchain"
    if path.startswith("libcore/") and re.search(r"\b(?:neko_common|neko_log|nekoutils)\b", line):
        return "upstream-api"
    if path == MAIN + "ui/dashboard/DashboardBrandIcon.kt" and "sing-box.sagernet.org" in line:
        return "upstream-reference"
    if path.startswith(".github/"):
        return "build-or-workflow-review"
    return "manual-review"


def verify_classification():
    cases = (
        (MAIN + "bg/ProxyService.kt", 'override val tag = "SagerNetProxyService"', "obsolete-diagnostic"),
        (MAIN + "Constants.kt", 'const val DB_PROFILE = "sager_net.db"', "compatibility-review"),
        (MAIN + "plugin/Plugins.kt", 'const val AUTHORITIES_PREFIX_NEKO_EXE = "moe.matsuri.exe."', "compatibility-review"),
        (MAIN + "ui/AboutFragment.kt", 'setURL("https://api.github.com/repos/niedigger4237/VladBox/releases/latest")', "current-repository-reference"),
        (".github/workflows/preview.yml", "ALIAS_NAME: vladbox", "signing-compatibility"),
        (MAIN + "ui/AssetsActivity.kt", 'arrayOf("SagerNet", "RunetFreedom")', "srs-provider-reference"),
        (MAIN + "plugin/Plugins.kt", '"Matsuri"', "plugin-provider-reference"),
        ("libcore/hub.go", "neko_common.RunMode = neko_common.RunMode_NekoBoxForAndroid", "upstream-api"),
        ("libcore/init.sh", 'mv "$GOPATH/bin/gomobile" "$GOPATH/bin/gomobile-matsuri"', "upstream-toolchain"),
        (MAIN + "bg/root/RootDaemon.kt", 'private const val OWNER = "asteriskbox"', "root-owner-compatibility"),
        ("buildScript/lib/core/get_source_env.sh", 'export NF_LIBNEKO_CHECKOUT="$NF_APP_ROOT/../nf-libneko-$COMMIT_LIBNEKO"', "upstream-toolchain"),
        (MAIN + "ui/Example.kt", 'Text("VladBox")', "manual-review"),
    )
    for path, line, expected in cases:
        if classify(path, line) != expected:
            raise SystemExit("Branding inventory classification regression: " + path)


def main():
    verify_classification()
    result = subprocess.run(
        ["git", "-C", str(ROOT), "grep", "-I", "-n", "-i", "-E", "-e", PATTERN, "HEAD", "--", "."],
        check=False, capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if result.returncode not in (0, 1):
        raise SystemExit("git grep failed: " + result.stderr)
    matches = collections.defaultdict(list)
    for raw in result.stdout.splitlines():
        if not raw.startswith("HEAD:"):
            raise SystemExit("Unexpected inventory record")
        path, number, line = raw.removeprefix("HEAD:").split(":", 2)
        matches[classify(path, line)].append((path, number, line.strip()))
    print("LEGACY BRANDING INVENTORY (tracked HEAD text; lexical classification only)")
    print("Total matching lines:", sum(map(len, matches.values())))
    for category in sorted(matches):
        records = matches[category]
        print("\nCATEGORY", category, "lines", len(records), "files", len({r[0] for r in records}))
        for path, number, line in records:
            # Keep log output bounded for generated assets; the location is exact.
            excerpt = line if len(line) <= 500 else line[:500] + " [truncated]"
            print(f"{path}:{number}: {excerpt}")
    print("\nNo removal is authorized by this inventory. Review protected contracts independently.")
    if matches.get("obsolete-diagnostic"):
        raise SystemExit("Retired diagnostic branding was reintroduced")


if __name__ == "__main__":
    main()

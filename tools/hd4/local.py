"""Local Windows build of the HD4 Preview. See docs/hd4/local.md."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import preview
import storage
import time
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "buildScript/test"))
from verify_hub_upgrade import S73
from verify_nf_payload import HELPERS, verify_payloads
from verify_srs_manifest import check_package

WORK = ROOT / ".hd4"
CORE = ROOT.parent / "NieFigger-Core-HD4"
SDK = WORK / "sdk"
TOOLS = SDK / "build-tools/35.0.1"
NDK = SDK / "ndk/28.0.13004108"
APP = ROOT / "app"
AAR = APP / "libs/libcore.aar"
RULES = APP / "src/main/assets/sing-box/rule-set"
ABI = "arm64-v8a"
JNI = APP / "src/main/jniLibs" / ABI
OUT = APP / "build/outputs/apk/preview/release"
BRANCH = "experiment/masque-handshake-detour"
HD4_BASE = "5adb40a77deb0b7d63dfa494f867d7e495e8259c"
HD4 = "931dc71fee0c041193e462c176942269d4caa093"
MOBILE = "17d6af34f6bd6d7e1e428e0c652c8b54a46bda4f"
NEKO = "1c47a3af71990a7b2192e03292b4d246c308ef0b"
BASE_TAGS = "with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0,with_masque"
TAGS = BASE_TAGS + ",nf_hd3_vpn,with_naive_outbound"
PACKAGE, CERT, CODE = S73
REFS = {
    "HD4": "0e5707d11675cbc46f2d2a184ccc2aeca20157bfd5b791bc7f73814f89ed2c85",
    "WG15.8": "82d10910fa97d48b9ff3a38c397e831904de485f0d44740486e9840d4969ce93",
}
LIB = WORK / "libcore"
GO = WORK / "go"
BIN = WORK / "bin"
TMP = WORK / "tmp"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def put(path, data):
    if not path.exists() or path.read_bytes() != data:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def run(*args, cwd=ROOT, capture=False, label=None, env=None):
    start = time.monotonic()
    result = subprocess.run(list(map(str, args)), cwd=cwd, env=env, check=False,
                            stdout=subprocess.PIPE if capture else None,
                            encoding="utf-8", errors="replace")
    if label:
        elapsed = round(time.monotonic() - start, 3)
        print(f"{label} {elapsed}s (exit {result.returncode})", flush=True)
        with (WORK / "timings.tsv").open("a", encoding="utf-8") as log:
            print(time.strftime("%Y-%m-%dT%H:%M:%S"), label, elapsed, result.returncode,
                  sep="\t", file=log)
    result.check_returncode()
    return result.stdout.strip() if capture else None


def setup():
    TMP.mkdir(parents=True, exist_ok=True)
    os.environ.update(JAVA_HOME=str(WORK / "jdk"), GRADLE_USER_HOME=str(WORK / "gradle"),
                      ANDROID_HOME=str(SDK), ANDROID_SDK_ROOT=str(SDK),
                      ANDROID_USER_HOME=str(WORK / "android"), BUILD_PLUGIN="none",
                      TMP=str(TMP), TEMP=str(TMP), GOTMPDIR=str(TMP),
                      GOPATH=str(GO), GOMODCACHE=str(GO / "pkg/mod"),
                      GOCACHE=str(WORK / "go-build"), GOWORK="off", GOTOOLCHAIN="local",
                      GOBIND=str(BIN / "gobind-matsuri.exe"), CGO_ENABLED="0")
    os.environ["PATH"] = os.pathsep.join(map(str, [WORK / "jdk/bin", SDK / "platform-tools",
                                                    BIN, os.environ["PATH"]]))
    for key in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "GOOS", "GOARCH", "GOFLAGS", "nkmr_minify"):
        os.environ.pop(key, None)
    proxy = Path.home() / "go/pkg/mod/cache/download"
    if proxy.is_dir():
        os.environ["GOPROXY"] = proxy.as_uri() + "," + run("go", "env", "GOPROXY", capture=True)
    require(run("git", "branch", "--show-current", capture=True) == BRANCH, "Wrong Hub branch")


def metadata(apk, abi=ABI):
    text = run(TOOLS / "aapt2.exe", "dump", "badging", apk, capture=True)
    require(re.search(r"^package: name='com\.niefigger\.hub' versionCode='1100' versionName='1\.1'", text, re.M)
            and re.search(rf"^native-code: '{re.escape(abi)}'\s*$", text, re.M), "Unexpected Preview package/version/ABI")


def verify(apk, abi=ABI):
    metadata(apk, abi)
    report = run("java", "-jar", TOOLS / "lib/apksigner.jar", "verify", "--verbose",
                 "--print-certs", apk, capture=True)
    digests = re.findall(r"certificate sha-256 digest:\s*([0-9a-f]{64})", report.lower())
    require(digests == [CERT] and "Number of signers: 1" in report,
            "Unexpected signing certificate")
    print(f"Verified {apk.name} {PACKAGE} {CODE} {abi} signer {CERT}")


def reference(name):
    apk = WORK / name / "NieFigger-Hub-Preview-Build-arm64-v8a.apk"
    require(sha(apk) == REFS[name], f"{name} SHA-256 mismatch")
    verify(apk)
    return apk


def stage():
    # Preserve the signed Preview's exact ROOT binaries and SRS snapshot.
    apk = reference("HD4")
    check_package(apk, None)
    with ZipFile(apk) as bundle:
        for lib in (*HELPERS, "libsingbox.so"):
            put(JNI / lib, bundle.read(f"lib/{ABI}/{lib}"))
        prefix = "assets/sing-box/rule-set/"
        for name in bundle.namelist():
            if name.startswith(prefix) and not name.endswith("/"):
                leaf = name[len(prefix):]
                require(re.fullmatch(r"[\w.-]+", leaf) and leaf not in (".", ".."), "Invalid asset")
                put(RULES / leaf, bundle.read(name))
    check_package(apk, RULES)
    root_info = run("go", "version", "-m", JNI / "libsingbox.so", capture=True)
    require("nf_hd3_vpn" not in root_info and "nf_root_android_dns" in root_info, "Unexpected ROOT tags")


def doctor():
    run("java", "-version")
    run(ROOT / "gradlew.bat", "--version")
    run("go", "version")
    for name in ("gomobile", "gobind"):
        info = run("go", "version", "-m", BIN / f"{name}-matsuri.exe", capture=True)
        require("vcs.revision=" + MOBILE in info and "vcs.modified=true" not in info, "Unexpected " + name)
        print(name, MOBILE)
    run(SDK / "cmdline-tools/12.0/bin/sdkmanager.bat", "--list_installed", "--sdk_root=" + str(SDK))
    run("adb", "version")
    print("Release key available" if signing() else "Release credentials unavailable")


def check_payload(apk):
    metadata(apk)
    verify_payloads([apk], "apk", {ABI}, APP)
    check_package(apk, RULES)
    print("APK SHA-256", sha(apk))


def safe_log(text):
    events = ("WARP_CONNECT|WG_HANDSHAKE|WG_AUTHENTICATED|DIRECT_PROBE|SESSION_CONFIRMED|"
              "HELPER_SOCKET_RELEASED|MASQUE_TEARDOWN|DIRECT_ACTIVE|FAILED|CANCELLED|TIMEOUT|"
              "REKEY|NETWORK_CHANGED|CLOSED")
    pattern = (r"\b(?:HD43 path=(?:HELPER|DIRECT) phase=(?:(?:HELPER|DIRECT[12])(?:_WAIT)?|FINISH) gen=\d{1,12} sent=\d{1,12} data=\d{1,12} recv=\d{1,12} wrong=\d{1,12} late=\d{1,12} input=\d{1,12} queued=\d{1,12} rejected=\d{1,12} accepted=\d{1,12} keep=\d{1,12} allow=\d{1,12} stack=\d{1,12} stack_err=\d{1,12} fault=(?:NONE|SESSION|(?:READ|WRITE)_(?:TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO)) close=(?:NONE|OK|TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO)|"
               r"HD5 stage=(?:HELPER_CONNECT|HELPER_READY|TEMPORARY_H2_READY|H3_HANDSHAKE|H3_AUTHENTICATED|H3_CONNECT_IP|WARMUP_BEGIN|WARMUP_COMPLETE|DIRECT_SOCKET_READY|DIRECT_SOCKET_FAILED|MIGRATION_BLOCKED|MIGRATION_BEGIN|ADD_PATH_FAILED|ADD_PATH_OK|DIRECT_RX_CONFIRMED|MIGRATION_CONFIRMED|BOOTSTRAP_PROBE_OK|DIRECT_PROBE_OK|PADDED_PROBE_OK|DATA_PLANE_VERIFIED|TEMPORARY_H2_RELEASED|TEMPORARY_H2_CLEANUP|RELEASE_FAILED|DIRECT_ACTIVE|RECONNECT|NETWORK_CHANGED|TIMEOUT|FAILED|CLOSED) ms=\d{1,16} total_ms=\d{1,16} attempt=[012] reason=(?:OK|SETUP|POLICY|TLS|REOPEN|RESET|DATA_LOSS|CANCELLED|H2_CONNECT|DIRECT_SOCKET|H3_HANDSHAKE|H3_CONNECT|H3_EARLY_CONNECT|WARMUP|PATH_UNAVAILABLE|UNDERLAY_CHANGED|SESSION_CLOSED|ABORTED|PEER_MIGRATION_DISABLED|ADD_PATH_ROLE|ADD_PATH_CLOSED|ADD_PATH_CANCELLED|ADD_PATH_TIMEOUT|ADD_PATH_DENIED|ADD_PATH_INIT|PATH_RESPONSE|SWITCH|DNS_BUILD|BOOTSTRAP_PROBE|DIRECT_PROBE|PADDED_PROBE|RELEASE) helper=(?:WAITING|CONNECTING|TCP|H2|RELEASED) main=(?:WAITING|RESET|QUIC|MOVED|VERIFIED|CLOSED) via_tx=\d{1,16} via_rx=\d{1,16} direct_tx=\d{1,16} direct_rx=\d{1,16} max_rx=\d{1,5}(?: disable_active_migration=(?:true|false|UNKNOWN) cid_limit=\d{1,20} max_udp=\d{1,19} max_dgram=\d{1,19} idle_ms=\d{1,16} version=\d{1,10} datagrams=(?:true|false)(?: preferred_address=(?:true|false|UNKNOWN))?| socket=(?:CONNECTED|CLOSED|UNBOUND|WRONG_PEER) network=(?:STABLE|CHANGED|HOST))?(?: transport=(?:NEW|WARM|READY|INIT_FAILED))?|"
               r"HD43 dns=(?:HELPER|DIRECT[12]) op=(?:OPEN|DEADLINE|BUILD|WRITE|READ|VALIDATE) writes=[0-2] reads=[01] check=(?:NONE|FORMAT|HEADER|ID|TRUNCATED|RCODE|QUESTION|OK) io=(?:OK|TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO) context=(?:LIVE|CANCEL|DEADLINE) ms=\d{1,8}|"
               r"HD43 masque=CLIENT ok=(?:true|false) pending=\d{1,8} ms=\d{1,8}|"
               r"MASQUE H[23] (?:attempt|CONNECT status=\d{3}|setup completed after \d{1,6}(?:\.\d{1,3})?m?s)|"
               r"AWG handshake: (?:sending initiation|authenticated response received|session established|session expired)|WireGuard client bind: authenticated session (?:established|expired)|MASQUE H[23] setup failed after \d{1,6}(?:\.\d{1,3})?m?s stage=(?:tcp|udp|tls|quic|http_init|connect_ip|ready) error=(?:http_rejected|cancelled|timeout|refused|unreachable|tls|closed|failed)|(?:received handshake response|sending handshake initiation|handshake did not complete|device closed|receiving keepalive packet))$|"
               rf"\bHD3 stage=(?:{events}) stage_ms=\d{{1,16}}(?: total_ms=\d{{1,16}})?$|"
               r"\bHD3 socket=(?:OWNER|UNDERLAY|DUP|TYPE|BIND|PROTECT|RECHECK|CLOSE|READY) "
               r"result=(?:OK|MISSING|CHANGED|INVALID|REJECTED|DENIED|IO|SYSTEM) errno=\d{1,4}$|"
               r"\bFAILURE code=HD_(?:DNS|PEER|TRANSPORT|STRUCTURE|IMPORT|GROUP|CORE|RUNTIME|VPN|CAPTURE|ROUTING)$")
    return "\n".join(match[0] for line in text.splitlines() if (match := re.search(pattern, line)))


def adb(action, serial, apk):
    require(serial, "Specify --serial from adb devices")
    def device(*args):
        return run(SDK / "platform-tools/adb.exe", "-s", serial, *args, capture=True)

    require(device("get-state") == "device", "ADB device unavailable")
    if apk:
        verify(apk)

    # Some devices report comma-separated UIDs for several Android users.
    # Query a single explicit user for both package identity and installed bytes.
    user = device("shell", "am", "get-current-user")
    require(re.fullmatch(r"[0-9]+", user), "Unknown Android user")

    def uid():
        rows = device("shell", "pm", "list", "packages", "-U", "--user", user, PACKAGE)
        matches = re.findall(rf"^package:{re.escape(PACKAGE)} uid:(\d+)$", rows, re.M)
        require(len(matches) == 1 and int(matches[0]) // 100000 == int(user),
                "Missing or ambiguous Hub UID for the current Android user")
        return matches[0]

    def installed_base():
        paths = device("shell", "pm", "path", "--user", user, PACKAGE).splitlines()
        base, = [x.removeprefix("package:") for x in paths if x.endswith("/base.apk")]
        require(re.fullmatch(r"/data/app/[\w./~+=-]+/base\.apk", base), "Unexpected package path")
        return base

    if action == "logs":
        app_uid = uid()
        path = WORK / time.strftime("hub-%Y%m%d-%H%M%S.log")
        data = safe_log(device("logcat", "-d", "--uid=" + app_uid, "-v", "threadtime"))
        path.write_text(data, encoding="utf-8")
        print(path, len(data.splitlines()), "safe HD events")
        return
    require(ABI in device("shell", "getprop", "ro.product.cpu.abilist").split(","), "No ARM64 support")
    before = uid()
    base = installed_base()
    with tempfile.TemporaryDirectory(dir=TMP) as tmp:
        installed = Path(tmp) / "installed.apk"
        device("pull", base, installed)
        verify(installed)
        installed_hash = sha(installed)
        print("Installed SHA-256", installed_hash, "UID", before)
        if action == "inspect" and apk:
            require(installed_hash == sha(apk), "Installed digest mismatch")
            print("Installed bytes match the verified Preview")
    print("Device", device("shell", "getprop", "ro.product.model"),
          "Android", device("shell", "getprop", "ro.build.version.release"))
    if action == "inspect":
        return
    require(device("shell", "am", "get-current-user") == user, "Android user changed")
    result = device("install", "-r", "--user", user, apk)
    require("Success" in result, "ADB installation failed")
    after = uid()
    require(after == before, "UID changed")
    base = installed_base()
    require(device("shell", "sha256sum", base).split()[0] == sha(apk), "Installed digest mismatch")
    print("Updated, UID preserved", after, sha(apk))


def sources(rev):
    require(re.fullmatch("[0-9a-f]{40}", rev), "Supply a full NF Core commit SHA")
    require(run("git", "branch", "--show-current", cwd=CORE, capture=True) == BRANCH, "Wrong Core branch")
    run("git", "merge-base", "--is-ancestor", HD4_BASE, rev, cwd=CORE)
    run("git", "merge-base", "--is-ancestor", rev, "HEAD", cwd=CORE)
    checkout = WORK / ("core" if rev == HD4_BASE else "core-" + rev)
    if not checkout.exists():
        run("git", "clone", "--local", "--no-checkout", CORE, checkout)
        run("git", "-c", "core.autocrlf=false", "checkout", "--detach", rev, cwd=checkout)
    for directory, expected in [(checkout, rev), (WORK / "libneko", NEKO)]:
        require(run("git", "rev-parse", "HEAD", cwd=directory, capture=True) == expected
                and not run("git", "status", "--porcelain", "--untracked-files=all", cwd=directory,
                            capture=True), f"Dirty or wrong checkout {directory}")
    source = checkout / "source"
    version = re.search(r"^sing-box-tag=v(.+)$", (source / "PROVENANCE.txt").read_text(), re.M)[1]
    flags = (source / "sing-box/release/LDFLAGS").read_text().strip()
    go = run("go", "env", "GOVERSION", capture=True)
    require(go == "go1.26.12", "Go 1.26.12 required")
    for name in ("gomobile", "gobind"):
        info = run("go", "version", "-m", BIN / f"{name}-matsuri.exe", capture=True)
        require("vcs.revision=" + MOBILE in info and "vcs.modified=true" not in info, "Unexpected gomobile")
    files = sorted((ROOT / "libcore").rglob("*.go"))
    digest = hashlib.sha256()
    for file in files:
        digest.update(file.relative_to(ROOT).as_posix().encode() + b"\0" + sha(file).encode())
    inputs = dict(rev=rev, libcore=digest.hexdigest(), tags=TAGS, api=29, abi=ABI,
                  go=go, ndk=sha(NDK / "source.properties"), gomobile=MOBILE, libneko=NEKO,
                  version=version, flags=flags, graph=sha(ROOT / "libcore/sync_gomod.sh"))
    return source, inputs


def sync(source):
    # Equivalent to libcore/sync_gomod.sh, confined to the ignored staging directory.
    LIB.mkdir(exist_ok=True)
    for file in LIB.rglob("*.go"):
        if not (ROOT / "libcore" / file.relative_to(LIB)).exists():
            file.unlink()
    for file in (ROOT / "libcore").rglob("*.go"):
        put(LIB / file.relative_to(ROOT / "libcore"), file.read_bytes())
    for name in ("go.mod", "go.sum"):
        shutil.copyfile(source / "sing-box" / name, LIB / name)
    replacements = {"github.com/sagernet/sing-box": source / "sing-box",
                    "github.com/matsuridayo/libneko": WORK / "libneko",
                    "github.com/metacubex/utls": source / "utls-lx",
                    "github.com/sagernet/wireguard-go": source / "wireguard-nf",
                    "github.com/sagernet/sing-tun": source / "sing-tun-nf",
                    "github.com/sagernet/cronet-go": source / "cronet-go-nf"}
    run("go", "mod", "edit", "-module=libcore", "-require=github.com/sagernet/sing-box@v1.0.0",
        "-require=github.com/matsuridayo/libneko@v1.0.0", "-require=github.com/ulikunitz/xz@v0.5.15",
        "-require=golang.org/x/mobile@v0.0.0-20231108233038-35478a0c49da",
        *(f"-replace={module}={directory}" for module, directory in replacements.items()), cwd=LIB)
    run("go", "mod", "tidy", cwd=LIB)
    run("go", "mod", "verify", cwd=LIB)
    for module, target in replacements.items():
        actual = run("go", "list", "-mod=readonly", "-m", "-f", "{{.Replace.Dir}}",
                     module, cwd=LIB, capture=True)
        require(Path(actual).resolve() == target.resolve(), "Module mismatch " + module)


def check_aar(path):
    with ZipFile(path) as aar:
        require(aar.testzip() is None and [n for n in aar.namelist() if n.endswith(".so")]
                == [f"jni/{ABI}/libgojni.so"], "Unexpected AAR contents")
        sdk = ET.fromstring(aar.read("AndroidManifest.xml")).find("uses-sdk")
        require(sdk.get("{http://schemas.android.com/apk/res/android}minSdkVersion") == "29", "Wrong API")
        put(TMP / "classes.jar", aar.read("classes.jar"))
        put(TMP / "libgojni.so", aar.read(f"jni/{ABI}/libgojni.so"))
    info = run("go", "version", "-m", TMP / "libgojni.so", capture=True)
    require(all(t in info for t in ("nf_hd3_vpn", "with_naive_outbound", "GOOS=android", "GOARCH=arm64"))
            and "nf_root_android_dns" not in info, "Unexpected VPN tags")
    run("javac", "-classpath", TMP / "classes.jar", "-d", TMP, "buildScript/test/NfCoreApiContract.java")


def publish(inputs):
    result = LIB / "libcore.aar"
    check_aar(result)
    digest = sha(result)
    put(AAR, result.read_bytes())
    put(AAR.parent / "nf-embedded-build-info.txt",
        f"source={inputs['rev']}\nversion={inputs['version']}\ntags={TAGS}\napi=29\n".encode())
    put(WORK / "aar.json", json.dumps(dict(inputs=inputs, sha256=digest), indent=2).encode())
    print("AAR SHA-256", digest)


def core(rev):
    source, inputs = sources(rev)
    state = WORK / "aar.json"
    saved = json.loads(state.read_text()) if state.exists() else {}
    if saved.get("inputs") == inputs:
        for path in (AAR, LIB / "libcore.aar"):
            if path.is_file() and sha(path) == saved["sha256"]:
                if path != AAR:
                    publish(inputs)
                print("Verified cached AAR", rev, saved["sha256"])
                return
    sync(source)
    focus(source)
    flags = f"-s -w -X github.com/sagernet/sing-box/constant.Version={inputs['version']} {inputs['flags']}"
    run(BIN / "gomobile-matsuri.exe", "bind", "-androidapi", "29", "-target=android/arm64",
        "-trimpath", "-ldflags=" + flags, "-tags=" + TAGS, ".", cwd=LIB, label="gomobile bind",
        env=dict(os.environ, ANDROID_NDK_HOME=str(NDK), ANDROID_NDK_ROOT=str(NDK), CGO_ENABLED="1"))
    publish(inputs)


def go_test(directory, files, tags=BASE_TAGS):
    name = files.split()[0]
    exe = BIN / "focus.exe"
    run("go", "test", "-c", "-mod=readonly", "-tags=" + tags, "-ldflags=-checklinkname=0",
        "-o", exe, *files.split(), cwd=directory, label="compile " + name)
    run(exe, "-test.v", "-test.timeout=1m", cwd=directory, label="test " + name)


def focus(source):
    go_test(LIB, "hd43_events.go hd43_events_test.go", BASE_TAGS + ",nf_hd3_vpn")
    go_test(source / "sing-box", "./common/hdvpn")
    go_test(source / "sing-box", "../support/testdata/firefox_wire_test.go")
    for group in ("dns_box.go dns_box_test.go selector_dns.go selector_dns_test.go",
                  "srs_download.go srs_download_test.go"):
        go_test(LIB, group, BASE_TAGS + ",nf_hd3_vpn")


def gradle(label, *tasks):
    run(ROOT / "gradlew.bat", "--build-cache", "--console=plain", "--max-workers=6",
        "-PpreviewArm64Only=true", "-PnativeNaive=true", f"-PappVersionCode={CODE}",
        *tasks, label=label)


def jvm(targeted):
    os.environ.update(HD41_CONTRACT=str(WORK / "contract"), NF_ROBOLECTRIC_MAVEN_REPO=str(WORK / "robolectric"),
                      XRAY_EXPORT_CHECK_REQUIRED="1", XRAY_LEGACY_BIN=str(WORK / "v25.3.6/xray.exe"),
                      XRAY_MODERN_BIN=str(WORK / "v26.10.31/xray.exe"))
    gradle("JVM compile", ":app:compilePreviewReleaseUnitTestJavaWithJavac")
    tests = []
    if targeted:
        for pattern in ("*MasqueHandshakeTest", "*HandshakeSocketTest", "*HandshakeUnderlayTest", "*HandshakeRoundTripTest", "*ProtonMasquePreparationTest", "*ProtonScreenStateTest",
                        "*ProtonParserTest", "*GeneratorLogPolicyTest", "*SubscriptionJsonParserTest",
                        "*AutoSelectTopologyPolicyTest", "*ProfileEditorPersistenceTest",
                        "*AutoSelectPersistenceTest", "*ManagedConfigValidationTest"):
            tests.extend(["--tests", pattern])
    try:
        gradle("JVM focused" if targeted else "JVM suite", ":app:testPreviewReleaseUnitTest", "--rerun", *tests)
    finally:
        results = APP / "build/test-results/testPreviewReleaseUnitTest"
        cases = [case for xml in results.glob("TEST-*.xml") for case in ET.parse(xml).iter("testcase")]
        failed = sum(c.find("failure") is not None or c.find("error") is not None for c in cases)
        skipped = sum(c.find("skipped") is not None for c in cases)
        print(f"JVM tests {len(cases)}, failures {failed}, skipped {skipped}")
    require(cases and not failed, "Missing or failed JVM tests")


def go_suite(source):
    focus(source)
    for group in ("network_refresh.go network_refresh_test.go", "log_redactor.go log_redactor_test.go",
                  "http_response_limit.go http_response_limit_test.go http_bounded_lifecycle.go "
                  "http_bounded_lifecycle_test.go http_subscription_redirect.go http_subscription_redirect_test.go"):
        go_test(LIB, group)
    sb = source / "sing-box"
    args = ["go", "test", "-mod=readonly", "-tags=" + BASE_TAGS, "-timeout=5m",
            "-ldflags=" + (sb / "release/LDFLAGS").read_text().strip()]
    run(*args, "-c", "-o", os.devnull, "./...", cwd=sb, label="Go NF compile")
    # The Android build host must never try to install a Windows packet driver.
    privileged = ("^TestIntegration(SpooferOpenClose|ConnInjectsThenForwardsRealCH|"
                  "SpooferInjectThenWrite|TamperedCacheRepaired|OpenSendOnly|CloseTwice|"
                  "RecvAbortsOnClose|ConcurrentOpen)$")
    print("Excluding eight Windows driver integration tests requiring SCM privileges", flush=True)
    run(*args, "-count=1", "-skip", privileged, "./...", cwd=sb, label="Go NF unit suite")


def signing():
    # Release builds must use the stock Gradle signing config, or remain unsigned.
    keys = ("KEYSTORE_PASS", "ALIAS_PASS")
    properties = ROOT / "local.properties"
    require(not os.getenv("LOCAL_PROPERTIES") and
            (not properties.exists() or not re.search(rb"(?m)^\s*(KEYSTORE_PASS|ALIAS_NAME|ALIAS_PASS)\b",
                                                       properties.read_bytes())),
            "For HD4 supply signing passwords only through the process environment")
    if not any(os.getenv(key) for key in keys):
        return False
    require(all(os.getenv(key) for key in keys), "Incomplete release credentials")
    os.environ["ALIAS_NAME"] = "vladbox"
    key = run("keytool", "-J-Duser.language=en", "-list", "-v", "-keystore", ROOT / "release.keystore",
              "-alias", "vladbox", "-storepass:env", "KEYSTORE_PASS", capture=True)
    digest = re.search(r"SHA256:\s*([a-fA-F0-9:]+)", key)
    require(digest and digest[1].replace(":", "").lower() == CERT, "Wrong release certificate")
    return True


def build():
    signed = signing()
    gradle("assemble Preview", ":app:assemblePreviewRelease")
    meta = json.loads((OUT / "output-metadata.json").read_text())
    element, = meta["elements"]
    apk = OUT / element["outputFile"]
    check_payload(apk)
    if signed:
        verify(apk)
    else:
        require("unsigned" in apk.name, "Expected unsigned output")
        print("UNSIGNED. Installation disabled.")
    print(apk)
    return apk if signed else None


def posix():
    helper = ROOT / "tools/hd4/posix"
    run("go", "build", "-o", BIN / "jinit", helper / "init.go", cwd=WORK,
        env=dict(os.environ, GOOS="linux", GOARCH="amd64"), label="compile POSIX runner")
    run(sys.executable, "-B", helper / "ramdisk.py", cwd=WORK, label="JVM POSIX including VM startup")


def status():
    for path in (ROOT, CORE):
        print(path, run("git", "branch", "--show-current", cwd=path, capture=True),
              run("git", "rev-parse", "HEAD", cwd=path, capture=True),
              "modified" if run("git", "status", "--porcelain", cwd=path, capture=True) else "clean")
    state = json.loads((WORK / "aar.json").read_text())
    print("Embedded", state["inputs"]["rev"], state["inputs"]["tags"])
    require(sha(AAR) == state["sha256"], "Cached AAR digest mismatch")
    print("AAR SHA-256", state["sha256"])


def signed_preview():
    sha_hub = run("git", "rev-parse", "HEAD", capture=True)
    require(not run("git", "status", "--porcelain", capture=True), "Commit or save local work first")
    remote = "https://github.com/" + preview.REPO + ".git"
    require(run("git", "remote", "get-url", "origin", capture=True) == remote, "Wrong Hub remote")
    require(run("git", "ls-remote", remote, "refs/heads/" + BRANCH, capture=True).split()[0] == sha_hub,
            "Push the tested revision to the experiment branch first")
    gh = shutil.which("gh")
    require(gh, "Install GitHub CLI or place gh.exe in .hd4/bin")

    def validate(apk):
        verify(apk)
        check_package(apk, None)
        with ZipFile(apk) as z:
            for lib in (*HELPERS, "libsingbox.so", "libgojni.so"):
                require(z.getinfo(f"lib/{ABI}/{lib}").file_size > 0, "Missing native code")
            put(TMP / "preview-gojni.so", z.read(f"lib/{ABI}/libgojni.so"))
        info = run("go", "version", "-m", TMP / "preview-gojni.so", capture=True)
        require("nf_hd3_vpn" in info and "nf_root_android_dns" not in info, "Wrong Preview core")
        print("APK SHA-256", sha(apk))
    # Local-only scripts and documentation do not trigger an integration build.
    # Fall back only across these exact paths and never across an app or CI change.
    inputs = [".", ":(exclude)tools/hd4/**", ":(exclude)docs/hd4/**", ":(exclude)hd4.ps1",
              ":(exclude).github/workflows/hd4-embedded.yml"]
    base = run("git", "log", "-1", "--first-parent", "--format=%H", "--", *inputs, capture=True)
    if base and base != sha_hub:
        run("git", "diff", "--quiet", base, sha_hub, "--", *inputs)
        api = preview.client(gh)
        # A single push can include both an app commit and a later tooling tip.
        # Only an ancestor with identical build inputs can supply the APK.
        lineage = run("git", "rev-list", "--first-parent", f"{base}..{sha_hub}", capture=True).splitlines()
        sha_hub = preview.source_revision(api, BRANCH, lineage + [base])
        run("git", "diff", "--quiet", sha_hub, "HEAD", "--", *inputs)
    print("Preview source", sha_hub, flush=True)
    return preview.preview(gh, BRANCH, sha_hub, WORK / "Preview", validate)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["storage", "clean", "prune", "doctor", "status", "test", "build-core", "preview", "inspect", "references", "stage", "core", "focus", "go", "jvm", "jvm-posix",
                                          "build", "verify", "devices", "install", "logs"])
    parser.add_argument("--core-rev", default=HD4)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--serial")
    parser.add_argument("--dry-run", action="store_true", help="List cleanup candidates without deleting")
    args = parser.parse_args()
    if args.dry_run and args.action not in ("storage", "clean", "prune"):
        parser.error("--dry-run only applies to storage commands")
    WORK.mkdir(exist_ok=True)
    hd = sys.modules[__name__]
    if args.action == "storage":
        setup()
        return storage.manage(hd, "storage")
    with storage.exclusive(WORK):
        setup()
        if args.action in ("clean", "prune"):
            return storage.manage(hd, args.action, args.dry_run)
        built = execute(args)
        if args.action in ("preview", "build", "core", "build-core"):
            try:
                storage.manage(hd, "prune", built=built if args.action == "build" else None)
            except (OSError, ValueError, subprocess.SubprocessError, KeyError) as error:
                print(f"Build succeeded. Retention incomplete: {error}", file=sys.stderr)


def execute(args):
    action = args.action
    if action == "doctor":
        doctor()
    elif action == "status":
        status()
    elif action == "preview":
        return signed_preview()
    elif action == "jvm-posix":
        posix()
    elif action == "references":
        for name in REFS:
            reference(name)
    elif action == "stage":
        stage()
    elif action == "devices":
        run("adb", "devices", "-l")
    elif action in ("install", "inspect", "logs", "verify"):
        apk = args.apk.resolve() if args.apk else None
        require(action in ("logs", "inspect") or apk, "--apk required")
        if action == "verify":
            verify(apk)
        else:
            adb(action, args.serial, apk)
    else:
        core(args.core_rev)
        if action == "test":
            stage()
            run(sys.executable, "-B", ROOT / "tools/hd4/test_local.py", label="Local scripts")
            run(sys.executable, "-B", ROOT / "tools/hd4/test_storage.py", label="Storage suite")
            started = time.time()
            try:
                jvm(False)
            except subprocess.CalledProcessError as e:
                if ":app:testPreviewReleaseUnitTest" not in e.cmd:
                    raise
                results = APP / "build/test-results/testPreviewReleaseUnitTest"
                reports = list(results.glob("TEST-*.xml"))
                require(reports and all(p.stat().st_mtime >= started - 2 for p in reports),
                        "Missing or stale JVM reports")
                posix()
            go_suite(sources(args.core_rev)[0])
        elif action == "go":
            go_suite(sources(args.core_rev)[0])
        elif action in ("focus", "jvm", "build"):
            stage()
            if action == "build":
                return build()
            else:
                jvm(action == "focus")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f"HD4: {error}")

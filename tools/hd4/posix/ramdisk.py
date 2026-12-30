from pathlib import Path
import gzip, hashlib, subprocess, tarfile, zipfile, io, itertools, re
from xml.etree import ElementTree as ET

import os

# Re-run Gradle's failed JUnit methods in a disposable Linux initramfs.
# Classes and classpath are from the local build. Only /tmp is writable to JUnit.
source = Path(__file__).resolve().parent
work = Path.cwd().resolve()
if work != source.parents[2] / ".hd4":
    raise ValueError("Use hd4.ps1 jvm-posix")
root = work.parent
buf = io.BytesIO()
seq = itertools.count(1)
names = set()

def entry(name, mode, data=b"", dev=(0, 0)):
    if name in names:
        return
    names.add(name)
    if "/" in name:
        entry(name.rsplit("/",1)[0], 0o40755)
    name = name.encode() + b"\x00"
    buf.write(b"070701" + b"".join(f"{n:08x}".encode() for n in
              (next(seq), mode, 0, 0, 1, 0, len(data), 0, 0, *dev, len(name), 0)))
    for part in (name, data):
        buf.write(part)
        buf.write(b"\0" * (-buf.tell() % 4))

for d in ("dev", "proc", "tmp", "sys", "etc"):
    entry(d, 0o40755)
for name, dev in {"console": (5,1), "null": (1,3), "urandom": (1,9), "random": (1,8), "zero": (1,5)}.items():
    entry("dev/"+name, 0o20666, dev=dev)
entry("etc/passwd", 0o100644, b"nobody:x:65534:65534:nobody:/tmp:/bin/false\n")
entry("etc/hosts", 0o100644, b"127.0.0.1 localhost\n")
entry("init", 0o100755, Path("bin/jinit").read_bytes())
for archive, digest in {
    "linux": "b1382140c8e6c1b83d2aa7a1e2f1ea96d049110e9e75f79ea64af63ec0fa5a53",
    "jre-linux": "99fabb8e2517861fbbf1fc26103ee62240ec693340c4c7a812f7043e82acb203",
    "libgcc": "fa47fc50c5b1e8d99a4419203b64042d8c022e2d51d53c3770e3931a0ee68c16",
    "libstdc++": "f4929ec367086be137ccf13149faae1675e3a6d5affaa9ed3bb21d8202c3f37f",
}.items():
    tarpath = work / "downloads" / (archive + ".tar.gz")
    if hashlib.sha256(tarpath.read_bytes()).hexdigest() != digest:
        raise ValueError(archive)
    with tarfile.open(tarpath, "r:gz", ignore_zeros=True) as tar:
        for obj in tar:
            name = obj.name.removeprefix("./")
            if archive == "jre-linux":
                name = "jre/" + name.partition("/")[2]
            elif not name.startswith(("lib/ld-musl", "lib/libc.musl", "usr/lib/libgcc", "usr/lib/libstdc++", "usr/lib/libz.so")):
                continue
            if obj.isfile():
                entry(name, 0o100755, tar.extractfile(obj).read())
            if obj.issym():
                entry(name, 0o120777, obj.linkname.encode())

cf = max((p for p in (work / "gradle/.tmp").glob("gradle-worker-classpath*")
          if "previewReleaseUnitTest" in p.read_text()), key=lambda p:p.stat().st_mtime)
jars = [Path(p) for p in cf.read_text().splitlines()[1].split(";")]
tests = []
for xml in (root / "app/build/test-results/testPreviewReleaseUnitTest").glob("TEST-*.xml"):
    for case in ET.parse(xml).iter("testcase"):
        if case.find("failure") is not None or case.find("error") is not None:
            tests.append(case.get("classname")+"#"+case.get("name"))
if not tests:
    raise ValueError("Missing failed tests")
posix_groups = {"BootInputRevisionTest", "UserSelectionTrafficTest", "SrsFileTransactionTest",
                "SrsRevisionFenceTest", "SubscriptionIdentityPathsTest", "SubscriptionTopologyTest",
                "AutoSelectStagedImportTest"}
if any(t.split("#")[0].split(".")[-1] not in posix_groups for t in tests):
    raise ValueError("Unexpected JVM failure. Inspect the Windows test report.")
entry("tests", 0o100644, "\n".join(tests).encode())
for p in jars:
    if p.name == "previewReleaseUnitTest" and p.is_dir():
        classes = io.BytesIO()
        with zipfile.ZipFile(classes, "w", zipfile.ZIP_DEFLATED) as jar:
            for item in p.rglob("*.class"):
                jar.write(item, item.relative_to(p).as_posix())
        entry("cp/tests.jar", 0o100644, classes.getvalue())
    if not p.name.endswith(".jar") or not re.match(r"(jetified-)?(classes\.jar|android\.jar|junit-4\.13|hamcrest-|kotlin-|kotlinx-coroutines|kryo-|gson-|json-|objenesis-|minlog-|snakeyaml-|reflectasm-|okio-|okhttp-|libcore-|annotation-|re2j-|room-)", p.name):
        continue
    entry("cp/"+p.name, 0o100644, p.read_bytes())
subprocess.run(["javac", "-cp", ";".join(str(p) for p in jars if "junit-4.13" in p.name), "-d", str(work), str(source / "Retry.java")], check=True)
entry("cp/Retry.class", 0o100644, Path("Retry.class").read_bytes())
entry("TRAILER!!!", 0)
Path("junit.cpio.gz").write_bytes(gzip.compress(buf.getvalue(),1))
print(len(tests), "POSIX JVM checks", flush=True)
log = work / "junit-posix.log"
with log.open("wb") as out:
    subprocess.run([work / "sdk/emulator/emulator.exe", "-avd", "hd4check", "-read-only",
                    "-ramdisk", work / "junit.cpio.gz", "-show-kernel", "-no-window", "-no-audio",
                    "-no-snapshot", "-no-boot-anim", "-gpu", "swiftshader", "-camera-back", "none",
                    "-camera-front", "none", "-no-metrics", "-cores", "2", "-memory", "2560"],
                   stdout=out, stderr=subprocess.STDOUT, check=True, timeout=360,
                   env=dict(os.environ, ANDROID_AVD_HOME=str(work / "avds"),
                            ANDROID_EMULATOR_HOME=str(work / "android")))
output = log.read_text(errors="replace")
if (set(re.findall(r"^PASSED (\S+)", output, re.M)) != set(tests)
        or f"JUNIT_TOTAL {len(tests)} FAILED 0" not in output
        or not re.search(r"HD4_JUNIT elapsed=\S+ result=<nil>", output)):
    raise SystemExit(f"POSIX verification failed. Inspect {log}")
print(f"Passed {len(tests)} POSIX checks. Windows results remain in the Gradle report.")

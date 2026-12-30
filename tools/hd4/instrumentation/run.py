"""Run Android instrumentation only in a disposable AVD, never in the Hub UID."""
import os
import re
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

SRC = Path(__file__).resolve().parent
ROOT = SRC.parents[2]
SDK = Path(os.environ["ANDROID_HOME"])
BT = SDK / "build-tools/35.0.1"
JAR = SDK / "platforms/android-35/android.jar"
SOCKET = ROOT / "app/src/main/java/com/niefigger/hub/bg/HandshakeSocket.java"


def run(*args):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE).stdout.strip()


def main(serial):
    def adb(*args):
        return run("adb", "-s", serial, *args)

    if not re.fullmatch(r"emulator-[0-9]+", serial) or adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Requires a disposable emulator")
    ext = ".bat" if os.name == "nt" else ""
    with tempfile.TemporaryDirectory(prefix="hd42-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        classes.mkdir()
        apk = work / "instrument.apk"
        key = work / "instrument.jks"
        started = time.monotonic()
        run("javac", "--release", "11", "-classpath", JAR, "-d", classes, SOCKET, SRC / "SocketTest.java")
        run(BT / ("d8" + ext), "--min-api", "29", "--lib", JAR, "--output", work, *classes.rglob("*.class"))
        run(BT / "aapt2", "link", "-o", apk, "-I", JAR, "--manifest", SRC / "AndroidManifest.xml")
        with zipfile.ZipFile(apk, "a") as package:
            package.write(work / "classes.dex", "classes.dex")
        print(f"Instrumentation compile {time.monotonic()-started:.3f}s")
        # Separate throwaway package and key. No access to Hub or its signing inputs.
        run("keytool", "-genkeypair", "-keystore", key, "-alias", "test", "-keyalg", "RSA",
            "-validity", "1", "-dname", "CN=HD42-AVD", "-storepass", "android", "-keypass", "android")
        run(BT / ("apksigner" + ext), "sign", "--ks", key, "--ks-pass", "pass:android", apk)
        if "Success" not in adb("install", apk):
            raise RuntimeError("Installation failed")
        try:
            started = time.monotonic()
            report = adb("shell", "am", "instrument", "-w", "org.nf.hd42/.SocketTest")
            print(f"Instrumentation tests {time.monotonic()-started:.3f}s", report)
            if "HD42=PASS checks=" not in report or "INSTRUMENTATION_CODE: -1" not in report:
                raise RuntimeError("Android socket test failed")
        finally:
            adb("uninstall", "org.nf.hd42")


if __name__ == "__main__":
    main(sys.argv[1])

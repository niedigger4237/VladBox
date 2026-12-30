"""All deletion tests run exclusively against empty, disposable fixtures."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import local
import storage as s


class StorageTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name) / "VladBox-HD4"
        core = root.parent / "NieFigger-Core-HD4"
        core.mkdir()
        self.work = root / ".hd4"
        self.work.mkdir(parents=True)
        self.hd = SimpleNamespace(ROOT=root, CORE=core, WORK=self.work, REFS={},
                                  OUT=root / "app/build/outputs/apk/preview/release",
                                  AAR=root / "app/libs/libcore.aar", sha=local.sha,
                                  run=lambda *a, **kw: "", verify=self.verify,
                                  reference=lambda _: self.file("HD4/" + s.APK, b"signed fallback"))
        guard = patch.object(s, "external_build", return_value=False)
        self.guard = guard.start()
        self.addCleanup(guard.stop)

    @staticmethod
    def verify(apk, *args):
        if not apk.read_bytes().startswith(b"signed "):
            raise ValueError("wrong signer")

    def file(self, rel, data=b"generated"):
        p = self.work / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)
        return p

    def manage(self, action="prune", dry=False):
        with redirect_stdout(io.StringIO()) as output:
            s.manage(self.hd, action, dry)
        return output.getvalue()

    def test_rotation_verifies_before_counting_and_preserves_rollback(self):
        files = [self.file(f"Preview/{i:040x}/{s.APK}", f"signed {i}".encode()) for i in range(5)]
        for i, f in enumerate(files):
            os.utime(f, (100 + i, 100 + i))
        invalid = self.file(f"Preview/{7:040x}/{s.APK}", b"unsigned")
        self.assertIn("Candidates 2", self.manage("storage"))
        self.manage(dry=True)
        self.assertTrue(all(f.exists() for f in files))
        self.manage()
        self.assertEqual([f.exists() for f in files], [False, False, True, True, True])
        self.assertTrue(invalid.exists())
        rollback = self.work / "rollback" / s.APK
        self.assertEqual(rollback.read_bytes(), b"signed 3")
        self.file(f"Preview/{8:040x}/{s.APK}", b"signed 8")
        self.manage()
        self.assertEqual(rollback.read_bytes(), b"signed 3")
        self.assertEqual(len(s.signed(self.hd)), 3)

    def test_invalid_rollback_prevents_deletion(self):
        self.file("rollback/" + s.APK, b"invalid")
        old = self.file("bin/focus.exe")
        with self.assertRaises(ValueError):
            self.manage()
        self.assertTrue(old.exists())

    def test_logs_only_after_thirty_days_and_closed_cases(self):
        files = [self.file(n) for n in ["hub-20260101-010101.log", "traces/live/events.log",
                 "traces/done/events.log", "traces/done/CLOSED", "traces/pinned/events.log",
                 "traces/pinned/CLOSED", "traces/reopened/events.log", "traces/reopened/CLOSED",
                 "test42.log", "hub-20260101-010102.log"]]
        for f in files[:-1]:
            os.utime(f, (1, time.time() - 31 * s.DAY))
        self.file("traces/pinned/.keep")
        self.file("traces/reopened/OPEN")
        self.file("test42.log.keep")
        self.manage()
        self.assertEqual([i for i,f in enumerate(files) if not f.exists()], [0, 2])

    def test_archive_requires_verified_identical_install(self):
        a = self.file("downloads/emulator.zip")
        with ZipFile(a, "w") as z:
            z.writestr("emulator/bin/test", b"abc")
        self.file("sdk/emulator/bin/test", b"abd")
        self.manage("clean")
        self.assertTrue(a.exists())
        installed = self.file("sdk/emulator/bin/test", b"abc")
        self.manage("clean")
        self.assertFalse(a.exists())
        self.assertEqual(installed.read_bytes(), b"abc")

    def test_clean_never_deletes_its_inputs_or_current_apk(self):
        protected = [self.file(n) for n in ["go/pkg/mod/a", "gradle/caches/test", "jdk/bin/java",
            "sdk/ndk/test", "tmp/libgojni.so", "libcore/libcore.aar", "core/.git/config",
            "core/source/a.go", "downloads/jre-linux.tar.gz", "downloads/unknown.zip",
            "Preview/release.keystore", "bin/key.jks", "tmp/user.json", "traces/active/profile.conf"]]
        tracked = self.file("bin/focus.exe")
        self.hd.run = lambda *a, **kw: ".hd4/bin/focus.exe\0"
        self.hd.OUT.mkdir(parents=True)
        latest = self.hd.OUT / s.APK.replace(".apk", "-unsigned.apk")
        old = self.hd.OUT / latest.name.replace("arm64-v8a", "x86_64")
        latest.write_bytes(b"latest")
        old.write_bytes(b"old")
        (self.hd.OUT / "output-metadata.json").write_text(json.dumps({"elements":[{"outputFile":latest.name}]}))
        tmp = self.file("tmp/classes.jar")
        self.manage("clean")
        self.assertFalse(tmp.exists() or old.exists())
        self.assertTrue(all(f.exists() for f in protected + [tracked, latest]))

    def test_only_inactive_core_cache_when_current_aar_is_verified(self):
        h = self.hd
        h.AAR.parent.mkdir(parents=True)
        h.AAR.write_bytes(b"current")
        rev = "a" * 40
        self.file("aar.json", json.dumps({"inputs":{"rev":rev}, "sha256":h.sha(h.AAR)}).encode())
        current = self.file(f"core-cache/{rev}/libcore.aar")
        old = self.file(f"core-cache/{'b'*40}/libcore.aar")
        other = self.file(h.CORE / ".hd4/core-cache" / ("c"*40) / "core.test.exe")
        src = self.file(f"core-cache/{'b'*40}/source.go")
        h.AAR.write_bytes(b"pending build")
        self.manage()
        self.assertTrue(old.exists() and other.exists())
        h.AAR.write_bytes(b"current")
        self.manage()
        self.assertTrue(h.AAR.exists() and current.exists() and src.exists())
        self.assertFalse(old.exists() or other.exists())

    def test_lock_and_active_process_block_cleanup(self):
        f = self.file("bin/focus.exe")
        with s.exclusive(self.work):
            with self.assertRaises(ValueError), s.exclusive(self.work):
                self.fail()
        with s.exclusive(self.work):
            self.guard.return_value = True
            with self.assertRaises(ValueError):
                self.manage("clean")
        self.assertTrue(f.exists())

    def test_links_and_path_escapes(self):
        victim = self.file("private/config")
        candidate = self.work / "junit.cpio.gz"
        os.link(victim, candidate)
        self.assertFalse(s.safe(self.work, self.work / "private/../private/config"))
        self.assertFalse(s.safe(self.work, self.hd.CORE))
        self.manage("clean")
        self.assertTrue(victim.exists() and candidate.exists())


if __name__ == "__main__":
    unittest.main()

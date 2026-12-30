"""Offline checks of the HD4 script. No signing keys or Android devices needed."""
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import local


class LocalPreviewTests(unittest.TestCase):
    def test_missing_or_partial_credentials(self):
        with patch.dict(os.environ, {}, clear=True):
            self.assertFalse(local.signing())
            os.environ["ALIAS_PASS"] = "fixture"
            with self.assertRaises(ValueError):
                local.signing()

    def test_install_requires_expected_certificate_and_explicit_device(self):
        with patch.object(local, "run", return_value="device") as command:
            with self.assertRaises(ValueError):
                local.adb("install", None, Path("example.apk"))
            command.assert_not_called()
            command.side_effect = ["device", "package: name='com.niefigger.hub' versionCode='1100' "
                                    "versionName='1.1'\nnative-code: 'arm64-v8a'",
                                   "Number of signers: 1\nSigner #1 certificate SHA-256 digest: " + "0" * 64]
            with self.assertRaisesRegex(ValueError, "certificate"):
                local.adb("install", "fixture", Path("example.apk"))
            self.assertTrue(all("install" not in call.args for call in command.call_args_list))

    def test_cache_checks_input_identity_and_file_digest(self):
        with tempfile.TemporaryDirectory() as temp:
            work = Path(temp)
            aar = work / "libcore.aar"
            aar.write_bytes(b"fixture")
            state = work / "aar.json"
            state.write_text(local.json.dumps({"inputs": {"rev": "v1"}, "sha256": local.sha(aar)}))
            with (patch.object(local, "WORK", work), patch.object(local, "AAR", aar),
                  patch.object(local, "LIB", work), patch.object(local, "sources") as sources,
                  patch.object(local, "sync", side_effect=ValueError("cache miss")) as sync):
                sources.return_value = work, {"rev": "v1"}
                local.core("v1")
                sync.assert_not_called()
                sources.return_value = work, {"rev": "v2"}
                with self.assertRaisesRegex(ValueError, "cache miss"):
                    local.core("v2")
                sources.return_value = work, {"rev": "v1"}
                aar.write_bytes(b"changed")
                with self.assertRaisesRegex(ValueError, "cache miss"):
                    local.core("v1")


if __name__ == "__main__":
    unittest.main()

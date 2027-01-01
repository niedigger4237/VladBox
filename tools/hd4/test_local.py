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

    def test_preview_matches_the_multi_commit_push_tip(self):
        local_tip, push_tip, app = ("a"*40, "b"*40, "c"*40)
        def api(path):
            sha = path.split("head_sha=")[1]
            return {"workflow_runs": [{"head_branch": "other" if sha == local_tip else local.BRANCH,
                                       "head_sha": sha}]}
        self.assertEqual(push_tip, local.preview.source_revision(api, local.BRANCH, [local_tip, push_tip, app]))
        with self.assertRaises(ValueError):
            local.preview.source_revision(api, local.BRANCH, [local_tip])

    def test_download_requires_trusted_successful_push(self):
        run = dict(event="push", head_sha="a" * 40, head_branch=local.BRANCH, status="completed",
                   conclusion="success", head_repository={"full_name": local.preview.REPO},
                   path=".github/workflows/final-integration.yml")

        def accepted(**changes):
            return local.preview.trusted(dict(run, **changes), local.BRANCH, "a" * 40)

        self.assertTrue(accepted())
        self.assertFalse(accepted(head_branch="main"))
        self.assertFalse(accepted(head_sha="b" * 40))
        self.assertFalse(accepted(path=".github/workflows/release.yml"))
        self.assertFalse(accepted(head_repository={"full_name": "other/fork"}))
        self.assertFalse(accepted(conclusion="failure"))
        self.assertFalse(accepted(event="pull_request"))

    def test_multiuser_uid_is_scoped_and_never_guessed(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(local, "WORK", Path(tmp)):
            for user, ids, allowed in [("0", "10845", True), ("10", "1010845", True),
                                       ("0", "10845,1010845", False), ("0", "1010845", False)]:
                with patch.object(local, "run", side_effect=[
                    "device", user, "package:com.niefigger.hub uid:" + ids, "",
                ]) as command:
                    if allowed:
                        local.adb("logs", "fixture", None)
                    else:
                        with self.assertRaisesRegex(ValueError, "UID"):
                            local.adb("logs", "fixture", None)
                    self.assertEqual(("--user", user, local.PACKAGE), command.call_args_list[2].args[-3:])

    def test_hd43_logcat_drops_free_text(self):
        event = "HD43 path=DIRECT phase=FINISH gen=1 sent=2 data=2 recv=2 wrong=0 late=0 input=2 queued=2 rejected=0 accepted=2 keep=0 allow=2 stack=2 stack_err=0 fault=NONE close=NONE"
        dns = "HD43 dns=DIRECT1 op=READ writes=2 reads=0 check=NONE io=EOF context=DEADLINE ms=14683"
        for control in ("AWG handshake: session established", "MASQUE H2 setup failed after 0s stage=tcp error=failed"):
            self.assertEqual(local.safe_log("tag " + control), control)
            self.assertFalse(local.safe_log(control + " extra"))
        bad = [event + " extra", event.replace("DIRECT", "PRIVATE"), dns.replace("READ", "BAD")]
        self.assertEqual(local.safe_log("\n".join(["prefix " + event, dns] + bad)), event + "\n" + dns)

    def test_hd5_filtered(self):
        event = "HD5 stage=DIRECT_ACTIVE ms=3 total_ms=500 attempt=1 reason=OK helper=RELEASED main=VERIFIED via_tx=17 via_rx=10 direct_tx=11 direct_rx=8 max_rx=1200"
        self.assertEqual(local.safe_log("\n".join(["ignored " + event, event + " extra",
            event.replace("reason=OK", "reason=SECRET"), "HD5 stage=UNKNOWN"])), event)

    def test_hd531_events(self):
        for event in [
            "HD5 stage=H3_AUTHENTICATED ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 disable_active_migration=true cid_limit=8 max_udp=1452 max_dgram=65535 idle_ms=30000 version=1 datagrams=true",
            "HD5 stage=MIGRATION_BEGIN ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 socket=CONNECTED network=STABLE transport=NEW",
            "HD5 stage=ADD_PATH_FAILED ms=0 total_ms=100 attempt=1 reason=PEER_MIGRATION_DISABLED helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 transport=NEW",
            "HD5 stage=TEMPORARY_H2_CLEANUP ms=0 total_ms=100 attempt=1 reason=ABORTED helper=RELEASED main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0",
            "HD5 stage=ADD_PATH_OK ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 transport=READY",
        ]:
            self.assertEqual(local.safe_log("tag " + event), event)
            self.assertEqual(local.safe_log(event + " token=secret"), "")
        self.assertEqual(local.safe_log(event.replace("transport=READY", "transport=private")), "")

    def test_hd532_peer_policy(self):
        auth = "HD5 stage=H3_AUTHENTICATED ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 disable_active_migration=true cid_limit=8 max_udp=1452 max_dgram=65535 idle_ms=30000 version=1 datagrams=true"
        blocked = "HD5 stage=MIGRATION_BLOCKED ms=0 total_ms=100 attempt=1 reason=PEER_MIGRATION_DISABLED helper=H2 main=QUIC via_tx=7 via_rx=5 direct_tx=0 direct_rx=0 max_rx=0"
        self.assertEqual(local.safe_log(blocked), blocked)
        for flag in ("true", "false", "UNKNOWN"):
            row = auth + " preferred_address=" + flag
            self.assertEqual(local.safe_log(row), row)
        for value in ("192.0.2.1", "secret", "true cid=1", "false preferred_address=true"):
            self.assertEqual(local.safe_log(auth + " preferred_address=" + value), "")

    def test_logcat_is_allowlisted(self):
        lines = ["token HD3 stage=FAILED stage_ms=1 total_ms=2", "private_key=secret",
                 "HD3 stage=FAILED stage_ms=1 token", "FAILURE code=HD_DNS"]
        self.assertEqual(local.safe_log("\n".join(lines)),
                         "HD3 stage=FAILED stage_ms=1 total_ms=2\nFAILURE code=HD_DNS")

    def test_socket_events_use_closed_vocabulary(self):
        allowed = "HD3 socket=BIND result=IO errno=13"
        self.assertEqual(allowed, local.safe_log("\n".join([
            "W HubHD3: " + allowed, allowed + " secret",
            allowed.replace("BIND", "PRIVATE"), allowed.replace("IO", "raw"),
            allowed + "000", "HD3 socket=READY result=OK errno=0 device"
        ])))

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

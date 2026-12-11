#!/usr/bin/env python3
import pathlib
import subprocess
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "release"))
from version_code import declared_code, distribution_code, parse_code


class VersionCodeTest(unittest.TestCase):
    def test_metadata_uses_literal_code_and_bounds(self):
        self.assertEqual(declared_code("VERSION_CODE=1016\n"), 1016)
        self.assertEqual(
            declared_code("PRE_VERSION_CODE=1016\nVERSION_CODE=100\n", allow_legacy=True), 1016
        )
        for bad in ("0", "-1", "01016", "2100000001", "1;2", "not a number"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                parse_code(bad)
        with self.assertRaises(ValueError):
            declared_code("VERSION_CODE=1016\nVERSION_CODE=1017\n")

    def test_shared_code_and_downgrade_fences(self):
        def run(head="current", code=1017, release=False, override="0", shallow="false", ancestry=0):
            responses = {
                ("rev-parse", "--is-shallow-repository"): shallow,
                ("rev-parse", "--verify", "origin/main"): "current",
                ("rev-parse", "HEAD"): head,
                ("log", "--first-parent", "--format=%H", "current", "--", "hub.properties"): "current\nold",
                ("show", "current:hub.properties"): f"VERSION_CODE={code}\n",
                ("show", "old:hub.properties"): "VERSION_CODE=1017\n",
            }
            def git(*args):
                if args == ("merge-base", "--is-ancestor", "current", head):
                    if ancestry:
                        raise subprocess.CalledProcessError(ancestry, args)
                    return ""
                return responses[args]

            with patch("version_code.git", side_effect=git):
                return distribution_code("origin/main", release=release, test_code=override)

        self.assertEqual(run(head="topic"), 1017)
        self.assertEqual(run(), 1017)
        self.assertEqual(run(release=True, override="1017"), 1017)
        for head in ("ancestor", "divergent"):
            with self.subTest(head=head), self.assertRaisesRegex(ValueError, "Preview source"):
                run(head=head, ancestry=1)
        with self.assertRaises(subprocess.CalledProcessError):
            run(head="broken-history", ancestry=128)
        for args in (
            {"release": True, "head": "stale"}, {"code": 1016},
            {"release": True, "override": "1016"}, {"release": True, "override": "1018"},
            {"shallow": "true"},
        ):
            with self.subTest(args=args), self.assertRaises(ValueError):
                run(**args)


if __name__ == "__main__":
    unittest.main()

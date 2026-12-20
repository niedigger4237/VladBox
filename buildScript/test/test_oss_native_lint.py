#!/usr/bin/env python3
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from verify_oss_native_lint import evaluate


class GateTest(unittest.TestCase):
    def run_case(self, actual, *, rc=1, task=":app:lintOssDebug", ledger_id="Overdraw", count=None):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            policy = root / "policy.json"
            item = dict(id=ledger_id, path="app/F.kt", message="known", source="if (old)")
            policy.write_text(json.dumps(dict(schema=1, reasons={ledger_id:"reviewed"}, issues=[item])))
            xml = ET.Element("issues")
            for issue_id, message, source in actual:
                issue = ET.SubElement(xml, "issue", id=issue_id, severity="Error",
                                      message=message, errorLine1=source)
                ET.SubElement(issue, "location", file=str(root / "app/F.kt"))
            report = root / "lint.xml"
            ET.ElementTree(xml).write(report)
            log = root / "lint.log"
            errors = len(actual) if count is None else count
            log.write_text(f"Execution failed for task '{task}'.\nLint found errors in the project; aborting build.\nLint found {errors} errors, 0 warnings.")
            with contextlib.redirect_stdout(io.StringIO()):
                return evaluate(report, log, rc, root, policy)

    def test_exact_debt(self):
        self.assertTrue(self.run_case([("Overdraw", "known", "if (old)")]))

    def test_new_or_changed_finding(self):
        for item in [("MissingPermission", "known", "if (old)"),
                     ("Overdraw", "new", "if (old)"),
                     ("Overdraw", "known", "if (different)")]:
            self.assertFalse(self.run_case([item]))

    def test_duplicate_is_new(self):
        self.assertFalse(self.run_case([("Overdraw", "known", "if (old)")] * 2))

    def test_other_gradle_failure(self):
        with self.assertRaises(ValueError):
            self.run_case([("Overdraw", "known", "if (old)")], task=":app:compileOssDebugKotlin")

    def test_error_count_mismatch(self):
        with self.assertRaises(ValueError):
            self.run_case([("Overdraw", "known", "if (old)")], count=2)

    def test_forbidden_debt(self):
        for issue in ("MissingPermission", "ObsoleteSdkInt"):
            with self.subTest(issue=issue), self.assertRaises(ValueError):
                self.run_case([(issue, "known", "if (old)")], ledger_id=issue)

    def test_clean(self):
        self.assertTrue(self.run_case([], rc=0))


if __name__ == "__main__":
    unittest.main()

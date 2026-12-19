#!/usr/bin/env python3
"""S16 resource and scoped debt regressions, using the pre-S16A/B Git reference."""
import collections
import json
from pathlib import Path
import re
import struct
import subprocess
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
PREVIOUS = "9cda4cc0cf2da347223363515bbd36f937bf9b86"
RES = "app/src/main/res/"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def original(path):
    return subprocess.check_output(["git", "-C", str(ROOT), "show", PREVIOUS + ":" + path])


def current(path):
    return (ROOT / path).read_bytes()


def path_tokens(xml):
    paths = ET.fromstring(xml).findall("path")
    tokens = re.findall(r"[MmZzLlHhVvCcSsQqTtAa]|[-+]?(?:\d*\.\d+|\d+)",
                        " ".join(p.attrib[ANDROID + "pathData"] for p in paths))
    return [t if t.isalpha() else float(t) for t in tokens]


class MaintenanceTest(unittest.TestCase):
    def test_vector_coordinates(self):
        for name in ("ic_action_copyright", "ic_action_settings", "ic_baseline_fingerprint_24"):
            p = RES + "drawable/" + name + ".xml"
            with self.subTest(name=name):
                self.assertEqual(path_tokens(original(p)), path_tokens(current(p)))
                for item in ET.fromstring(current(p)).findall("path"):
                    self.assertLess(len(item.attrib[ANDROID + "pathData"]), 800)

    def test_legacy_launcher_dimensions(self):
        for density, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                              ("xxhdpi", 144), ("xxxhdpi", 192)):
            p = RES + "mipmap-" + density + "/ic_launcher.png"
            image = current(p)
            self.assertEqual(image[:8], b"\x89PNG\r\n\x1a\n")
            self.assertEqual(struct.unpack(">IIBB", image[16:26]), (size, size, 8, 6))

    def test_cron_example_is_ascii(self):
        for directory in ("values", "values-ru"):
            p = RES + directory + "/strings.xml"
            hint = ET.fromstring(current(p)).find("./string[@name='sc_cron_sum']").text
            self.assertTrue(hint.endswith("0 8 * * 1,2,3,4,5"))

    def test_ledger_only_shrinks(self):
        p = "buildScript/test/oss_native_lint_debt.json"
        def items(data):
            return collections.Counter(json.dumps(i, sort_keys=True) for i in json.loads(data)["issues"])
        old, new = items(original(p)), items(current(p))
        self.assertFalse(new - old)
        self.assertGreaterEqual(sum(old.values()) - sum(new.values()), 10)


if __name__ == "__main__":
    unittest.main()

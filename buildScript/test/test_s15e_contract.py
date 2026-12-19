"""Host-side S15E source guard. Does not execute privileged commands."""
import pathlib
import subprocess
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
ASSET = ROOT / "app/src/main/assets/nfq-diagnostics/session.sh"
SRC = ROOT / "app/src/main/java/com/niefigger/hub"

class Contract(unittest.TestCase):
    def test_shell_syntax_and_fixed_scope(self):
        subprocess.run(["sh", "-n", str(ASSET)], check=True)
        src = ASSET.read_text()
        rules = [line for line in src.splitlines() if 'iptables -w 5 -t mangle ' in line and ' -S)' not in line]
        self.assertEqual(len(rules), 2)
        for line in rules:
            self.assertIn("-o lo -s 127.0.0.1/32 -d 127.0.0.1/32", line)
        self.assertEqual(src.count('--uid-owner "$OWNER"'), 2)
        self.assertIn('PORT=23016', src)
        self.assertIn('Q=23015', src)
        self.assertIn('rule -D', src)
        self.assertIn('trap finish EXIT', src)
        self.assertIn('read -r -t 30', src)
        self.assertNotIn('--lua-desync', src)
        self.assertNotIn('--debug', src)
        self.assertNotIn('iptables -F', src)

    def test_digest_and_conflicts(self):
        src = ASSET.read_text()
        self.assertIn('staged binary digest mismatch', src)
        self.assertIn('existing NFQUEUE rules', src)
        self.assertIn('NFQUEUE busy', src)
        self.assertIn('nfqws2 already running', src)
        self.assertIn('CLEANUP FAIL', src)

    def test_localization_and_nonexported_activity(self):
        res = ROOT / "app/src/main/res"
        en = ET.parse(res / "values/nfq_diagnostics.xml")
        ru = ET.parse(res / "values-ru/nfq_diagnostics.xml")
        self.assertEqual({x.attrib["name"] for x in en.getroot()}, {x.attrib["name"] for x in ru.getroot()})
        manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml")
        a = "{http://schemas.android.com/apk/res/android}"
        activity = next(x for x in manifest.iter("activity") if x.attrib.get(a+"name") == "com.niefigger.hub.ui.NfqDiagnosticActivity")
        self.assertEqual(activity.attrib[a+"exported"], "false")
        self.assertEqual(len(activity.findall("intent-filter")), 0)
        ui = (SRC / "ui/NfqDiagnosticActivity.kt").read_text()
        self.assertIn("registerDefaultNetworkCallback", ui)
        self.assertIn("NfqDiagnostic.stop()", ui)

if __name__ == "__main__":
    unittest.main()

"""Source contracts for the Android profile editor viewport (not a device IME test)."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "app/src/main"
SRC = ROOT / "java/com/niefigger/hub"
A = "{http://schemas.android.com/apk/res/android}"


class ProfileImeContract(unittest.TestCase):
    def test_all_profile_activities_resize_and_no_alias_override(self):
        manifest = ET.parse(ROOT / "AndroidManifest.xml").getroot()
        activities = manifest.findall("./application/activity")
        required = {"MainActivity", "AutoSelectDetailsActivity", "ConfigEditActivity",
                    "ConfigSettingActivity", "ShadowTLSSettingsActivity", "AnyTLSSettingsActivity",
                    "DnsRulesActivity", "GroupSettingsActivity", "RouteSettingsActivity"}
        editors = [a for a in activities if a.get(A + "name").split(".")[-1] in required
                   or (".ui.profile." in a.get(A + "name") and a.get(A + "name").endswith("SettingsActivity"))]
        self.assertGreaterEqual(len(editors), 20)
        for activity in editors:
            with self.subTest(activity=activity.get(A + "name")):
                self.assertEqual("adjustResize", activity.get(A + "windowSoftInputMode"))
        for alias in manifest.findall("./application/activity-alias"):
            self.assertNotIn(A + "windowSoftInputMode", alias.attrib)

    def test_compose_replacements_share_inset_boundary(self):
        hosts = list((SRC / "ui/profile").glob("*SettingsActivity.kt"))
        hosts += list((SRC / "proxy").glob("*/*SettingsActivity.kt"))
        hosts += [SRC / "proxy/config/ConfigSettingActivity.kt"]
        checked = 0
        for host in hosts:
            code = host.read_text()
            if "parent.addView(host" not in code:
                continue
            checked += 1
            with self.subTest(host=host.name):
                self.assertIn("ProfileEditorTheme {", code)
                self.assertNotRegex(code, r"R\.id\.settings\)\?\.let")
        self.assertGreaterEqual(checked, 14)
        boundary = (SRC / "ui/compose/ProfileEditorTheme.kt").read_text()
        self.assertIn("fillMaxSize().navigationBarsPadding().imePadding()", boundary)

    def test_fragment_container_is_bounded(self):
        node = ET.parse(ROOT / "res/layout/layout_config_settings.xml").getroot().find(
            "androidx.fragment.app.FragmentContainerView")
        self.assertEqual("0dp", node.get(A + "layout_height"))
        self.assertEqual("1", node.get(A + "layout_weight"))

    def test_generator_footers_yield_to_keyboard(self):
        for name, gate in [("NativeWarpFragment.kt", "state.canShowEditActions"),
                           ("NativeProtonFragment.kt", "proton.isEditing")]:
            code = (SRC / "ui" / name).read_text()
            self.assertIn("ProfileEditorTheme {", code)
            self.assertIn("WindowInsets.ime.getBottom(", code)
            self.assertIn(f"if (!keyboardVisible && {gate})", code)

    def test_legacy_and_json_editors_reserve_nonnegative_space(self):
        legacy = (SRC / "ui/profile/ProfileSettingsActivity.kt").read_text()
        self.assertIn("Type.navigationBars() or WindowInsetsCompat.Type.ime()", legacy)
        json = (SRC / "ui/profile/ConfigEditActivity.kt").read_text()
        self.assertIn("(imeInsets.bottom - systemBarInsets.bottom).coerceAtLeast(0)", json)


if __name__ == "__main__":
    unittest.main()

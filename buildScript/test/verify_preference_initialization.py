#!/usr/bin/env python3
"""Regression guard for early initialization of Android settings menus."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "app/src/main"
UI = APP / "java/com/niefigger/hub/ui"
APP_NS = "{http://schemas.android.com/apk/res-auto}"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def main():
    arrays = {}
    for path in (APP / "res/values").glob("*.xml"):
        for item in ET.parse(path).getroot().findall("string-array"):
            arrays[item.get("name")] = len(item.findall("item"))
    count = 0
    for path in (APP / "res/xml").glob("*preferences.xml"):
        for node in ET.parse(path).getroot().iter():
            if not node.tag.endswith("SimpleMenuPreference"):
                continue
            entries = node.get(APP_NS + "entries", node.get(ANDROID_NS + "entries"))
            values = node.get(APP_NS + "entryValues", node.get(ANDROID_NS + "entryValues"))
            require(entries and values, f"{path.name}: incomplete menu {node.get(APP_NS + 'key')}")
            if entries.startswith("@array/") and values.startswith("@array/"):
                a, b = arrays.get(entries[7:]), arrays.get(values[7:])
                require(a is not None and a == b and a > 0,
                        f"{path.name}: menu array mismatch: {entries} / {values}")
            count += 1
    tree = (UI / "compose/SettingsTree.kt").read_text(encoding="utf-8")
    # All Compose menu declarations must initialize the arrays before attachment.
    for match in re.finditer(r"addPreference\(SimpleMenuPreference\(ctx\)\.apply \{(.*?)\}\)", tree, re.S):
        body = match.group(1)
        require(("setEntries(" in body and "setEntryValues(" in body) or
                ("entries =" in body and "entryValues =" in body) or
                "AppLanguagePreference.configure(this)" in body,
                f"Uninitialized programmatic menu: {body}")
        count += 1
    lang = (UI / "preferences/AppLanguagePreference.kt").read_text(encoding="utf-8")
    require("setEntries(R.array.app_language_entries)" in lang and
            "setEntryValues(R.array.app_language_values)" in lang, "Locale menu arrays missing")
    menu = (UI / "SimpleMenuPreference.kt").read_text(encoding="utf-8")
    require("entryValues?.indexOf(value) ?: -1" in menu, "Early menu value not null-safe")
    for path in (APP / "res").glob("values*/*.xml"):
        require(not re.search(r"\b(?:Modern\s+DNS|DNS\s*\(Modern\)|Современн\w*\s+DNS)\b",
                              path.read_text(encoding="utf-8"), re.I),
                f"Obsolete DNS label: {path}")
    print(f"Preference initialization regression verified: {count} menu declarations")


if __name__ == "__main__":
    main()

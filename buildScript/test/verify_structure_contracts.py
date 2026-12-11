#!/usr/bin/env python3
"""Android identities that the parent-package migration must preserve."""

from collections import Counter
import re
import xml.etree.ElementTree as ET

from audit_parent_layout import matches_reviewed_source
from reviewed_debt_changes import historical_working_source
from verify_namespace_contract import (
    PREFIX,
    ROOT,
    git,
    require,
    verify_jni,
    verify_launcher_and_service_routes,
    verify_persistent_database_builders,
    verify_sources,
    verify_upgrade_bridges,
)

CHECKPOINT = "8e11498e11005e22e77cb5f5dbec228c1ccbbb27"
FIXED = (
    "app/src/main/AndroidManifest.xml",
    "app/src/main/cpp/warp_dpi/byedpi_jni.c",
    "app/src/main/java/com/niefigger/hub/generator/warp/NativeByeDpi.kt",
    "app/proguard-rules.pro",
)
AIDL = "app/src/main/aidl/"
XML_WIDGET_RESOURCES = (
    "app/src/main/res/layout/layout_main.xml",
    "app/src/main/res/xml/group_preferences.xml",
    "app/src/main/res/xml/route_preferences.xml",
)


def verify_widget_identities():
    widget_package = PREFIX + ".widget"

    def class_tags(xml):
        return Counter(node.tag for node in ET.fromstring(xml).iter()
                       if node.tag.startswith(widget_package + "."))

    classes = {widget_package + ".QRCodeDialog"}
    for path in XML_WIDGET_RESOURCES:
        expected = class_tags(git("show", CHECKPOINT + ":" + path))
        require(expected and class_tags((ROOT / path).read_text(encoding="utf-8")) == expected,
                "Changed Android XML widget identities: " + path)
        classes.update(expected)

    for name in sorted(classes):
        package, _, simple = name.rpartition(".")
        path = "app/src/main/java/" + name.replace(".", "/") + ".kt"
        declaration = re.compile(r"(?ms)^class " + re.escape(simple) + r"\b[^{}]*\{")
        signed = declaration.search(git("show", CHECKPOINT + ":" + path))
        current = (ROOT / path).read_text(encoding="utf-8")
        match = declaration.search(current)
        require(signed and match and signed.group() == match.group(),
                "Changed Android widget constructor or class identity: " + name)
        require(re.search(r"(?m)^package " + re.escape(package) + r"$", current),
                "Changed Android widget package: " + name)
    print("Android XML and saved-state widget identities verified:", len(classes))


def with_reviewed_locale_metadata(path, historical):
    # Permit exactly the approved locale declarations, not other manifest changes.
    if path != "app/src/main/AndroidManifest.xml":
        return historical
    label = '        android:label="@string/app_name"\n        android:largeHeap'
    shortcuts = '            android:resource="@xml/shortcuts" />\n\n        <activity\n'
    require(historical.count(label) == 1 and historical.count(shortcuts) == 1,
            "Historical locale metadata anchors changed")
    return historical.replace(label, '        android:label="@string/app_name"\n'
        '        android:localeConfig="@xml/app_locales"\n        android:largeHeap').replace(
        shortcuts,
        '            android:resource="@xml/shortcuts" />\n\n'
        '        <service\n'
        '            android:name="androidx.appcompat.app.AppLocalesMetadataHolderService"\n'
        '            android:enabled="false"\n'
        '            android:exported="false">\n'
        '            <meta-data android:name="autoStoreLocales" android:value="true" />\n'
        '        </service>\n\n'
        '        <activity\n')


def main():
    aidl = git("ls-tree", "-r", "--name-only", CHECKPOINT, "--", AIDL).splitlines()
    require(len(aidl) == 4 and git("ls-files", "--", AIDL).splitlines() == aidl,
            "AIDL source inventory changed")
    manifests = [path for path in git("ls-files", "--", "app/src").splitlines()
                 if path.endswith("/AndroidManifest.xml")]
    require(manifests == ["app/src/main/AndroidManifest.xml"], "Manifest inventory changed")
    for path in (*FIXED, *aidl):
        require((ROOT / path).is_file() and matches_reviewed_source(
            path, historical_working_source(path, (ROOT / path).read_text(encoding="utf-8")),
            with_reviewed_locale_metadata(path, git("show", CHECKPOINT + ":" + path))),
            "Protected Android contract changed: " + path)
    verify_sources()
    verify_jni()
    verify_upgrade_bridges()
    verify_launcher_and_service_routes()
    verify_persistent_database_builders()
    verify_widget_identities()
    print("Signed layout checkpoint verified: Manifest, four AIDL files, JNI bridge and R8 rules")


if __name__ == "__main__":
    main()

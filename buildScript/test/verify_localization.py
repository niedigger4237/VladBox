#!/usr/bin/env python3
"""Verify English/Russian localization and stable display-array sizes."""
from collections import Counter
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "app/src/main/res"
ANDROID = "{http://schemas.android.com/apk/res/android}"
FORMAT = re.compile(r"%(?:(\d+)\$)?[-#+ 0,(<]*\d*(?:\.\d+)?([a-zA-Z])")


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def resources(directory):
    result = {}
    for path in sorted(directory.glob("*.xml")):
        for element in ET.parse(path).getroot():
            kind = element.get("type") if element.tag == "item" else element.tag
            if kind not in {"string", "string-array", "plurals"}:
                continue
            key = (kind, element.get("name"))
            require(key not in result, f"Duplicate {key} in {path}")
            result[key] = element
    return result


def arguments(element):
    result = Counter()
    index = 0
    for match in FORMAT.finditer("".join(element.itertext()).replace("%%", "")):
        explicit, kind = match.groups()
        if kind == "n":
            continue
        if explicit is None:
            index += 1
        result[(int(explicit or index), kind)] += 1
    return result


def verify_display_arrays(en, ru):
    # Choice values are persisted. Both locales must display entries in the
    # same order as these values, and Russian must never override the values.
    pairs = (
        ("app_language_entries", "app_language_values", ["", "en", "ru"]),
        ("service_modes", "service_mode_values",
         ["vpn", "proxy", "root_tun", "root_tproxy", "root_tun2socks", "root_bpf2socks"]),
        ("dns_network_labels", "dns_network_select",
         ["auto", "prefer_ipv6", "prefer_ipv4", "ipv4_only", "ipv6_only"]),
        ("dns_timeout_names", "dns_timeout_values", ["default", "3s", "5s", "10s", "15s", "30s"]),
        ("reality_hybrid_entries", "reality_hybrid_values", ["auto", "enabled", "disabled"]),
    )
    for display_name, value_name, expected in pairs:
        display = ("string-array", display_name)
        value = ("string-array", value_name)
        require(value in en and value not in ru, f"Localized or missing choice values: {value_name}")
        require([(item.text or "").strip() for item in en[value]] == expected,
                f"Persisted choice values changed: {value_name}")
        for locale, catalog in (("EN", en), ("RU", ru)):
            entries = catalog.get(display, en.get(display))
            require(entries is not None and len(entries) == len(expected),
                    f"{locale} choice entries do not match {value_name}: {display_name}")


def main():
    for path in RES.glob("values-*"):
        qualifier = path.name.removeprefix("values-").split("-")[0]
        if qualifier.startswith("b+") or (
                re.fullmatch(r"[a-z]{2,3}", qualifier) and qualifier != "car"):
            require(path.name == "values-ru", f"Unsupported locale directory: {path}")
    cfg = ET.parse(RES / "xml/app_locales.xml").getroot()
    require(cfg.tag == "locale-config" and
            [x.get(ANDROID + "name") for x in cfg] == ["en", "ru"], "App locale config changed")
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    require('resourceConfigurations += listOf("en", "ru")' in gradle,
            "Missing resource locale filter")
    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot().find("application")
    require(manifest.get(ANDROID + "localeConfig") == "@xml/app_locales", "Missing app locale config")
    metadata = [s for s in manifest.findall("service") if
                s.get(ANDROID + "name") == "androidx.appcompat.app.AppLocalesMetadataHolderService"]
    require(len(metadata) == 1 and metadata[0].get(ANDROID + "exported") == "false" and
            metadata[0].get(ANDROID + "enabled") == "false" and
            any(x.get(ANDROID + "name") == "autoStoreLocales" and x.get(ANDROID + "value") == "true"
                for x in metadata[0].findall("meta-data")), "Invalid AppCompat locale persistence")
    en, ru = resources(RES / "values"), resources(RES / "values-ru")
    count = 0
    for key, value in en.items():
        kind, name = key
        if value.get("translatable") == "false":
            continue
        if kind == "string":
            require(key in ru, f"Missing Russian string: {name}")
            if value.get("formatted") != "false":
                require(arguments(value) == arguments(ru[key]), f"Format mismatch: {name}")
            count += 1
        elif kind == "plurals":
            require(key in ru, f"Missing Russian plurals: {name}")
            quantities = {x.get("quantity"): x for x in ru[key]}
            require({"one", "few", "many", "other"} <= quantities.keys(), f"Russian plurals: {name}")
            base = {x.get("quantity"): x for x in value}
            for q, item in quantities.items():
                require(arguments(item) == arguments(base.get(q, base["other"])),
                        f"Plural format mismatch: {name}/{q}")
    for key, value in ru.items():
        if key[0] == "string-array":
            require(key in en and len(value) == len(en[key]), f"Array length mismatch: {key[1]}")
    verify_display_arrays(en, ru)
    print(f"Localization verified: {count} translatable strings, EN/RU only, format arguments and array sizes valid")


if __name__ == "__main__":
    main()

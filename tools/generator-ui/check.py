"""Exercise the installed Hub Preview in a fresh, offline, credential-free AVD."""
import os
import re
import statistics
import struct
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

APP = "com.niefigger.hub"
LANG = os.environ["UI_LANG"]
DARK = os.environ["UI_THEME"] == "dark"
OUT = Path("ui-evidence")
OUT.mkdir(exist_ok=True)


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=30)


def shell(*args):
    return adb("shell", *map(str, args)).decode().strip()


def strings(locale):
    suffix = "-ru" if locale == "ru" else ""
    base = Path("app/src/main/res/values" + suffix)
    return {s.get("name"): s.text for p in base.glob("*.xml") for s in ET.parse(p).findall("string")}


labels = strings("en")
# A new emulator starts in English. Select Russian using Hub's language preference.
step = "start"


def nodes():
    path = "/data/local/tmp/hub-ui.xml"
    if "dumped to" not in shell("uiautomator", "dump", path):
        return []
    dump = adb("exec-out", "cat", path)
    if b"<hierarchy" not in dump or b"</hierarchy>" not in dump:
        return []
    root = ET.fromstring(dump[dump.index(b"<hierarchy"):dump.index(b"</hierarchy>") + 12])
    return [node.attrib for node in root.iter("node")]


def find(tree, *expected):
    for key in expected:
        label = labels.get(key, key)
        for n in tree:
            if label and any(label in n.get(attr, "").splitlines() for attr in ("content-desc", "text", "resource-id")):
                return n


def tap(n):
    x, y, right, bottom = map(int, re.findall(r"\d+", n["bounds"]))
    shell("input", "tap", (x + right) // 2, (y + bottom) // 2)
    time.sleep(.4)


def check_anrs():
    # Keep private logcat messages off the runner logs. Detect Hub failures
    # even if a system dialog goes away before the next accessibility snapshot.
    events = adb("logcat", "-b", "events", "-d", "-v", "raw", "am_anr:I", "*:S").decode(errors="replace")
    owners = re.findall(r"\[\d+,\d+,([a-zA-Z0-9._:]+),", events)
    if owners:
        print(f"::notice title=Device::ANR processes {sorted(set(owners))}")
    if any(owner.split(":")[0] == APP for owner in owners):
        raise AssertionError("Hub ANR")
    return owners


def wait_for(*keys):
    global step
    step = keys[0]
    for _ in range(7):
        tree = nodes()
        wait = find(tree, "android:id/aerr_wait")
        if wait:
            # Only wait for a known system process. Never dismiss a Hub failure.
            owners = check_anrs()
            if not owners or owners[-1] not in ("system_server", "com.android.systemui", "com.android.launcher3"):
                raise AssertionError("Unexpected ANR dialog")
            tap(wait)
            time.sleep(2)
            continue
        # A cold emulator may still be covered by the system keyguard.
        if tree and all(n.get("package") == "android" for n in tree):
            shell("wm", "dismiss-keyguard")
            time.sleep(1)
            continue
        ok = find(tree, "android:id/button1")
        if ok and ok.get("package") == APP:
            tap(ok)  # Preview information dialog
            continue
        target = find(tree, *keys)
        if target:
            return tree, target
        time.sleep(.5)
    # Output only identifiers of known static strings. Never publish a UI dump.
    visible = [key for key in ("Menu", "ui_open_navigation_menu", "generator_tools_settings",
               "sc_ui_back", "settings", "cat_general", "night_mode", "generator_tool_adaptive",
               "generator_tool_unverified", "generator_tool_wg_api", "menu_warp", "menu_proton")
               if find(tree, key)]
    packages = sorted({n.get("package", "") for n in tree})
    ids = sorted({n.get("resource-id", "") for n in tree if n.get("resource-id")})
    print(f"::notice title=UI::Visible resource IDs {ids[:12]}")
    print(f"::error title=UI::Missing {keys}, known elements {visible}, packages {packages}")
    raise AssertionError(step)


def click(*keys):
    tap(wait_for(*keys)[1])


def drawer(key):
    global step
    step = "drawer-" + key
    # The header can appear during initial layout, before the drawer accepts input.
    for _ in range(3):
        tree, button = wait_for(key, "Menu", "ui_open_navigation_menu")
        if find(tree, key):
            tap(find(tree, key))
            return
        tap(button)
        time.sleep(1)
    click(key)


def launch():
    shell("am", "force-stop", APP)
    shell("am", "start", "-W", "-n", APP + "/io.nekohasekai.sagernet.ui.MainActivity")
    time.sleep(3)


def capture(name):
    global step
    step = name
    (OUT / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))
    # API 35 screencap reports width, height, RGBA format and colorspace.
    pixels = adb("exec-out", "screencap")
    w, h, fmt = struct.unpack_from("<III", pixels)
    assert fmt in (1, 2) and len(pixels) == w * h * 4 + 16
    rgb = [sum(pixels[i:i + 3]) // 3 for i in range(16, len(pixels) - 3, 4 * 251)]
    median = statistics.median(rgb)
    print(f"::notice title=UI::{name} {w}x{h} median RGB intensity {median}")
    assert (median < 128) == DARK


def run():
    # Let the launcher and System UI finish first-boot work. Both themes
    # are selected in the app, without a system-wide night-mode change.
    time.sleep(12)
    shell("wm", "dismiss-keyguard")
    launch()
    if LANG == "ru":
        drawer("settings")
        click("cat_general")
        click("app_language")
        click("app_language_ru")
        time.sleep(3)
        labels.update(strings(LANG))
        launch()
    if not DARK:
        # Select light mode explicitly, independent of system battery policy.
        drawer("settings")
        click("cat_general")
        click("night_mode")
        click("disable")
        time.sleep(3)
        launch()

    for generator in ("menu_warp", "menu_proton"):
        drawer(generator)
        wait_for("generator_tools_settings")
        if generator == "menu_warp":
            click("generator_tool_awg_mode")
            click("generator_tool_unverified")
            wait_for("generator_tool_unverified")
        tree, gear = wait_for("generator_tools_settings")
        assert find(tree, generator)
        assert int(re.findall(r"\d+", gear["bounds"])[0]) > 540
        capture(generator)
        tap(gear)
        tree, _ = wait_for("generator_tool_wg_api")
        assert find(tree, "generator_tools_settings") and find(tree, "sc_ui_back")
        capture(generator + "_tools")
        if generator == "menu_warp":
            shell("input", "keyevent", "KEYCODE_BACK")
        else:
            click("sc_ui_back")
        tree, _ = wait_for("ui_open_navigation_menu")
        assert find(tree, generator) and find(tree, "generator_tools_settings")
        if generator == "menu_warp":
            assert find(tree, "generator_tool_unverified")
        if generator == "menu_proton":
            def reveal(key):
                for _ in range(4):
                    node = find(nodes(), key)
                    if node and int(re.findall(r"\d+", node["bounds"])[1]) < 1900:
                        return node
                    shell("input", "swipe", 540, 1560, 540, 950, 400)
                    time.sleep(.5)
                return wait_for(key)[1]
            label = reveal("generator_native_proton_enable")
            def cy(node):
                _, top, _, bottom = map(int, re.findall(r"\d+", node["bounds"]))
                return (top + bottom) // 2
            toggle, = [n for n in nodes() if n.get("checkable") == "true" and abs(cy(n) - cy(label)) < 72]
            if toggle.get("checked") != "true":
                tap(toggle)
            tap(reveal("hd3_path"))
            click("hd3_mode")
            reveal("hd3_notice")
            capture("hd3")
            tap(reveal("generator_masque_http"))
            options, _ = wait_for("HTTP/3 (QUIC)")
            assert not find(options, "generator_masque_auto")
            click("HTTP/3 (QUIC)")
            wait_for("HTTP/3 (QUIC)")
            capture("hd3_h3")
        print(f"::notice title=Generator::{generator} returned {LANG} {os.environ['UI_THEME']}")


if __name__ == "__main__":
    try:
        run()
        check_anrs()
    except Exception as exc:
        print(f"::error title=Generator::Step {step} failed ({type(exc).__name__})")
        raise

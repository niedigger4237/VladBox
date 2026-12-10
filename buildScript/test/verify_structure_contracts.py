#!/usr/bin/env python3
"""Android identities that the parent-package migration must preserve."""

from verify_namespace_contract import (
    ROOT,
    git,
    require,
    verify_jni,
    verify_launcher_and_service_routes,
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


def main():
    aidl = git("ls-tree", "-r", "--name-only", CHECKPOINT, "--", AIDL).splitlines()
    require(len(aidl) == 4 and git("ls-files", "--", AIDL).splitlines() == aidl,
            "AIDL source inventory changed")
    manifests = [path for path in git("ls-files", "--", "app/src").splitlines()
                 if path.endswith("/AndroidManifest.xml")]
    require(manifests == ["app/src/main/AndroidManifest.xml"], "Manifest inventory changed")
    for path in (*FIXED, *aidl):
        require((ROOT / path).is_file() and
                (ROOT / path).read_text(encoding="utf-8") == git("show", CHECKPOINT + ":" + path),
                "Protected Android contract changed: " + path)
    verify_sources()
    verify_jni()
    verify_upgrade_bridges()
    verify_launcher_and_service_routes()
    print("Signed layout checkpoint verified: Manifest, four AIDL files, JNI bridge and R8 rules")


if __name__ == "__main__":
    main()

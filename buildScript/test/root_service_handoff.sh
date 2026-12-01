#!/bin/bash
# Exercise the exact decision function embedded in the pinned native build.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
python3 - "$ROOT/buildScript/lib/core/build_asteriskd.sh" "$TMP/decision.h" "$TMP/policy.h" <<'PY'
import json, pathlib, sys
source = pathlib.Path(sys.argv[1]).read_text()
block = source.split("<<'NF_SERVICE_SHUTDOWN_HANDOFF'\n", 1)[1]
patches = json.loads(block.split("json.loads(r'''", 1)[1].split("''')", 1)[0])
replacement, = [new for _, _, new in patches if "NF_HANDOFF_DECISION_BEGIN" in new]
decision = replacement.split("/* NF_HANDOFF_DECISION_BEGIN */", 1)[1].split("/* NF_HANDOFF_DECISION_END */", 1)[0]
pathlib.Path(sys.argv[2]).write_text(decision)
policy = replacement.split("/* NF_POLICY_SNAPSHOT_BEGIN */", 1)[1].split("/* NF_POLICY_SNAPSHOT_END */", 1)[0]
pathlib.Path(sys.argv[3]).write_text(policy)
PY
if [ "$#" -eq 1 ]; then
    SRC="$1"
    test -f "$SRC/asteriskd.h"
    # Compile with the exact patched upstream types and policy functions.
    TZ=UTC "${CC:-cc}" -D_POSIX_C_SOURCE=200809L -DNF_REAL_ASTERISKD -std=c11 -Wall -Wextra -Werror \
        -I"$TMP" -I"$SRC" "$ROOT/buildScript/test/root_service_handoff.c" \
        "$SRC/service/service_control.c" "$SRC/service/cron.c" -o "$TMP/test"
else
    "${CC:-cc}" -std=c11 -Wall -Wextra -Werror -I"$TMP" "$ROOT/buildScript/test/root_service_handoff.c" -o "$TMP/test"
fi
TZ=UTC "$TMP/test"

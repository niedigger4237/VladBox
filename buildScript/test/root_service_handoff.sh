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
"${CC:-cc}" -std=c11 -Wall -Wextra -Werror -I"$TMP" "$ROOT/buildScript/test/root_service_handoff.c" -o "$TMP/test"
"$TMP/test"

#!/bin/bash
# Use the exact regression commands from the pinned NF-Core workflow.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
export GOTOOLCHAIN=local GOWORK=off
bash "$NF_CORE_CHECKOUT/buildScript/december/check-source.sh"
bash "$ROOT/libcore/verify_utls.sh" "$NF_CORE_SOURCE/sing-box"
# The reviewed workflow has single-line working-directory / run pairs.
# Parse only the explicit go test commands, never old XHTTP patch tests.
python3 - "$NF_CORE_CHECKOUT" <<'PY'
import pathlib, shlex, subprocess, sys
root=pathlib.Path(sys.argv[1])
cwd=None
count=0
for line in (root/".github/workflows/nf-core-december.yml").read_text().splitlines():
    line=line.strip()
    if line.startswith("working-directory: "):
        cwd=line.split(": ",1)[1]
    elif line.startswith("run: go test "):
        assert cwd in {"source/sing-box","source/wireguard-nf","source/sing-tun-nf"}
        subprocess.run(shlex.split(line[5:]),cwd=root/cwd,check=True)
        count+=1
        cwd=None
assert count >= 32, count
PY
